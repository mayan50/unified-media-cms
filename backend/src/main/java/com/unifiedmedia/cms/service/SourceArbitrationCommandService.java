package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineSourceArbitration;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.MediaDetailDraft;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.sync.AssetSyncService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PLUGIN-03B.2 三/四：来源裁决统一命令服务 —— 状态机编排只在此处，
 * Controller 只做 HTTP 参数校验、调用本服务、事务提交后派发 resume、映射响应。
 *
 * <p><b>锁顺序（全部命令严格一致）</b>：{@code Job → Run → Task → SourceArbitration}。
 * 锁覆盖"验证状态 → 修改来源裁决 → 修改 Task/Run → 生成返回结果"全过程；
 * 归属/取消/终态校验一律以<b>锁定后</b>的 Task/Run 为权威对象（绝不用无锁预读实体比较）。
 *
 * <p><b>取消优先</b>：Run 为 CANCELLING/CANCELLED 时拒绝一切 resolve/skip/资产写入。
 *
 * <p><b>原子性</b>：资产写入与来源 PENDING→RESOLVED、Task 投影在同一事务 ——
 * 任何一步失败（含来源乐观锁/取消竞态）整体回滚，Asset/来源行/Task/Run 全部不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SourceArbitrationCommandService {

    /** apply 命令载荷（Controller 已做 HTTP 层校验；本服务做权威状态机校验）。 */
    public record ApplyCommand(
            UUID taskId,
            UUID assetId,
            String source,
            com.unifiedmedia.cms.pipeline.core.AssetDraft assetDraft,
            MediaDetailDraft detailDraft,UUID expectedDecisionId) {
        public ApplyCommand(UUID taskId,UUID assetId,String source,
                com.unifiedmedia.cms.pipeline.core.AssetDraft assetDraft,MediaDetailDraft detailDraft) {
            this(taskId,assetId,source,assetDraft,detailDraft,null);
        }
    }

    /** apply 结果（提交成功后返回；resume 派发由调用方在事务提交后执行）。 */
    public record ApplyResult(UUID taskId, UUID runId, String resolvedSource) {}

    /** skip 结果。 */
    public record SkipResult(UUID taskId, UUID runId, String skippedSource, boolean skipAll) {}

    private final PipelineSourceArbitrationRepository sourceArbitrationRepository;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final AssetRepository assetRepository;
    private final BookDetailRepository bookDetailRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;
    private final AssetSyncService assetSyncService;
    private final com.unifiedmedia.cms.content.BookVersionDraftService versionDrafts;
    private final com.unifiedmedia.cms.content.TaskMetadataStagingService taskMetadata;
    private final com.unifiedmedia.cms.content.TaskImageStagingService taskImages;
    private final com.unifiedmedia.cms.product.BookMetadataCheckpointStore metadataCheckpoints;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    /** Used only inside the file publication's final short transaction, before its owner lock. */
    @Transactional
    public void lockForSourcePublication(ApplyCommand command) {
        var ctx=lockOrdered(command.taskId());
        assertRunUsable(ctx.run(),ctx.task());
        if(command.assetId()==null || !command.assetId().equals(ctx.task().getAssetId()))
            throw new IllegalStateException("本次任务归属已变化，未采用封面");
        var pending=sourceArbitrationRepository.findByTaskIdAndStatus(command.taskId(),PipelineSourceArbitration.STATUS_PENDING);
        if(pending.size()!=1)
            throw new IllegalStateException("当前来源裁决已变化，未采用封面");
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(ctx.task(),pending.get(0).getId(),command.expectedDecisionId());
    }

    // ══════════════════════════════════════════════════════════════
    //  recordPendingAndSuspend（生命周期管理器在 Task 收敛边界调用）
    // ══════════════════════════════════════════════════════════════

    /**
     * PLUGIN-03B.2 五：来源挂起原子化 —— 创建/确认唯一 PENDING 行 + Task/Run →
     * PENDING_ARBITRATION 在<b>同一事务</b>完成。任何写入失败整体回滚，由调用方
     * 按既有失败语义收敛（不留"来源行已建而 Task/Run 未挂起"或反向的半状态）。
     * 幂等：已 RESOLVED/SKIPPED 的行不回置 PENDING。
     *
     * <p>注意：节点 Attempt 行由 Orchestrator 生命周期回调独立落库（既有机制），
     * 与本事务不同 —— 文档不声称 Attempt 与来源行同事务。
     */
    @Transactional
    public void recordPendingAndSuspend(UUID taskId, UUID runId, String sourceId, String rawSummary) {
        // 锁序：Job → Run → Task（LockedContext 统一）；来源行最后
        LockedContext ctx = lockOrdered(taskId);
        PipelineTask task = ctx.task();
        PipelineRun run = ctx.run();
        if (run == null || !runId.equals(run.getId())) {
            throw new IllegalArgumentException("Run not found: " + runId);
        }
        assertRunUsable(run, task);

        // 1. 来源行（唯一 PENDING；不降级 RESOLVED/SKIPPED）
        assertValidSourceId(sourceId);
        PipelineSourceArbitration existing =
                sourceArbitrationRepository.findByTaskIdAndSourceId(taskId, sourceId).orElse(null);
        if (existing != null && !PipelineSourceArbitration.STATUS_PENDING.equals(existing.getStatus())) {
            throw new SourceArbitrationConflictException(
                    "来源裁决已终结，拒绝重新挂起 Task/Run");
        }
        PipelineSourceArbitration row = existing != null ? existing
                : PipelineSourceArbitration.builder()
                        .taskId(taskId).sourceId(sourceId)
                        .status(PipelineSourceArbitration.STATUS_PENDING)
                        .build();
        row.setRunId(runId);
        row.setStatus(PipelineSourceArbitration.STATUS_PENDING);
        String safe = SafeErrorSummaries.summarize(rawSummary);
        row.setSafeSummary(safe != null && safe.length() > 500 ? safe.substring(0, 500) : safe);
        row.setResolvedAt(null);
        sourceArbitrationRepository.save(row);

        // 2. Task/Run → PENDING_ARBITRATION（同一事务）
        task.setStatus(PipelineTaskStatus.PENDING_ARBITRATION.name());
        task.setScrapeStatus(ScrapeStatus.MULTI_RESULT.name());
        // 新挂起的来源裁决等待用户决定：上一阶段的续跑凭据不得带到这里。
        ResumeCredential.invalidate(task);
        taskRepository.save(task);
        if (run.getStatus() != PipelineRunStatus.PENDING_ARBITRATION) {
            run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
            runRepository.save(run);
        }
    }

    // ══════════════════════════════════════════════════════════════
    //  applySourceSelection（六.6/七：严格 source 一致 + 资产同事务）
    // ══════════════════════════════════════════════════════════════

    /**
     * 统一锁序（全部命令）：Job → Run → Task → SourceArbitration。
     * 先以无锁只读获取不可变定位标量（jobId/runId），再按序加锁；
     * 锁定后的 Task/Run 为权威对象，全部归属/状态校验基于它们。
     */
    private LockedContext lockOrdered(UUID taskId) {
        // 只读定位标量（jobId/runId 不可变；归属正确性由锁后校验保证）
        PipelineTask probe = taskRepository.findById(taskId)
                .orElseThrow(() -> new SourceArbitrationNotFoundException("任务不存在"));
        runRepository.lockJobForUpdate(probe.getJobId());
        PipelineRun run = probe.getRunId() != null
                ? runRepository.lockById(probe.getRunId()).orElse(null) : null;
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new SourceArbitrationNotFoundException("任务不存在"));
        return new LockedContext(task, run);
    }

    private record LockedContext(PipelineTask task, PipelineRun run) {}

    /**
     * 应用候选结果：请求 source / result.source / 当前 PENDING 行 source 三者一致；
     * 锁内完成校验 → 来源 RESOLVED → Asset 写入 → Task 投影。取消竞态/来源冲突/
     * Asset 保存失败 → 整体回滚（Asset 不变化）。
     */
    @Transactional
    public ApplyResult applySourceSelection(ApplyCommand command) {
        return applySelection(command,null,null);
    }

    /** The internet review service saves its validated patch in the same transaction.
     * This command only closes that review; it cannot adopt arbitrary source metadata. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID confirmInternetChoice(UUID taskId,UUID expectedDecisionId) {
        var ctx=lockOrdered(taskId);
        assertRunUsable(ctx.run(),ctx.task());
        if(ctx.run()==null||ctx.run().getBookPlan()==null||!"PENDING_ARBITRATION".equals(ctx.task().getStatus()))
            throw new IllegalStateException("当前任务不能确认互联网资料");
        var pending=sourceArbitrationRepository.findByTaskIdAndStatus(taskId,PipelineSourceArbitration.STATUS_PENDING);
        if(pending.size()!=1||!com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE.equals(pending.get(0).getSourceId()))
            throw new SourceArbitrationConflictException("当前待确认资料已变化");
        var row=pending.get(0);
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(ctx.task(),row.getId(),expectedDecisionId);
        row.setStatus(PipelineSourceArbitration.STATUS_RESOLVED);
        row.setResolvedAt(LocalDateTime.now());
        sourceArbitrationRepository.save(row);
        // 确认互联网资料同样是"对当前等待阶段的一次用户裁决"：发出续跑凭据。
        markResumeRequested(ctx.task());
        return ctx.run().getId();
    }

    @Transactional
    public ApplyResult applySourceSelectionWithCover(ApplyCommand command,
            com.unifiedmedia.cms.pipeline.core.VfsFile cover,com.unifiedmedia.cms.entity.StorageNode storage) {
        return applySelection(command,cover,storage);
    }

    private ApplyResult applySelection(ApplyCommand command,
            com.unifiedmedia.cms.pipeline.core.VfsFile cover,com.unifiedmedia.cms.entity.StorageNode storage) {
        assertValidSourceId(command.source());

        // ── 锁序：Job → Run → Task → SourceArbitration ──
        LockedContext ctx = lockOrdered(command.taskId());
        PipelineTask task = ctx.task();
        PipelineRun run = ctx.run();
        // 归属校验以锁定后的对象为权威
        if(run!=null&&run.getBookPlan()!=null&&command.assetId()==null)
            throw new IllegalArgumentException("采用资料必须明确本次任务的作品归属");
        if (run != null && !Objects.equals(task.getRunId(), run.getId())) {
            throw new IllegalStateException("Task 不属于当前 Run（归属漂移），拒绝 apply");
        }
        if (run != null && !Objects.equals(run.getJobId(), task.getJobId())) {
            throw new IllegalStateException("Run 不属于该 Job，拒绝 apply");
        }
        if (task.getStatus() != null && isTerminalTask(task.getStatus())) {
            throw new IllegalStateException("Task 已终态（" + task.getStatus() + "），拒绝 apply");
        }
        if (run != null && (run.getStatus() == PipelineRunStatus.CANCELLING
                || run.getStatus() == PipelineRunStatus.CANCELLED)) {
            throw new IllegalStateException("Run 正在取消/已取消，apply 拒绝（取消优先）");
        }
        if (command.assetId() != null
                && (task.getAssetId() == null || !task.getAssetId().equals(command.assetId()))) {
            throw new IllegalArgumentException("assetId 与任务归属不一致（拒绝跨资产写入）");
        }

        // ── 来源裁决校验（支持跨来源采用：如长佩暂停，采用已核实的晋江结果并继续原任务）──
        List<PipelineSourceArbitration> pending =
                sourceArbitrationRepository.findByTaskIdAndStatus(
                        command.taskId(), PipelineSourceArbitration.STATUS_PENDING);
        if (pending.size() != 1) {
            throw new IllegalStateException("当前待裁决来源不唯一或不存在（" + pending.size() + " 行）");
        }
        PipelineSourceArbitration row = pending.get(0);
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(task,row.getId(),command.expectedDecisionId());
        boolean crossSource = !row.getSourceId().equals(command.source());
        if (com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE.equals(row.getSourceId()) && crossSource && jdbcTemplate != null) {
            String emptyPatch;
            try {
                var om = objectMapper != null ? objectMapper : new com.fasterxml.jackson.databind.ObjectMapper();
                emptyPatch = om.writeValueAsString(new com.unifiedmedia.cms.pipeline.core.EnrichmentResult(
                        com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE, java.util.Map.of(), -1000));
            } catch (Exception invalid) {
                throw new IllegalStateException("互联网裁决状态无法保存");
            }
            int closed = jdbcTemplate.update("""
                    UPDATE pipeline_internet_supplements i
                    SET review_patch = CAST(? AS jsonb), review_pending = false
                    FROM pipeline_tasks t
                    WHERE i.task_id = ? AND i.task_id = t.id
                      AND i.input_hash = t.input_content_hash
                      AND i.review_pending AND i.state = 'COMPLETED'
                    """, emptyPatch, command.taskId());
            if (closed != 1) {
                throw new SourceArbitrationConflictException("当前待确认资料已变化，请刷新后重试");
            }
        }

        // ── 来源 RESOLVED（先裁决后资产：取消/冲突时 Asset 不写）──
        row.setStatus(PipelineSourceArbitration.STATUS_RESOLVED);
        if (crossSource) {
            String note = "跨来源采用 " + command.source() + " 结果";
            String prev = row.getSafeSummary();
            String combined = prev == null || prev.isBlank() ? note : prev + "；" + note;
            row.setSafeSummary(combined.length() > 500 ? combined.substring(0, 500) : combined);
        }
        row.setResolvedAt(LocalDateTime.now());
        sourceArbitrationRepository.save(row);

        // ── Asset 写入（同事务；失败整体回滚；assetId 为空 = 仅裁决轻量路径）──
        if (command.assetId() != null) {
        Asset managedAsset = assetRepository.lockContentOwner(command.assetId())
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + command.assetId()));
        com.unifiedmedia.cms.pipeline.core.AssetDraft draft = command.assetDraft();
        // The external URL is a transport input, never persistent metadata authority.
        if(draft!=null) draft.setCoverUrlDirect(null);
        if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null)
            throw new IllegalStateException("本次记录对应的版本已删除");
        if(task.getContentVersionId()!=null) {
            versionDrafts.applyManual(managedAsset,task.getContentVersionId(),draft,command.detailDraft());
        } else if(taskMetadata.needed(task,managedAsset)) {
            taskMetadata.applyManual(task,managedAsset,draft,command.detailDraft());
        } else {
        if (draft != null) {
            draft.setDataSource(com.unifiedmedia.cms.pipeline.core.AssetDraft.DataSource.MANUAL);
            assetDraftMapper.mergeManualDraftToEntity(draft, managedAsset);
            assetSyncService.syncPendingData(draft, managedAsset);
            assetRepository.save(managedAsset);
        }
        if (command.detailDraft() != null) {
            BookDetail bookDetail = bookDetailRepository.findByAssetId(command.assetId())
                    .orElseGet(() -> BookDetail.builder().assetId(command.assetId()).build());
            mediaDetailDraftMapper.mergeManualDraftToEntity(command.detailDraft(), bookDetail);
            bookDetailRepository.save(bookDetail);
        }
        }

        if(cover!=null) taskImages.accept(task,cover,storage);
        }

        // ── Task 投影 ──
        if(run!=null&&run.getBookPlan()!=null&&!com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE.equals(row.getSourceId()))
            metadataCheckpoints.completeDecision(task,row.getSourceId(),true,crossSource);
        markResumeRequested(task);

        return new ApplyResult(task.getId(), run != null ? run.getId() : null, command.source());
    }

    // ══════════════════════════════════════════════════════════════
    //  skipCurrentSource / skipAllSources
    // ══════════════════════════════════════════════════════════════

    /** skip 当前来源（锁序内：校验取消/归属 → 唯一 PENDING → SKIPPED）。 */
    @Transactional
    public SkipResult skipCurrentSource(UUID taskId, String sourceId) {
        return skipCurrentSource(taskId,sourceId,null);
    }

    @Transactional
    public SkipResult skipCurrentSource(UUID taskId,String sourceId,UUID expectedDecisionId) {
        assertValidSourceId(sourceId);
        LockedContext ctx = lockOrdered(taskId);
        PipelineTask task = ctx.task();
        PipelineRun run = ctx.run();
        assertRunUsable(run, task);

        List<PipelineSourceArbitration> pending =
                sourceArbitrationRepository.findByTaskIdAndStatus(
                        taskId, PipelineSourceArbitration.STATUS_PENDING);
        if (pending.size() != 1) {
            throw new IllegalStateException("当前待裁决来源不唯一或不存在（" + pending.size() + " 行）");
        }
        PipelineSourceArbitration row = pending.get(0);
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(task,row.getId(),expectedDecisionId);
        if (!row.getSourceId().equals(sourceId)) {
            throw new SourceArbitrationConflictException(
                    "source 与当前待裁决来源不一致（当前 PENDING: " + row.getSourceId() + "）");
        }
        row.setStatus(PipelineSourceArbitration.STATUS_SKIPPED);
        row.setResolvedAt(LocalDateTime.now());
        sourceArbitrationRepository.save(row);
        if(run!=null&&run.getBookPlan()!=null&&!com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE.equals(sourceId))
            metadataCheckpoints.completeDecision(task,sourceId,false,false);
        // 与 apply/confirmInternetChoice 同一交接契约：裁决提交即写入"已确认资料"标记，
        // 它同时是恢复请求的持久凭据 —— 提交后派发若撞上同作业其他任务正在执行
        // （Run 仍持有执行权），由该执行释放执行权后接手续跑，不要求用户重复点击。
        markResumeRequested(task);
        return new SkipResult(taskId, run != null ? run.getId() : null, sourceId, false);
    }

    /** skip-all：合法待裁决 Task 上执行；现有 PENDING 行显式 SKIPPED。 */
    @Transactional
    public SkipResult skipAllSources(UUID taskId) {
        return skipAllSources(taskId,null);
    }

    @Transactional
    public SkipResult skipAllSources(UUID taskId,UUID expectedDecisionId) {
        LockedContext ctx = lockOrdered(taskId);
        PipelineTask task = ctx.task();
        PipelineRun run = ctx.run();
        assertRunUsable(run, task);
        if (!PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus())) {
            throw new IllegalStateException("skipAll 只能在待裁决（PENDING_ARBITRATION）任务上执行");
        }
        List<PipelineSourceArbitration> pending = sourceArbitrationRepository.findByTaskIdAndStatus(
                taskId, PipelineSourceArbitration.STATUS_PENDING);
        if (pending.isEmpty()) {
            throw new SourceArbitrationConflictException(
                    "当前任务没有待处理的来源裁决，拒绝 skipAll");
        }
        for (PipelineSourceArbitration row : pending) {
            com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(task,row.getId(),expectedDecisionId);
            if(run!=null&&run.getBookPlan()!=null&&!com.unifiedmedia.cms.product.OrganizerInternetService.REVIEW_SOURCE.equals(row.getSourceId()))
                metadataCheckpoints.completeDecision(task,row.getSourceId(),false,true);
            row.setStatus(PipelineSourceArbitration.STATUS_SKIPPED);
            row.setResolvedAt(LocalDateTime.now());
            sourceArbitrationRepository.save(row);
        }
        task.setSourceArbitrationMode(SourceArbitrationService.MODE_SKIP_ALL);
        taskRepository.save(task);
        markResumeRequested(task);
        return new SkipResult(taskId, run != null ? run.getId() : null, null, true);
    }

    /**
     * 决策提交 → 恢复派发的交接凭据（同一事务内落库）。
     * <p>
     * 任务仍停在 {@code PENDING_ARBITRATION}，凭据绑定<b>本次</b>等待阶段
     * （{@code waiting.kind}）：只有用户真的提交了这一阶段的裁决才会有凭据，
     * 执行接管时消费，进入下一等待阶段时失效。因此提交后派发失败不会丢恢复请求，
     * 也不会有未确认的新阶段被误续跑（见 {@link ResumeCredential}）。
     * {@code scrapeStatus} 只是界面展示的"已确认资料"，不再承担授权含义。
     */
    private void markResumeRequested(PipelineTask task) {
        task.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
        ResumeCredential.grant(task);
        taskRepository.save(task);
    }

    // ── 内部 ──

    private void assertRunUsable(PipelineRun run, PipelineTask task) {
        if (run != null && !Objects.equals(task.getRunId(), run.getId())) {
            throw new IllegalStateException("Task 不属于当前 Run（归属漂移），拒绝操作");
        }
        if (run != null && !Objects.equals(run.getJobId(), task.getJobId())) {
            throw new IllegalStateException("Run 不属于该 Job，拒绝操作");
        }
        if (task.getStatus() != null && isTerminalTask(task.getStatus())) {
            throw new IllegalStateException("Task 已终态（" + task.getStatus() + "），拒绝操作");
        }
        if (run != null && (run.getStatus() == PipelineRunStatus.CANCELLING
                || run.getStatus() == PipelineRunStatus.CANCELLED)) {
            throw new IllegalStateException("Run 正在取消/已取消，拒绝操作（取消优先）");
        }
    }

    private static boolean isTerminalTask(String status) {
        return PipelineTaskStatus.SUCCESS.name().equals(status)
                || PipelineTaskStatus.FAILED.name().equals(status)
                || PipelineTaskStatus.CANCELLED.name().equals(status)
                || PipelineTaskStatus.SKIPPED.name().equals(status);
    }

    /** sourceId 通用格式校验（非空、长度 ≤64、安全字符；不做来源白名单）。 */
    private static void assertValidSourceId(String sourceId) {
        if (sourceId == null || sourceId.isBlank() || sourceId.length() > 64
                || !sourceId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("非法来源 sourceId（拒绝处理）");
        }
    }

    /** 稳定 409：来源/状态冲突（Controller 映射 HTTP）。 */
    public static class SourceArbitrationConflictException extends IllegalStateException {
        public SourceArbitrationConflictException(String message) { super(message); }
    }

    /** 稳定 404：任务不存在。 */
    public static class SourceArbitrationNotFoundException extends IllegalArgumentException {
        public SourceArbitrationNotFoundException(String message) { super(message); }
    }
}
