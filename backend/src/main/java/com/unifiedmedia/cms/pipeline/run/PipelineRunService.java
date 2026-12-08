package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * PipelineRun 服务 — Run 的创建（含并发防护与配置快照）、状态聚合、Job 兼容状态投影。
 * <p>
 * 关键语义（DEV-03）：
 * <ul>
 *   <li>权威执行状态属于 {@link PipelineRun}；{@link PipelineJob#getStatus()} 只是
 *       "最新 Run 状态"的兼容投影，每次 Run 状态变化时同步更新，前端改造后（DEV-04+）再评估移除。</li>
 *   <li>快照不可变：创建 Run 时对 Job 配置做深拷贝，之后 Job 的修改不影响已创建的 Run。</li>
 *   <li>同一 Job 同时只允许一个活跃（QUEUED/RUNNING）Run：以 Job 行悲观锁 +
 *       数据库部分唯一索引双重保证。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PipelineRunService {

    private final PipelineRunRepository runRepository;
    private final PipelineJobRepository jobRepository;
    private final PipelineTaskRepository taskRepository;
    private final List<PipelineEventListener> eventListeners;
    /** SEC-01A：服务端只读快照脱敏（对外 DTO 使用，不修改原始 Run 快照）。 */
    private final SensitiveConfigSanitizer sensitiveSanitizer;
    private final com.unifiedmedia.cms.plugin.PluginRuntimeGate pluginRuntime;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private List<JobRunStarter> runStarters = JobRunStarters.statelessDefaults();

    // ==================== Run 创建 ====================

    /**
     * 启动 Job：在单事务内锁定 Job 行 → 校验无活跃 Run → 创建 Run 与配置快照。
     * <p>
     * 并发防护：{@code lockJobForUpdate}（PESSIMISTIC_WRITE）将"检查活跃 Run → 插入 Run"
     * 串行化；并发第二次调用在锁释放后检查到活跃 Run，抛出 {@link ActiveRunExistsException}。
     * 迁移脚本同时在数据库建立 (job_id) WHERE status IN ('QUEUED','RUNNING') 的部分唯一索引兜底。
     * <p>
     * ⚠️ 本方法不触发异步执行 — 异步执行由 {@link #scheduleExecutionAfterCommit(PipelineRun)}
     * 在事务提交后调度，避免读到未提交数据。
     */
    @Transactional
    public PipelineRun createRun(UUID jobId, RunTriggerType triggerType) {
        return pluginRuntime.submission(()->createRunWithPlugins(jobId,triggerType));
    }
    private PipelineRun createRunWithPlugins(UUID jobId, RunTriggerType triggerType) {
        // 1. 行级锁：串行化同一 Job 的并发启动
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Job not found: " + jobId));

        // 2. 活跃 Run 校验（锁内检查，竞态被串行化；CANCELLING 属于活跃态，同样阻塞新 Run）
        if (runRepository.existsByJobIdAndStatusIn(jobId, PipelineRunStatus.activeStatusNames())) {
            throw new ActiveRunExistsException("Job 已有正在排队/执行/取消中的 Run，不能重复启动");
        }

        PipelineJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Job not found: " + jobId));

        if (runStarters != null) {
            for (JobRunStarter starter : runStarters) {
                if (starter.supports(job)) {
                    var run = runRepository.save(starter.prepareRun(job, triggerType));
                    syncJobCompatStatus(job, PipelineRunStatus.QUEUED);
                    return run;
                }
            }
        }

        throw new IllegalStateException("旧节点编排已退役，此记录仅供查看；请重新发起整理");
    }

    /** 事务提交后再异步执行该 Run（若事务回滚则不会执行） */
    public void executeAfterCommit(PipelineRun run, java.util.function.Consumer<UUID> executor) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            executor.accept(run.getId());
                        }
                    });
        } else {
            // 无事务上下文（如测试/调度器），直接调度
            executor.accept(run.getId());
        }
    }

    // ==================== 执行权领取（DEV-06B.1 QUEUED 启动竞态保护） ====================

    /**
     * 领取 Run 执行权（DEV-06B.1）— 关闭"取消 vs 迟到 worker"竞态：
     * <p>
     * 场景：worker 从线程池取出任务前，Run 已被用户从 QUEUED 同步取消为
     * CANCELLED。旧实现（executeRunInternal 无条件写 RUNNING）会把已取消的
     * Run 复活为 RUNNING。本方法在单事务内以 Run 行锁 + 状态条件更新原子领取：
     * <ul>
     *   <li>QUEUED → 原子转 RUNNING（startedAt=now），返回 {@code claimed()}=true，
     *       {@code freshlyClaimed()}=true 且 {@code run()} 为数据库更新后的权威实体
     *       （状态=RUNNING、startedAt 非空 —— 批量更新通过
     *       {@code clearAutomatically=true} 清空一级缓存后重读，绝非调用前的陈旧实体）；</li>
     *   <li>RUNNING → 合法的 continue/重入，返回 {@code claimed()}=true 且
     *       {@code freshlyClaimed()}=false（不覆盖 startedAt、不发重复事件），
     *       {@code run().startedAt} 与领取前一致；</li>
     *   <li>CANCELLING / CANCELLED → {@code claimed()}=false：worker 直接退出，
     *       绝不把取消态当 FAILED 处理、不做图解析/扫描/节点工作；</li>
     *   <li>其他终态（SUCCESS/FAILED/PENDING_ARBITRATION/SKIPPED）→
     *       {@code claimed()}=false：不能重新进入执行；</li>
     *   <li>Run 不存在 / 归属 Job 变化 → {@code claimed()}=false。</li>
     * </ul>
     * 状态条件更新同时要求 executionOwner 为空：激活后的运行只能被一个 worker 领取，
     * RUNNING 不代表允许已有 worker 重入。取消提交后的领取也不会复活运行。
     */
    @Transactional
    public RunExecutionClaim claimForExecution(UUID runId) {
        PipelineRun run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            log.warn("[PipelineRunService] claimForExecution: run {} not found", runId);
            return RunExecutionClaim.notClaimed(runId, null);
        }
        // QUEUED（被取消或尚未执行）与 RUNNING（continue/重入）才可能领取
        UUID owner = UUID.randomUUID();
        int updated = runRepository.claimForExecution(runId, LocalDateTime.now(), owner);
        if (updated == 0) {
            // 重新读取终态（CANCELLING/CANCELLED 或其他终态），用于日志与结果
            PipelineRun current = runRepository.findById(runId).orElse(null);
            log.info("[PipelineRunService] claimForExecution: run {} not claimable (status={}), worker exits",
                    runId, current != null ? current.getStatus() : "GONE");
            return RunExecutionClaim.notClaimed(runId,
                    current != null ? current.getStatus() : null);
        }
        PipelineRun claimed = runRepository.findById(runId).orElseThrow();
        // ★ DEV-06B.1A：批量 UPDATE 已通过 clearAutomatically=true 清空一级缓存，
        // 本次重读必然从数据库加载最新状态（QUEUED→RUNNING + startedAt），
        // 不可能返回领取前的缓存实体。
        // fresh 判定：领取前读到的状态（run）是否为 QUEUED。
        // 行锁 + 条件更新串行化了领取与取消：run 读到 QUEUED → 本事务把它提升为 RUNNING
        boolean freshlyClaimed = run.getStatus() == PipelineRunStatus.QUEUED;
        log.info("[PipelineRunService] Run {} execution claimed ({} → RUNNING)",
                runId, freshlyClaimed ? "QUEUED" : "RUNNING(重入)");
        return new RunExecutionClaim(runId, claimed.getJobId(), claimed, true, freshlyClaimed, owner);
    }

    /**
     * 执行权领取结果（DEV-06B.1）— worker 依据本结果决定执行或静默退出。
     */
    public record RunExecutionClaim(UUID runId, UUID jobId, PipelineRun run,
                                    boolean claimed, boolean freshlyClaimed, UUID owner) {
        static RunExecutionClaim notClaimed(UUID runId, PipelineRunStatus status) {
            return new RunExecutionClaim(runId, null, null, false, false, null);
        }
    }

    @Transactional
    public void releaseExecution(RunExecutionClaim claim) {
        if (claim != null && claim.claimed()) {
            runRepository.releaseExecution(claim.runId(), java.util.Objects.requireNonNull(claim.owner()));
        }
    }

    // ==================== 状态聚合与兼容投影 ====================

    /**
     * 实时进度聚合 — 单个 Task 状态变化后调用。
     * <p>
     * 只负责把 Run 保持在正确的活动状态：存在 QUEUED/RUNNING Task 时 Run 保持
     * RUNNING；绝不在本次文件调度结束前进终态（最终聚合由 Run 执行器统一执行）。
     */
    @Transactional
    public void updateRunProgress(UUID runId) {
        PipelineRun run = runRepository.findById(runId).orElse(null);
        if (run == null || run.getStatus() != PipelineRunStatus.RUNNING) return;
        List<PipelineTask> tasks = taskRepository.findByRunIdOrderByCreatedAtAsc(runId);
        PipelineRunStatus aggregated = aggregate(tasks);
        // 存在活动 Task → 聚合为 RUNNING，与当前一致；不进终态
        if (aggregated == PipelineRunStatus.RUNNING) return;
        // 全部 Task 暂时无活动者（例如串行间隙），也保持 RUNNING 等待执行器最终聚合
        log.debug("[PipelineRunService] Run {} progress: {} task(s) done so far, keep RUNNING", runId, tasks.size());
    }

    /**
     * 最终聚合 — 由 Run 执行器在本次文件调度全部结束（或异常退出）后统一调用；
     * 单 Task retry/resume 完成后也调用（此时若无活动 Task 则进入终态）。
     * <p>
     * 规则：存在 QUEUED/RUNNING Task → 不得进入终态（保持 RUNNING）；
     * 全部成功才 SUCCESS；无活动 Task 且至少一个失败才 FAILED；
     * 进入终态后才设置 finishedAt，并同步 Job 兼容投影。
     */
    @Transactional
    public void finalizeRun(UUID runId) {
        PipelineRun run = runRepository.findById(runId).orElse(null);
        if (run == null) return;
        // 已进入终态（如统一失败边界 markRunFailed/failRun 已写入明确 errorMessage）→ 保留，
        // 不用聚合结果覆盖；continue/retry 需要先经 activateRun 把 Run 切回活动状态
        if (run.getStatus().isTerminal()) {
            log.debug("[PipelineRunService] Run {} already terminal ({}), keep", runId, run.getStatus());
            return;
        }
        // ★ DEV-06A：CANCELLING 是活动态但不受普通聚合管辖 —— 取消已请求，
        //   执行器将在安全检查点把 Run 推进到 CANCELLED；普通 Task 聚合
        //   不得覆盖成 SUCCESS / FAILED / SKIPPED / PENDING_ARBITRATION
        if (run.getStatus() == PipelineRunStatus.CANCELLING) {
            log.debug("[PipelineRunService] Run {} is CANCELLING, skip normal aggregation", runId);
            return;
        }

        List<PipelineTask> tasks = taskRepository.findByRunIdOrderByCreatedAtAsc(runId);
        PipelineRunStatus newStatus = aggregate(tasks);

        if (newStatus == PipelineRunStatus.RUNNING) {
            // 仍有活动 Task（如另一文件还在执行）→ 保持 RUNNING，等待后续最终聚合
            if (run.getStatus() != PipelineRunStatus.RUNNING) {
                run.setStatus(PipelineRunStatus.RUNNING);
                run.setFinishedAt(null);
                runRepository.save(run);
                log.info("[PipelineRunService] Run {} back to RUNNING (active tasks present)", runId);
            }
            return;
        }

        if (newStatus != run.getStatus()) {
            run.setStatus(newStatus);
            if (newStatus.isTerminal()) {
                run.setFinishedAt(LocalDateTime.now());
            }
            // Run 可能由历史版本或旁路写入过错误信息；不论错误来自何处，
            // 最终保存及 WS 发布前都必须重过公开诊断边界。
            String safeExistingError = SafeErrorSummaries.summarize(run.getErrorMessage());
            run.setErrorMessage(safeExistingError != null && safeExistingError.length() > 255
                    ? safeExistingError.substring(0, 255) : safeExistingError);
            // 聚合为 FAILED 时，若 Run 尚无错误信息，从失败的 Task 提取，保证可诊断
            if (newStatus == PipelineRunStatus.FAILED
                    && (run.getErrorMessage() == null || run.getErrorMessage().isBlank())) {
                tasks.stream()
                        .filter(t -> PipelineTaskStatus.FAILED.name().equals(t.getStatus()))
                        .map(PipelineTask::getErrorMessage)
                        .filter(m -> m != null && !m.isBlank())
                        .findFirst()
                        // ★ PLUGIN-03A.3 三：历史/旁路 raw Task.errorMessage 不得传播到
                        //   Run / WS —— 聚合写入前再次过统一脱敏边界（幂等）。
                        .map(SafeErrorSummaries::summarize)
                        .map(m -> m != null && m.length() > 255 ? m.substring(0, 255) : m)
                        .ifPresent(run::setErrorMessage);
            }
            runRepository.save(run);
            log.info("[PipelineRunService] Run {} finalized → {}", runId, newStatus);
            for (var listener : eventListeners) {
                listener.onRunStatusChanged(run.getId(), run.getJobId(), newStatus.name(), run.getErrorMessage());
            }
            // Job 兼容投影：以最新 Run 的状态为准
            jobRepository.findById(run.getJobId()).ifPresent(job ->
                    syncJobCompatStatus(job, newStatus, run));
        }
    }

    /**
     * 任务状态聚合规则（DEV-03.2 明确优先级；DEV-06A.1 补充 CANCELLED）：
     * 1. 存在 PENDING/QUEUED/RUNNING Task → RUNNING（即使同时有失败）；
     * 2. 无活动 Task 且存在 FAILED → FAILED（含 FAILED+CANCELLED 组合）；
     * 3. 存在 PENDING_ARBITRATION → PENDING_ARBITRATION；
     * 4. 存在 CANCELLED → CANCELLED（DEV-06A.1：异常恢复/竞态/历史数据中，
     *    已取消 Task 不得被误报为 SUCCESS；FAILED+CANCELLED 因第 2 条为 FAILED）；
     * 5. 全部 SKIPPED → SKIPPED；
     * 6. 其余已完成组合（含 WARN，视为成功完成）→ SUCCESS。
     * <p>
     * 说明：正常取消由 Run 的 CANCELLING 状态主导（finalizeRun 对 CANCELLING 早退，
     * 不走本聚合）；本规则只兜底"Run 已非 CANCELLING 但 Task 含 CANCELLED"的异常路径。
     */
    public static PipelineRunStatus aggregate(List<PipelineTask> tasks) {
        if (tasks.isEmpty()) return PipelineRunStatus.QUEUED;
        // 1. 活动 Task 优先
        boolean hasActive = tasks.stream().anyMatch(t ->
                PipelineTaskStatus.RUNNING.name().equals(t.getStatus())
                        || PipelineTaskStatus.PENDING.name().equals(t.getStatus())
                        || PipelineTaskStatus.QUEUED.name().equals(t.getStatus()));
        if (hasActive) return PipelineRunStatus.RUNNING;
        // 2. 无活动 Task 且存在失败（FAILED+CANCELLED → FAILED）
        boolean hasFailed = tasks.stream().anyMatch(t -> PipelineTaskStatus.FAILED.name().equals(t.getStatus()));
        if (hasFailed) return PipelineRunStatus.FAILED;
        // 3. 待裁决
        boolean hasArbitration = tasks.stream().anyMatch(t -> PipelineTaskStatus.PENDING_ARBITRATION.name().equals(t.getStatus()));
        if (hasArbitration) return PipelineRunStatus.PENDING_ARBITRATION;
        // 4. 存在已取消（DEV-06A.1：CANCELLED 不得落入 SUCCESS 兜底）
        boolean hasCancelled = tasks.stream().anyMatch(t -> PipelineTaskStatus.CANCELLED.name().equals(t.getStatus()));
        if (hasCancelled) return PipelineRunStatus.CANCELLED;
        // 5. 全部跳过
        boolean allSkipped = tasks.stream().allMatch(t -> PipelineTaskStatus.SKIPPED.name().equals(t.getStatus()));
        if (allSkipped) return PipelineRunStatus.SKIPPED;
        // 5.5 PLUGIN-03A：存在 WARN Task（BEST_EFFORT 节点最终失败降级 / 部分保存降级）
        //     且无失败/取消/裁决 → Run 保持完成但不伪装 SUCCESS（WARN 终态、非错误）
        boolean hasWarn = tasks.stream().anyMatch(t -> PipelineTaskStatus.WARN.name().equals(t.getStatus()));
        if (hasWarn) return PipelineRunStatus.WARN;
        // 6. 其余已完成组合
        return PipelineRunStatus.SUCCESS;
    }

    /**
     * Job 兼容状态投影（DEV-06A 更新）：
     * <ul>
     *   <li>QUEUED 投影为 Task 的 QUEUED（前端已有该状态样式）；</li>
     *   <li>CANCELLING 投影为 RUNNING（当前系统能识别的活动状态，前端无需改造即可显示"执行中"）；
     *       后续取消执行器阶段再评估是否正式引入独立 Job 状态；</li>
     *   <li>CANCELLED 原样投影（终态、非错误，不伪装成 SUCCESS，不置 Job.errorMessage）。</li>
     * </ul>
     */
    private String toJobCompatStatus(PipelineRunStatus status) {
        return switch (status) {
            case QUEUED -> PipelineTaskStatus.QUEUED.name();
            case CANCELLING -> PipelineTaskStatus.RUNNING.name();
            default -> status.name();
        };
    }

    /** 同步 Job 兼容状态投影 */
    private void syncJobCompatStatus(PipelineJob job, PipelineRunStatus status) {
        syncJobCompatStatus(job, status, null);
    }

    /**
     * 取消领域服务（DEV-06B.1）专用的投影入口：复用同一套
     * {@code toJobCompatStatus + latest-run guard + errorMessage 语义}，
     * 避免在取消服务里漂移复制。包级可见（同为 run 领域包内协作）。
     */
    void syncJobCompatStatusFromCancellation(PipelineJob job, PipelineRun sourceRun) {
        syncJobCompatStatus(job, sourceRun.getStatus(), sourceRun);
    }

    /** Caller holds the parent job lock; deletion must not leave a stale latest-run projection. */
    @Transactional
    public void refreshJobProjectionAfterHistoryDeletion(UUID jobId) {
        var job=jobRepository.findById(jobId).orElseThrow();
        var latest=runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId);
        if(latest.isPresent()) {
            job.setErrorMessage(latest.get().getErrorMessage());
            syncJobCompatStatus(job,latest.get().getStatus(),latest.get());
            jobRepository.save(job);
        } else {
            job.setStatus(PipelineTaskStatus.PENDING.name());
            job.setErrorMessage(null);
            jobRepository.save(job);
        }
    }

    /**
     * 同步 Job 兼容状态投影。
     * 只有当目标 Run 是该 Job 的最新 Run 时才覆盖投影，避免旧 Run 的滞后事件覆盖新状态。
     */
    private void syncJobCompatStatus(PipelineJob job, PipelineRunStatus status, PipelineRun sourceRun) {
        if (sourceRun != null) {
            Optional<PipelineRun> latest = runRepository.findFirstByJobIdOrderByCreatedAtDesc(job.getId());
            if (latest.isPresent() && !latest.get().getId().equals(sourceRun.getId())) {
                return; // 有更新的 Run 存在，不用旧 Run 状态覆盖投影
            }
        }
        String compat = toJobCompatStatus(status);
        if (!compat.equals(job.getStatus())) {
            String old = job.getStatus();
            job.setStatus(compat);
            job.setErrorMessage(status.isError() ? job.getErrorMessage() : null);
            jobRepository.save(job);
            log.info("[PipelineRunService] Job {} compat status: {} → {}", job.getId(), old, compat);
            for (var listener : eventListeners) {
                listener.onJobStatusChanged(job.getId(), compat);
            }
        }
    }

    /**
     * 兜底失败标记 — 仅凭 runId（不依赖 Job 加载成功），供执行器最外层异常边界使用。
     * 即使失败发生在加载 Job、解析图或创建 Task 之前，也不会留下 RUNNING Run。
     * <p>
     * ★ DEV-06C.1：CANCELLING / CANCELLED 绝不能被错误信息覆盖 —— 取消意图优先于
     * 普通失败聚合，两种状态一律早退（CANCELLED 已终态；CANCELLING 由统一取消收敛入口
     * {@code tryCompleteCancellation} 负责推进，普通失败路径不得插手）。
     * <p>
     * 锁与缓存契约（2026-11-06 返工，审查 P1/P2）：
     * <ol>
     *   <li>预读只取 jobId 标量，绝不水合 Run 实体 —— 否则实体进入一级缓存后，
     *       并发取消在"预读→拿锁"之间提交时，{@code lockById} 的 FOR UPDATE 仍返回
     *       缓存中的陈旧实体（真实 PG 双事务测试 MarkRunFailedConcurrencyIntegrationTest
     *       场景4 实证），会把 CANCELLING 误覆盖成 FAILED；</li>
     *   <li>统一锁序 Job → Run（与 cancel/tryComplete/terminate 完全一致）。
     *       旧实现先锁 Run 再更新 Job，与取消路径的 Job → Run 构成相反锁顺序，
     *       并发时被数据库死锁检测器中止（同测试场景2 实证）；</li>
     *   <li>拿锁后以 {@code findStatusById} 标量投影做权威状态决策：标量查询绕过
     *       一级缓存直读数据库当前行，即使外层调用事务曾预读同一 Run（污染上下文），
     *       取消/终态决定也不会被失败收口覆盖。</li>
     * </ol>
     * 孤儿收口：Run 判 FAILED 的同事务内，把同 Run 从未开始（PENDING/QUEUED）的任务
     * 收敛为 CANCELLED 并在 organizationOutcome 留结束事实 —— 异常边界只关 Run
     * 不关子任务是孤儿任务的产生边界，终态兄弟任务与其他 Run 不触碰。
     */
    @Transactional
    public void markRunFailed(UUID runId, String message) {
        // 1. 无锁标量预读 jobId（不缓存 Run 实体，DEV-06B.1A）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            log.error("[PipelineRunService] markRunFailed: run {} not found", runId);
            return;
        }
        // 2. 统一锁序 Job → Run：与取消/收敛/结束路径同一方向，杜绝相反锁顺序死锁
        runRepository.lockJobForUpdate(jobId).orElse(null);
        PipelineRun run = runRepository.lockById(runId).orElse(null);
        if (run == null || !jobId.equals(run.getJobId())) {
            log.info("[PipelineRunService] markRunFailed: run {} gone or job drifted, skip", runId);
            return;
        }
        // 3. 锁内标量权威状态决策（绕过一级缓存）：取消意图与任何终态优先，失败收口让位
        if (cancellationOrTerminalWins(runId, "markRunFailed")) {
            return;
        }
        run.setStatus(PipelineRunStatus.FAILED);
        // PLUGIN-03A.2 四：Run.errorMessage / statusMessage / Job 投影统一经诊断脱敏边界
        String safeMessage = SafeErrorSummaries.summarize(message);
        // errorMessage 列为 varchar(255)：超长安全摘要截断
        String shortMessage = safeMessage != null && safeMessage.length() > 255 ? safeMessage.substring(0, 255) : safeMessage;
        run.setErrorMessage(shortMessage);
        run.setStatusMessage(safeMessage);
        run.setFinishedAt(LocalDateTime.now());
        runRepository.save(run);
        convergeUnstartedAfterFailure(run, shortMessage);
        log.error("[PipelineRunService] Run {} marked FAILED (executor fallback): {}", runId, shortMessage);
        for (var listener : eventListeners) {
            listener.onRunStatusChanged(run.getId(), run.getJobId(), PipelineRunStatus.FAILED.name(), shortMessage);
        }
        // Job 行锁在本事务内持有，投影更新与取消路径互斥（不再出现 Run→Job 的反向加锁）
        jobRepository.findById(jobId).ifPresent(job -> {
            job.setStatus(PipelineTaskStatus.FAILED.name());
            job.setErrorMessage(shortMessage);
            jobRepository.save(job);
            for (var listener : eventListeners) {
                listener.onJobStatusChanged(job.getId(), PipelineTaskStatus.FAILED.name());
            }
        });
    }

    /**
     * 锁内权威状态判定 —— 调用方必须已按 Job → Run 顺序持有行锁。
     * 标量投影 {@code findStatusById} 不经过一级缓存，直读数据库当前行：
     * CANCELLING（取消进行中）或任何终态（含 CANCELLED）都意味着失败收口必须让位。
     *
     * @return true=取消/终态获胜，调用方静默早退；false=权威状态仍为活动态，可继续失败收口
     */
    private boolean cancellationOrTerminalWins(UUID runId, String source) {
        PipelineRunStatus authoritative = runRepository.findStatusById(runId).orElse(null);
        if (authoritative == null) {
            log.info("[PipelineRunService] {}: run {} vanished under lock, skip", source, runId);
            return true;
        }
        if (authoritative == PipelineRunStatus.CANCELLING || authoritative.isTerminal()) {
            log.info("[PipelineRunService] {}: authoritative status {} wins over failure closure, keep",
                    source, runId, authoritative);
            return true;
        }
        return false;
    }

    /**
     * 异常失败边界的孤儿收口：Run 已 FAILED 后，把同 Run 从未开始的 PENDING/QUEUED
     * 任务在同事务内置 CANCELLED。条件批量更新只命中未开始任务；RUNNING 任务受活动
     * 执行保护不在本收口范围（无强制中断机制），SUCCESS/WARN/FAILED/PENDING_ARBITRATION/
     * SKIPPED/CANCELLED 兄弟任务与其他 Run 一律不触碰。文件不会被重新处理，也不调用 AI。
     */
    private void convergeUnstartedAfterFailure(PipelineRun run, String failureMessage) {
        List<PipelineTask> unstarted = taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "QUEUED"));
        if (unstarted.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now();
        String reason = failureMessage == null || failureMessage.isBlank()
                ? PipelineRunCancellationService.DEFAULT_TERMINATE_REASON : failureMessage;
        for (PipelineTask task : unstarted) {
            var outcome = task.getOrganizationOutcome() == null
                    ? new LinkedHashMap<String, Object>()
                    : new LinkedHashMap<>(task.getOrganizationOutcome());
            // 只追加结束事实；filePath/inputContentHash/输入快照与既有回执原样保留。
            outcome.put("termination", Map.of(
                    "origin", PipelineRunCancellationService.ORIGIN_RUN_FAILURE,
                    "reason", reason,
                    "previousStatus", String.valueOf(task.getStatus()),
                    "terminatedAt", now.toString()));
            task.setOrganizationOutcome(outcome);
            taskRepository.save(task);
        }
        int hit = taskRepository.cancelUnstartedByRunId(run.getId(), now);
        for (PipelineTask task : unstarted) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        log.warn("[PipelineRunService] Run {} FAILED closure: {}/{} unstarted task(s) converged to CANCELLED",
                run.getId(), hit, unstarted.size());
    }

    /**
     * 派发层目标任务失败边界 —— 本次尝试针对的 Task 在自身生命周期 begin 之前即失败
     * （来源扫描缺失、恢复归属校验拒绝、独立操作 begin 拒绝等），由
     * {@code PipelineJobService} 的派发 catch 在重新抛出前调用。
     * <p>
     * 与 {@link #convergeUnstartedAfterFailure} 的语义分工：本方法处理"已尝试的目标
     * 自身失败" → FAILED + 安全原因；markRunFailed 的批量收口处理"从未到达的兄弟
     * 任务" → CANCELLED。文件不会被重新处理，也不调用 AI；filePath/inputContentHash/
     * 冻结输入与既有回执原样保留，只向 organizationOutcome 追加失败事实。
     * <p>
     * 锁与缓存契约（2026-11-06 返工，审查 P1/P2）：预读只取 jobId 标量、不水合实体，
     * 严格按 Job → Run → Task 统一锁序加锁（旧实现 Run → Task 缺 Job 锁，与取消路径
     * Job → Run 并存时存在相反锁顺序风险）；Run 状态以锁内标量投影为权威，
     * CANCELLING/CANCELLED/终态时取消/终态优先，静默让位（取消路径产出 CANCELLED
     * 而非 FAILED）；条件更新仅命中 PENDING/QUEUED，RUNNING 受活动执行保护、
     * 终态/已删除任务不触碰，重复调用幂等；任务不属于本 Run 时拒绝写入。
     */
    @Transactional
    public void failAttemptedTask(UUID runId, UUID taskId, String rawMessage) {
        if (taskId == null) return;
        // 1. 无锁标量预读 jobId（不水合 Run 实体，DEV-06B.1A）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            log.info("[PipelineRunService] failAttemptedTask: run {} gone, skip task {}", runId, taskId);
            return;
        }
        // 2. 统一锁序 Job → Run → Task
        runRepository.lockJobForUpdate(jobId).orElse(null);
        PipelineRun run = runRepository.lockById(runId).orElse(null);
        if (run == null || !jobId.equals(run.getJobId())) {
            log.info("[PipelineRunService] failAttemptedTask: run {} gone or job drifted, skip task {}", runId, taskId);
            return;
        }
        // 3. 锁内标量权威状态：取消/终态优先，失败标记让位
        if (cancellationOrTerminalWins(runId, "failAttemptedTask")) {
            return;
        }
        PipelineTask task = taskRepository.lockById(taskId).orElse(null);
        if (task == null || !runId.equals(task.getRunId())
                || !Set.of("PENDING", "QUEUED").contains(task.getStatus())) {
            log.info("[PipelineRunService] failAttemptedTask: task {} not an unstarted task of run {}, skip",
                    taskId, runId);
            return;
        }
        String safe = SafeErrorSummaries.summarize(rawMessage);
        String message = (safe == null || safe.isBlank()) ? "任务执行失败（未开始即退出）"
                : safe.substring(0, Math.min(255, safe.length()));
        LocalDateTime now = LocalDateTime.now();
        // 只追加失败事实；冻结输入快照与既有回执原样保留。
        var outcome = task.getOrganizationOutcome() == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<>(task.getOrganizationOutcome());
        outcome.put("executionFailure", Map.of(
                "origin", PipelineRunCancellationService.ORIGIN_PRE_BEGIN_FAILURE,
                "reason", message,
                "previousStatus", String.valueOf(task.getStatus()),
                "failedAt", now.toString()));
        task.setOrganizationOutcome(outcome);
        taskRepository.save(task);
        int hit = taskRepository.failUnstartedById(taskId, message, now);
        if (hit == 0) {
            log.info("[PipelineRunService] failAttemptedTask: task {} drifted from unstarted state, no transition", taskId);
            return;
        }
        log.warn("[PipelineRunService] Task {} marked FAILED before begin (run {}): {}", taskId, runId, message);
        for (var listener : eventListeners) {
            listener.onTaskStatusChanged(taskId, task.getJobId(), PipelineTaskStatus.FAILED.name(), message);
        }
    }

    /**
     * FIX-01 复核三轮：begin 之前失败、任务行尚未建立的文件失败收口——补建
     * FAILED 行，失败事实可查（修前派发侧 whenComplete 只在有行时记账，这类
     * 失败从批次结果里消失：Run 层面整体 FAILED，但没有任何一行指明哪个文件）。
     * <p>
     * 协议与 {@link #failAttemptedTask} 同构：无锁 jobId 标量预读、统一
     * Job → Run 锁序、取消/终态优先让位（取消路径产出 CANCELLED）；已有行
     * （begin 已建或并发补建）静默让位不重复记账——有行失败仍走
     * {@code failAttemptedTask}。文件不会被重新处理，行只承载失败事实：
     * filePath＋FAILED＋安全原因＋organizationOutcome.executionFailure。
     */
    @Transactional
    public void failUnstartedTask(UUID runId, String filePath, String rawMessage) {
        if (runId == null || filePath == null) return;
        // 1. 无锁标量预读 jobId（不水合 Run 实体，DEV-06B.1A）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            log.info("[PipelineRunService] failUnstartedTask: run {} gone, skip file {}", runId, filePath);
            return;
        }
        // 2. 统一锁序 Job → Run
        runRepository.lockJobForUpdate(jobId).orElse(null);
        PipelineRun run = runRepository.lockById(runId).orElse(null);
        if (run == null || !jobId.equals(run.getJobId())) {
            log.info("[PipelineRunService] failUnstartedTask: run {} gone or job drifted, skip file {}", runId, filePath);
            return;
        }
        // 3. 锁内标量权威状态：取消/终态优先，失败标记让位
        if (cancellationOrTerminalWins(runId, "failUnstartedTask")) {
            return;
        }
        // 4. 已有行（begin 已建或并发补建）不重复记账：有行失败走 failAttemptedTask。
        if (taskRepository.findByRunIdAndFilePath(runId, filePath).isPresent()) {
            log.info("[PipelineRunService] failUnstartedTask: run {} already has row for {}, skip",
                    runId, filePath);
            return;
        }
        String safe = SafeErrorSummaries.summarize(rawMessage);
        String message = (safe == null || safe.isBlank()) ? "任务执行失败（未开始即退出）"
                : safe.substring(0, Math.min(255, safe.length()));
        LocalDateTime now = LocalDateTime.now();
        PipelineTask task = PipelineTask.builder()
                .runId(runId).jobId(jobId).filePath(filePath).build();
        var outcome = new LinkedHashMap<String, Object>();
        outcome.put("executionFailure", Map.of(
                "origin", PipelineRunCancellationService.ORIGIN_PRE_BEGIN_FAILURE,
                "reason", message,
                "previousStatus", "UNSTARTED",
                "failedAt", now.toString()));
        task.setOrganizationOutcome(outcome);
        task.setStatus("FAILED");
        task.setErrorMessage(message);
        taskRepository.saveAndFlush(task);
        log.warn("[PipelineRunService] File {} failed before begin, row created FAILED (run {}): {}",
                filePath, runId, message);
        for (var listener : eventListeners) {
            listener.onTaskStatusChanged(task.getId(), jobId, PipelineTaskStatus.FAILED.name(), message);
        }
    }

    /**
     * 原子激活 Run（continue/retry 语义）— Job 行锁串行化 + 清空过时终态字段。
     * <p>
     * 与新建 Run 使用同一并发保护（lockJobForUpdate + 活跃检查），
     * continue/retry 不会与 scheduler/manual start 并行处理同一个 Job。
     * 只允许恢复非活跃 Run（QUEUED/RUNNING 视为冲突）。
     */
    @Transactional
    public PipelineRun activateRun(UUID jobId, UUID runId) {
        return pluginRuntime.submission(()->activateRunWithPlugins(jobId,runId));
    }
    private PipelineRun activateRunWithPlugins(UUID jobId, UUID runId) {
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Job not found: " + jobId));
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new IllegalArgumentException("Run " + runId + " does not belong to job " + jobId);
        }
        if(run.getBookPlan()==null&&run.getBookOperation()==null&&run.getLibraryScanRequestSnapshot()==null)
            throw new IllegalStateException("旧节点编排已退役，此记录仅供查看；请重新发起整理");
        if (run.getExecutionOwner() != null) {
            throw new ActiveRunExistsException("本次运行仍在收尾，请稍后再试");
        }
        if (PipelineRunStatus.isActive(run.getStatus().name())) {
            throw new ActiveRunExistsException("Run " + runId + " 已在排队/执行/取消中，不能重复继续");
        }
        // ★ DEV-06A.1：CANCELLED 是用户明确的取消决定，不作为可恢复状态。
        //   拒绝必须发生在任何副作用（Task 复位、attemptNo 分配、Run 字段清空）之前；
        //   CANCELLING 已被上面的 isActive 活跃冲突覆盖。
        if (!run.getStatus().isRecoverable()) {
            throw new IllegalStateException("Run " + runId + " 已取消（CANCELLED），不能继续/重试");
        }
        // 允许恢复的状态：FAILED / PENDING_ARBITRATION / SKIPPED / SUCCESS
        run.setStatus(PipelineRunStatus.RUNNING);
        run.setFinishedAt(null);
        run.setErrorMessage(null);
        run.setStatusMessage(null);
        runRepository.save(run);
        log.info("[PipelineRunService] Run {} re-activated (continue/retry), {} task(s) belong to it",
                runId, taskRepository.countByRunId(runId));
        return run;
    }

    /** 节点级重试已退役；只允许固定流程的整文件重处理。 */
    @Transactional
    public PipelineRun activateRunForNodeRetry(UUID taskId,String fromNodeId) {
        throw new IllegalStateException("节点重试已退役，请通过固定流程重新处理");
    }
    @Transactional
    public PipelineRun activateRunForResume(UUID taskId, java.util.function.Consumer<PipelineTask> taskStatePreparer) {
        // 锁序是 Job → Run → Task。定位只用标量投影：findById 会把 Task 水合进本事务
        // 一级缓存，之后 lockById 即使取得行锁也可能返回缓存里的旧实体，锁内凭据校验
        // 就会读到已被并发事务消费/替换的旧候选（2026-11-16 复核 P2）。Task 必须在
        // 锁内首次水合。
        PipelineTaskRepository.RunJobLocator taskRef = taskRepository.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        if (taskRef.getJobId() == null) {
            throw new IllegalArgumentException("Task " + taskId + " 没有 Job 归属（LEGACY 数据），无法 resume");
        }
        runRepository.lockJobForUpdate(taskRef.getJobId())
                .orElseThrow(() -> new IllegalArgumentException("Job not found: " + taskRef.getJobId()));
        if (taskRef.getRunId() == null) {
            throw new IllegalStateException("Task " + taskId + " 没有 Run 归属（LEGACY 数据），无法 resume");
        }
        PipelineRun run = runRepository.lockById(taskRef.getRunId())
                .orElseThrow(() -> new IllegalArgumentException("Run not found: " + taskRef.getRunId()));
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        return activateLockedForResume(run, task, taskStatePreparer);
    }

    /**
     * 唯一恢复状态转换实现。调用方必须已经按 Job → Run → Task 持有悲观锁；
     * AssetDecisionService 用此入口让 Decision 锁严格位于 Task 之后，避免重新进入
     * 锁序不同的内部状态机。
     */
    public PipelineRun activateLockedForResume(PipelineRun run, PipelineTask task,
                                               java.util.function.Consumer<PipelineTask> taskStatePreparer) {
        return pluginRuntime.submission(()->activateLockedWithPlugins(run,task,taskStatePreparer));
    }
    private PipelineRun activateLockedWithPlugins(PipelineRun run,PipelineTask task,
                                               java.util.function.Consumer<PipelineTask> taskStatePreparer) {
        if(run.getBookPlan()==null&&run.getBookOperation()==null&&run.getLibraryScanRequestSnapshot()==null)
            throw new IllegalStateException("旧处理记录不能继续执行，请重新整理源文件");
        if (run.getExecutionOwner() != null) {
            throw new ActiveRunExistsException("本次运行仍在收尾，请稍后再试");
        }
        if (!run.getJobId().equals(task.getJobId())) {
            throw new IllegalStateException("Run " + run.getId() + " does not belong to job " + task.getJobId());
        }
        // ★ DEV-06A.1：CANCELLED Run 的 resume 在所有副作用（Task 预处理、
        //   attemptNo 分配、Run 激活）之前拒绝；CANCELLING 由下面的活跃检查处理。
        if (run.getStatus() == PipelineRunStatus.CANCELLED) {
            throw new IllegalStateException("Run " + run.getId() + " 已取消（CANCELLED），不能 resume");
        }
        // 同一 Job 不得有其他活跃 Run（本 Run 已终态，其余活跃视为冲突；CANCELLING 属于活跃态）
        if (runRepository.existsByJobIdAndStatusIn(task.getJobId(), PipelineRunStatus.activeStatusNames())) {
            throw new ActiveRunExistsException("Job 已有活跃 Run，resume 必须等待其结束");
        }
        // Task 当前必须为 PENDING_ARBITRATION（或持 FAILED_RETRY 排队凭据的 FAILED 任务）
        boolean queuedFailedRetry = PipelineTaskStatus.FAILED.name().equals(task.getStatus())
                && com.unifiedmedia.cms.service.ResumeCredential.holds(task);
        if (!PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus()) && !queuedFailedRetry) {
            throw new IllegalStateException("Task is not in PENDING_ARBITRATION state: " + task.getStatus());
        }
        if (taskStatePreparer != null) taskStatePreparer.accept(task);

        // ★ DEV-05.1：taskAttemptNo 分配持久化在激活事务内（Job→Task 锁序已就位，
        //   REQUIRED 传播加入本事务），resume worker 只读取持久化值，不再事务外分配
        taskRepository.save(task);

        // 激活：清空过时终态字段
        run.setStatus(PipelineRunStatus.RUNNING);
        run.setFinishedAt(null);
        run.setErrorMessage(null);
        run.setStatusMessage(null);
        runRepository.save(run);
        log.info("[PipelineRunService] Run {} re-activated for arbitration resume (task {})", run.getId(), task.getId());
        return run;
    }

    /**
     * 异步派发失败时把 Task 标为 FAILED（DEV-03.3）。
     * retry/resume 的 Run 已由 {@link #markRunFailed} 终结，这里补齐 Task 自身，
     * 不留下 PENDING/RUNNING 的孤儿 Task。Task 已不存在（被并发删除）时静默跳过。
     */
    @Transactional
    public void failDispatchedTask(UUID taskId, String dispatchKind, String message) {
        if (taskId == null) return;
        taskRepository.findById(taskId).ifPresent(t -> {
            var outcome=t.getOrganizationOutcome()==null?new java.util.LinkedHashMap<String,Object>():new java.util.LinkedHashMap<>(t.getOrganizationOutcome());
            outcome.put("status","FAILED");outcome.put("dispatchFailed",true);t.setOrganizationOutcome(outcome);
            if (t.getStatus() != null && t.getStatus().equals(PipelineTaskStatus.FAILED.name())) return;
            // PLUGIN-03A.2 四：persistable/broadcastable 统一脱敏边界
            String safeMessage = SafeErrorSummaries.summarize(message);
            t.setStatus(PipelineTaskStatus.FAILED.name());
            t.setErrorMessage(safeMessage != null && safeMessage.length() > 255 ? safeMessage.substring(0, 255) : safeMessage);
            taskRepository.save(t);
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(t.getId(), t.getJobId(), PipelineTaskStatus.FAILED.name(), t.getErrorMessage());
            }
        });
    }

    /** Task 是否真实存在（派发失败处理时避免为已删除的 Task 落状态） */
    public boolean taskExists(UUID taskId) {
        return taskId != null && taskRepository.existsById(taskId);
    }

    // ==================== 查询 ====================

    public Map<String, Object> getRunsPaged(UUID jobId, int page, int size) {
        jobRepository.findById(jobId).orElseThrow(() -> new IllegalArgumentException("Job not found: " + jobId));
        int safePage = Math.max(page, 1);
        Page<PipelineRun> result = runRepository.findByJobIdOrderByCreatedAtDesc(
                jobId, PageRequest.of(safePage - 1, Math.max(size, 1), Sort.by(Sort.Direction.DESC, "createdAt")));
        List<RunSummaryDTO> items = result.getContent().stream()
                .map(r -> RunSummaryDTO.from(r, taskRepository.countByRunId(r.getId()),displayStatus(r)))
                .toList();
        return Map.of("items", items, "total", result.getTotalElements(), "page", safePage, "size", size);
    }

    public RunDetailDTO getRun(UUID runId) {
        PipelineRun run = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run not found: " + runId));
        // 对外只返回脱敏的用户配置副本，不读取退役图或暴露固定流程的私有执行计划。
        Map<String, Object> sanitizedJobConfigs = sensitiveSanitizer.sanitize(run.getJobConfigsSnapshot());
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        taskRepository.countStatusesByRunId(runId).forEach(row -> counts.put(row.getStatus(), row.getAmount()));
        return RunDetailDTO.from(run, counts.values().stream().mapToLong(Long::longValue).sum(),
                sanitizedJobConfigs, counts,displayStatus(run));
    }
    private String displayStatus(PipelineRun run){
        return run.getStatus()==PipelineRunStatus.WARN&&taskRepository.countOutstandingWarnings(run.getId())==0?"SUCCESS":run.getStatus()==null?null:run.getStatus().name();
    }

    /** 校验 Run 存在且属于指定 Job，否则 404 语义（IllegalArgumentException → Controller 转 404） */
    public PipelineRun getRunForJob(UUID jobId, UUID runId) {
        PipelineRun run = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new IllegalArgumentException("Run " + runId + " does not belong to job " + jobId);
        }
        return run;
    }

    public Optional<PipelineRun> getLatestRun(UUID jobId) {
        return runRepository.findFirstByJobIdOrderByCreatedAtDesc(jobId);
    }

    public boolean hasActiveRun(UUID jobId) {
        return runRepository.existsByJobIdAndStatusIn(jobId, PipelineRunStatus.activeStatusNames());
    }

    // ==================== 工具 ====================

    /**
     * JSON 快照深拷贝 — 必须创建独立副本，不能与 PipelineJob 的可变 Map 共享引用
     * （否则 Job 修改会污染 Run 快照，违反不可变语义）。
     */
    public static Map<String, Object> deepCopy(Map<String, Object> source) {
        if (source == null) return null;
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : source.entrySet()) {
            copy.put(e.getKey(), deepCopyValue(e.getValue()));
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Object deepCopyValue(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> c = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                c.put(String.valueOf(e.getKey()), deepCopyValue(e.getValue()));
            }
            return c;
        }
        if (v instanceof List<?> l) {
            List<Object> c = new java.util.ArrayList<>();
            for (Object o : l) c.add(deepCopyValue(o));
            return c;
        }
        return v; // String/Number/Boolean 等不可变值直接引用
    }

    /** 已有活跃 Run 时抛出（Controller 转 409） */
    public static class ActiveRunExistsException extends RuntimeException {
        public ActiveRunExistsException(String message) { super(message); }
    }
}
