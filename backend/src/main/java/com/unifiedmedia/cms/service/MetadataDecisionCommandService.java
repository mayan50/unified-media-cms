package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.PipelineMetadataDecision;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.MediaDetailDraft;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.sync.AssetSyncService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * PLUGIN-03C 三.4：元数据完整性裁决命令服务（与 SourceArbitrationCommandService 同一
 * 锁序 Job → Run → Task → Decision；取消优先；乐观锁并发收口）。
 *
 * <ul>
 *   <li>{@link #supplyFields} — 人工补充一个或多个字段：写入正常 Asset/BookDetail +
 *       关系表，标记人工来源并自动加字段锁（防后续自动化覆盖；人工仍可编辑/解锁）；</li>
 *   <li>{@link #waiveFields} — "本次允许缺失并继续"：仅当前 Task/Run 裁决 WAIVED，
 *       不修改模板默认规则；恢复后不因同一批字段重复裁决。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MetadataDecisionCommandService {

    /** 补充命令：字段名 → 人工值（标量字段）；LockFields 由服务端推导，不信任客户端。 */
    public record SupplyCommand(UUID taskId, Map<String, Object> fieldValues,UUID expectedDecisionId) {
        public SupplyCommand(UUID taskId,Map<String,Object> fieldValues) { this(taskId,fieldValues,null); }
    }

    public record SupplyResult(UUID taskId, UUID runId, java.util.List<String> suppliedFields, boolean waived) {}

    /** 稳定 409：状态冲突。 */
    public static class MetadataDecisionConflictException extends IllegalStateException {
        public MetadataDecisionConflictException(String message) { super(message); }
    }

    /** 稳定 404。 */
    public static class MetadataDecisionNotFoundException extends IllegalArgumentException {
        public MetadataDecisionNotFoundException(String message) { super(message); }
    }

    private final PipelineMetadataDecisionRepository repository;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final AssetRepository assetRepository;
    private final BookDetailRepository bookDetailRepository;
    private final AssetDraftMapper assetDraftMapper;
    private final MediaDetailDraftMapper mediaDetailDraftMapper;
    private final AssetSyncService assetSyncService;
    private final ObjectMapper objectMapper;
    private final com.unifiedmedia.cms.content.BookVersionDraftService versionDrafts;
    private final com.unifiedmedia.cms.content.TaskMetadataStagingService taskMetadata;

    private static final Set<String> SUPPLYABLE_FIELDS = Set.of(
            "title", "author", "summary", "tagline", "categories", "tags",
            "language", "publisher", "publishedDate", "completionStatus", "rating");

    /** 人工补充字段（锁序 Job→Run→Task→Decision；取消优先；同事务）。 */
    @Transactional
    public SupplyResult supplyFields(SupplyCommand command) {
        if (command.fieldValues() == null || command.fieldValues().isEmpty()) {
            throw new IllegalArgumentException("必须至少补充一个字段");
        }
        var ctx = lockOrdered(command.taskId());
        PipelineMetadataDecision decision = requirePendingDecision(ctx);
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(ctx.task(),decision.getId(),command.expectedDecisionId());

        // ── 原子收口：缺失即列表全部 —— 一次提交必须覆盖当前记录的全部缺失字段 ──
        Set<String> missingFields = parseMissingFieldKeys(decision.getMissingFieldsJson());
        if (!SUPPLYABLE_FIELDS.containsAll(missingFields)) {
            throw new IllegalArgumentException("部分缺失字段不能在此处直接补充，请使用对应的人工编辑/上传入口或选择本次允许缺失");
        }
        if (!command.fieldValues().keySet().equals(missingFields)) {
            java.util.List<String> stillMissing = missingFields.stream()
                    .filter(f -> !command.fieldValues().containsKey(f)).sorted().toList();
            throw new IllegalArgumentException(
                    stillMissing.isEmpty()
                            ? "只能提交当前裁决列出的缺失字段"
                            : "必须一次补充全部缺失字段，仍缺: " + stillMissing);
        }
        Map<String, Object> normalizedValues = normalizeSuppliedValues(command.fieldValues(), missingFields);

        // ── Asset 写入（人工来源 + 自动字段锁）──
        UUID assetId = ctx.task().getAssetId();
        if (assetId == null) {
            throw new MetadataDecisionConflictException("任务尚未关联资产，不能提交元数据裁决");
        }
        {
            Asset asset = assetRepository.lockContentOwner(assetId)
                    .orElseThrow(() -> new MetadataDecisionConflictException("关联资产不存在，不能提交元数据裁决"));
            AssetDraft draft = new AssetDraft();
            MediaDetailDraft detailDraft = new com.unifiedmedia.cms.pipeline.core.BookDetailDraft();
            normalizedValues.forEach((field, value) -> applyToDraft(draft, detailDraft, field, value));
            // 人工来源标记 + 自动加锁（防自动化覆盖；人工仍可编辑/解锁）
            draft.setDataSource(AssetDraft.DataSource.MANUAL);
            if(ctx.task().getContentVersionSnapshot()!=null && ctx.task().getContentVersionId()==null)
                throw new MetadataDecisionConflictException("本次记录对应的版本已删除");
            if(ctx.task().getContentVersionId()!=null) {
                versionDrafts.applyManual(asset,ctx.task().getContentVersionId(),draft,detailDraft);
            } else if(taskMetadata.needed(ctx.task(),asset)) {
                taskMetadata.applyManual(ctx.task(),asset,draft,detailDraft);
            } else {
            assetDraftMapper.mergeDraftToEntity(draft, asset);
            assetSyncService.syncPendingData(draft, asset);
            assetRepository.save(asset);
            if (detailDraft != null) {
                BookDetail bookDetail = bookDetailRepository.findByAssetId(assetId)
                        .orElseGet(() -> BookDetail.builder().assetId(assetId).build());
                mediaDetailDraftMapper.mergeDraftToEntity(detailDraft, bookDetail);
                bookDetailRepository.save(bookDetail);
            }
            }
        }

        // ── Decision PENDING → RESOLVED（乐观锁：@Version 并发只一次生效）──
        decision.setStatus(PipelineMetadataDecision.STATUS_RESOLVED);
        decision.setSuppliedValuesJson(safeJson(normalizedValues));
        decision.setResolvedAt(LocalDateTime.now());
        repository.saveAndFlush(decision);
        log.info("[MetadataDecision] task {} RESOLVED with supplied fields {}",
                command.taskId(), normalizedValues.keySet());
        // 用户提交了"必填资料"这一等待阶段的裁决：发出续跑凭据（接管时消费，进入下一阶段失效）。
        ResumeCredential.grant(ctx.task());
        taskRepository.save(ctx.task());
        // ★ PLUGIN-03C 三.4：恢复派发由调用方（Controller）在命令事务提交后执行
        //   （与来源仲裁 apply 相同的提交后语义；命令服务保持单一职责）。
        return new SupplyResult(command.taskId(), ctx.run() != null ? ctx.run().getId() : null,
                List.copyOf(normalizedValues.keySet()), false);
    }

    /** 本次允许缺失并继续（WAIVED；不改模板默认规则；恢复不重复裁决）。 */
    @Transactional
    public SupplyResult waiveFields(UUID taskId) {
        return waiveFields(taskId,null);
    }

    @Transactional
    public SupplyResult waiveFields(UUID taskId,UUID expectedDecisionId) {
        var ctx = lockOrdered(taskId);
        PipelineMetadataDecision decision = requirePendingDecision(ctx);
        com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(ctx.task(),decision.getId(),expectedDecisionId);
        decision.setStatus(PipelineMetadataDecision.STATUS_WAIVED);
        decision.setSuppliedValuesJson("{\"waived\":true}");
        decision.setResolvedAt(LocalDateTime.now());
        repository.saveAndFlush(decision);
        log.info("[MetadataDecision] task {} WAIVED", taskId);
        // "本次允许缺失"也是一次明确的用户裁决：同样发出续跑凭据。
        ResumeCredential.grant(ctx.task());
        taskRepository.save(ctx.task());
        return new SupplyResult(taskId, ctx.run() != null ? ctx.run().getId() : null, List.of(), true);
    }

    // ── 内部 ──

    private record DecisionContext(PipelineTask task, PipelineRun run) {}

    private DecisionContext lockOrdered(UUID taskId) {
        var locator = taskRepository.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new MetadataDecisionNotFoundException("任务不存在"));
        runRepository.lockJobForUpdate(locator.getJobId())
                .orElseThrow(() -> new MetadataDecisionNotFoundException("作业不存在"));
        PipelineRun run = locator.getRunId() != null
                ? runRepository.lockById(locator.getRunId())
                    .orElseThrow(() -> new MetadataDecisionNotFoundException("运行不存在"))
                : null;
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new MetadataDecisionNotFoundException("任务不存在"));
        if (!locator.getJobId().equals(task.getJobId())
                || !java.util.Objects.equals(locator.getRunId(), task.getRunId())
                || (run != null && (!run.getJobId().equals(task.getJobId())
                    || !run.getId().equals(task.getRunId())))) {
            throw new MetadataDecisionConflictException("任务归属已变化，拒绝操作");
        }
        if (run != null && (run.getStatus() == PipelineRunStatus.CANCELLING
                || run.getStatus() == PipelineRunStatus.CANCELLED)) {
            throw new MetadataDecisionConflictException("Run 正在取消/已取消，拒绝操作（取消优先）");
        }
        if (!com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus.PENDING_ARBITRATION.name()
                .equals(task.getStatus())) {
            throw new MetadataDecisionConflictException("任务不再处于待裁决状态，拒绝操作");
        }
        return new DecisionContext(task, run);
    }

    private PipelineMetadataDecision requirePendingDecision(DecisionContext ctx) {
        var decision = repository.lockByTaskId(ctx.task().getId())
                .orElseThrow(() -> new MetadataDecisionNotFoundException("该任务没有元数据完整性裁决记录"));
        if (ctx.run() == null || !ctx.run().getId().equals(decision.getRunId())) {
            throw new MetadataDecisionConflictException("裁决记录归属已变化，拒绝操作");
        }
        if (!PipelineMetadataDecision.STATUS_PENDING.equals(decision.getStatus())) {
            throw new MetadataDecisionConflictException("裁决状态已变化（" + decision.getStatus() + "），拒绝重复提交");
        }
        return decision;
    }

    /** 从安全 JSON（[{field,label}...]）解析缺失字段键集合；损坏数据必须 fail closed。 */
    private java.util.Set<String> parseMissingFieldKeys(String json) {
        if (json == null || json.isBlank()) {
            throw new MetadataDecisionConflictException("裁决记录缺失字段数据损坏，拒绝操作");
        }
        try {
            java.util.List<?> list = objectMapper.readValue(json, java.util.List.class);
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            for (Object o : list) {
                if (o instanceof java.util.Map<?, ?> m && m.get("field") instanceof String f) {
                    out.add(f);
                }
            }
            if (out.isEmpty()) {
                throw new MetadataDecisionConflictException("裁决记录缺失字段数据损坏，拒绝操作");
            }
            return java.util.Set.copyOf(out);
        } catch (Exception e) {
            if (e instanceof MetadataDecisionConflictException conflict) throw conflict;
            throw new MetadataDecisionConflictException("裁决记录缺失字段数据损坏，拒绝操作");
        }
    }

    private void applyToDraft(AssetDraft draft, MediaDetailDraft detailDraft,
                              String field, Object value) {
        var synthetic = new java.util.LinkedHashMap<String, com.unifiedmedia.cms.pipeline.core.FieldValue>();
        synthetic.put(field, com.unifiedmedia.cms.pipeline.core.FieldValue.locked(
                value, com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        new com.unifiedmedia.cms.pipeline.sync.DefaultMetadataMergeStrategy().merge(
                draft, detailDraft, new com.unifiedmedia.cms.pipeline.core.EnrichmentResult("manual_supplement", synthetic),
                com.unifiedmedia.cms.pipeline.core.Confidence.LOW);
    }

    private Map<String, Object> normalizeSuppliedValues(Map<String, Object> values, Set<String> fields) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (String field : fields) {
            Object raw = values.get(field);
            Object value;
            if ("categories".equals(field) || "tags".equals(field)) {
                java.util.List<String> items;
                if (raw instanceof java.util.Collection<?> collection) {
                    items = collection.stream().map(String::valueOf).map(String::trim)
                            .filter(s -> !s.isBlank()).distinct().toList();
                } else {
                    items = java.util.Arrays.stream(String.valueOf(raw).split("[,，]"))
                            .map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
                }
                value = items;
            } else if ("rating".equals(field)) {
                try {
                    value = new java.math.BigDecimal(String.valueOf(raw).trim());
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("评分必须是有效数字");
                }
            } else {
                value = raw == null ? "" : String.valueOf(raw).trim();
            }
            if (com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker.isMissing(value)) {
                throw new IllegalArgumentException("补充字段不能为空: " + field);
            }
            normalized.put(field, value);
        }
        return Map.copyOf(normalized);
    }

    /** 安全 JSON（值截断 + 字段名白名单化；不含 URL 查询/凭据）。 */
    private String safeJson(Map<String, Object> values) {
        try {
            Map<String, Object> safe = new LinkedHashMap<>();
            values.forEach((k, v) -> {
                String s = v == null ? "" : SafeErrorSummaries.summarize(String.valueOf(v));
                safe.put(k, s != null && s.length() > 200 ? s.substring(0, 200) : s);
            });
            return objectMapper.writeValueAsString(safe);
        } catch (Exception e) {
            return "{}";
        }
    }
}
