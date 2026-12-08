package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.engine.NodeAttemptEventMapper;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.PipelineAssetDecisionRepository;
import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 取消领域服务（DEV-06B.1）— 域入口 {@link #cancel(UUID, String)}。
 * <p>
 * 职责边界：
 * <ul>
 *   <li>QUEUED Run → 同步取消：Run、未启动 Task（PENDING/QUEUED）、
 *       未完成 NodeAttempt（PENDING/RUNNING）在同事务内进入 CANCELLED；</li>
 *   <li>RUNNING Run → 进入 CANCELLING：不触碰任何 Task/Attempt ——
 *       RUNNING 的外部调用（HTTP/LLM/存储）不会立即停止，
 *       真正的执行中断由取消执行器（DEV-06C）在安全检查点完成；</li>
 *   <li>CANCELLING / CANCELLED → 幂等成功（返回当前状态，不重复发事件、不改首取消时间）；</li>
 *   <li>SUCCESS / FAILED / SKIPPED / PENDING_ARBITRATION → 抛出领域异常拒绝（无副作用）。</li>
 * </ul>
 * <p>
 * 事件契约（DEV-06B.2）：QUEUED 同步取消按
 * {@code Attempt finished(CANCELLED) → Task statusChanged(CANCELLED) → Run statusChanged(CANCELLED)
 * → Job 投影事件}顺序发布；只为条件更新真实命中的行发布；
 * RUNNING → CANCELLING 只发 Run 事件；幂等重复取消不发任何事件。
 * <p>
 * 锁顺序（DEV-05.1 统一契约）：Job → Run → Task → Attempt。
 * 本服务单事务内依次 {@code lockJobForUpdate} → {@code lockById(runId)}；
 * 预读只取 jobId 标量、不缓存 Run 实体，状态修改一律基于 {@code lockById}
 * 返回的锁定行实体 —— 不依赖持久化上下文中可能陈旧的实体（DEV-06B.1A）。
 * <p>
 * 取消 HTTP 接口已由 DEV-06B.2 完成（{@code POST /runs/{runId}/cancel}）。
 * 取消检查器（{@link PipelineCancellationGuard}）与执行收敛入口
 * {@link #tryCompleteCancellation(UUID)} 由 DEV-06C.1 提供：
 * RUNNING Run 先进入 CANCELLING，执行器在文件调度边界协作退出后，
 * 由收敛入口在"无活动 Task/Attempt"时把 Run 推进为 CANCELLED。
 * 单文件 / 节点边界检查点由 DEV-06C.2 完成（{@link #cancelCurrentExecution(UUID, UUID, Integer)}）：
 * 当前 Task 与当前轮次活动 Attempt 在安全检查点幂等收敛为 CANCELLED。
 * <p>
 * ⚠️ 本阶段不做：RUNNING Task/Attempt 的强制取消（无 Thread.interrupt / 强杀，
 * 外部调用自然结束后在边界收敛）、HTTP/LLM/存储强制打断（属于 DEV-06C.3）。
 * <p>
 * 启动恢复（DEV-06D.1）：{@link #recoverCancellationAfterRestart(UUID)} 提供
 * 重启后的取消状态恢复入口 —— CANCELLING Run 收敛为 CANCELLED（含全部活动子项）、
 * 已 CANCELLED Run 的残留活动子项幂等清理；由 PipelineStartupRecovery 按 Run 委托调用。
 */
@Slf4j
@Service
public class PipelineRunCancellationService {

    private final PipelineRunRepository runRepository;
    private final PipelineJobRepository jobRepository;
    private final PipelineTaskRepository taskRepository;
    private final PipelineTaskNodeLogRepository nodeLogRepository;
    private final PipelineAssetDecisionRepository decisionRepository;
    private final PipelineRunService runService;
    private final List<com.unifiedmedia.cms.pipeline.spi.PipelineEventListener> eventListeners;
    /** 三队列调度器（可选依赖）：取消时按组移除尚未开工的排队件。 */
    private final org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.pipeline.schedule.WorkScheduler> schedulerProvider;

    private static final String DEFAULT_REASON = "用户请求取消";

    @org.springframework.beans.factory.annotation.Autowired
    public PipelineRunCancellationService(PipelineRunRepository runRepository,
                                          PipelineJobRepository jobRepository,
                                          PipelineTaskRepository taskRepository,
                                          PipelineTaskNodeLogRepository nodeLogRepository,
                                          PipelineAssetDecisionRepository decisionRepository,
                                          PipelineRunService runService,
                                          List<com.unifiedmedia.cms.pipeline.spi.PipelineEventListener> eventListeners,
                                          org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.pipeline.schedule.WorkScheduler> schedulerProvider) {
        this.runRepository = runRepository;
        this.jobRepository = jobRepository;
        this.taskRepository = taskRepository;
        this.nodeLogRepository = nodeLogRepository;
        this.decisionRepository = decisionRepository;
        this.runService = runService;
        this.eventListeners = eventListeners;
        this.schedulerProvider = schedulerProvider;
    }

    /** Source-compatible constructor for unit tests that do not exercise asset arbitration. */
    public PipelineRunCancellationService(PipelineRunRepository runRepository,
                                          PipelineJobRepository jobRepository,
                                          PipelineTaskRepository taskRepository,
                                          PipelineTaskNodeLogRepository nodeLogRepository,
                                          PipelineRunService runService,
                                          List<com.unifiedmedia.cms.pipeline.spi.PipelineEventListener> eventListeners) {
        this(runRepository, jobRepository, taskRepository, nodeLogRepository, null, runService, eventListeners, null);
    }

    /**
     * 取消 Run — 领域入口。
     * <p>
     * 返回的 {@link CancellationResult#transitioned()} 标识本次调用是否真实发生
     * 状态转换（QUEUED→CANCELLED / RUNNING→CANCELLING）；幂等重复取消返回
     * transitioned=false 的当前状态快照，不重复发布事件。
     *
     * @throws RunNotFoundException        Run 不存在（→ 404 语义，DEV-06B.2 映射）
     * @throws RunCancellationRejectedException Run 已终态且非取消（→ 409 语义，DEV-06B.2 映射）
     */
    @Transactional
    public CancellationResult cancel(UUID runId, String reason) {
        // 1. 无锁预读：仅取 jobId 标量定位 Job（拿锁前不修改任何状态，不缓存 Run 实体）
        UUID jobId = runRepository.findJobIdById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));

        // 2. 锁顺序 Job → Run（与 createRun/activateRun/retry/resume 的 Job 行锁一致；
        //    Run 行锁串行化"取消"与执行权领取 claimForExecution）
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new RunNotFoundException("Job not found: " + jobId));
        // ★ DEV-06B.1A：lockById 直接返回锁定行的权威实体（数据库行水合）。
        // 若此处用 findById 重读，持久化上下文会返回预读缓存的旧实体 ——
        // 在"预读与拿锁之间 worker 领取事务提交 QUEUED→RUNNING"时，
        // 取消会把 RUNNING 误覆盖回 CANCELLED（并发测试场景4实证）。
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new RunNotFoundException("Run " + runId + " does not belong to job " + jobId);
        }

        return switch (run.getStatus()) {
            case QUEUED -> cancelQueuedRun(run, reason);
            case RUNNING -> enterCancelling(run, reason);
            // PLUGIN-01C.2 六：PENDING_ARBITRATION Run 可取消（resolve/cancel 竞态
            // 由本行锁串行化 —— cancel 先获锁则 resolve 看到 CANCELLING → 409 不派发；
            // resolve 先获锁则取消由 DEV-06 检查点在恢复 worker 内收敛）。
            // 仲裁挂起 Run 无活跃 worker，直接进入 CANCELLING 并把待裁决 Task 收敛为 CANCELLED。
            case PENDING_ARBITRATION -> cancelArbitratingRun(run, reason);
            case CANCELLING, CANCELLED -> idempotentAck(run);
            case SUCCESS, WARN, FAILED, SKIPPED ->
                    throw new RunCancellationRejectedException(
                            "Run " + runId + " 已结束（" + run.getStatus() + "），不能取消");
        };
    }

    /**
     * 无运行中 worker 的仲裁挂起可在本事务同步收敛：Job → Run → Task → Decision，
     * PENDING_ARBITRATION 直接到 CANCELLED，绝不遗留永远无人处理的 CANCELLING。
     */
    private CancellationResult cancelArbitratingRun(PipelineRun run, String reason) {
        LocalDateTime now = LocalDateTime.now();
        String effectiveReason = (reason == null || reason.isBlank()) ? DEFAULT_REASON : reason.trim();
        // 既然调用方已持有 Job→Run 锁，再锁本 Run 全部 Task，最后锁 Decision。
        List<PipelineTask> tasks = taskRepository.lockByRunIdOrderById(run.getId());
        boolean hasRunning = tasks.stream().anyMatch(t -> "RUNNING".equals(t.getStatus()));
        if (hasRunning || nodeLogRepository.existsByRunIdAndStatus(run.getId(), "RUNNING")) {
            // 罕见恢复竞态：有真实 worker 时沿用协作取消路径。
            return enterCancelling(run, reason);
        }
        List<PipelineAssetDecision> pending = decisionRepository == null ? List.of()
                : decisionRepository.lockPendingByRunIdOrderById(run.getId());
        for (PipelineAssetDecision decision : pending) {
            decision.setStatus(PipelineAssetDecision.DecisionStatus.CANCELLED);
            decision.setResolutionType(PipelineAssetDecision.ResolutionType.CANCEL);
            decision.setResolvedAt(now);
        }
        if (decisionRepository != null) decisionRepository.saveAll(pending);

        run.setStatus(PipelineRunStatus.CANCELLED);
        if (run.getCancelRequestedAt() == null) {
            run.setCancelRequestedAt(now);
        }
        run.setStatusMessage(effectiveReason);
        run.setFinishedAt(now);
        runRepository.save(run);

        // 待裁决 Task 收敛为 CANCELLED（取消不是错误，不写 errorMessage）
        int taskCount = taskRepository.cancelPendingArbitrationByRunId(run.getId(), now);
        // 同 Run 内从未开始的兄弟任务（串行流程中尚未轮到的文件）一并收敛，
        // 否则 Run CANCELLED 后会残留永久 PENDING 孤儿（与 cancelQueuedRun 同源规则）。
        List<PipelineTask> unstartedBefore = taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "QUEUED"));
        taskCount += taskRepository.cancelUnstartedByRunId(run.getId(), now);
        for (PipelineTask task : tasks) {
            if ("PENDING_ARBITRATION".equals(task.getStatus())) {
                for (var listener : eventListeners) {
                    listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
                }
            }
        }
        for (PipelineTask task : unstartedBefore) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        publishRunStatusChanged(run, PipelineRunStatus.CANCELLED, null);
        jobRepository.findById(run.getJobId()).ifPresent(job ->
                runService.syncJobCompatStatusFromCancellation(job, run));

        log.info("[RunCancellation] Run {} (job {}) PENDING_ARBITRATION → CANCELLED "
                + "(arbitration cancel, tasks={}, decisions={}): reason={}",
                run.getId(), run.getJobId(), taskCount, pending.size(), effectiveReason);
        return CancellationResult.of(run, true, taskCount, 0, effectiveReason);
    }

    // ==================== QUEUED → CANCELLED（同步取消） ====================

    private CancellationResult cancelQueuedRun(PipelineRun run, String reason) {
        LocalDateTime now = LocalDateTime.now();
        String effectiveReason = (reason == null || reason.isBlank()) ? DEFAULT_REASON : reason.trim();

        // ── Task：批量条件更新 PENDING/QUEUED → CANCELLED。
        // 批量 UPDATE 只返回命中行数、不返回命中行 —— 更新【前】先查一次未启动
        // Task 快照作为事件集合依据：条件更新与快照查询同在 Run 行锁之后、
        // 同事务内，PENDING/QUEUED 集合不会在两者之间变化（Task 只会因本事务
        // 的批量更新离开该集合），快照即"本次真实命中的 Task 集合"。
        // 已终态 Task 不在快照中 → 不发布事件。
        List<PipelineTask> unstartedBefore = taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "QUEUED"));
        int taskCount = taskRepository.cancelUnstartedByRunId(run.getId(), now);

        // 未完成（PENDING/RUNNING）Attempt → CANCELLED（endTime=now、durationMs 补齐；
        // 终态 Attempt 不动、历史字段不清、attemptNo 不变）。
        // 每条 Attempt 单独条件更新 —— 返回 1 才发布事件（0 = 已被并发终结，幂等跳过）。
        List<PipelineTaskNodeLog> unfinished = nodeLogRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "RUNNING"));
        List<com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent> attemptEvents = new ArrayList<>();
        int attemptCount = 0;
        for (PipelineTaskNodeLog attempt : unfinished) {
            Long duration = attempt.getStartTime() != null
                    ? Duration.between(attempt.getStartTime(), now).toMillis() : null;
            int updated = nodeLogRepository.cancelUnfinishedById(
                    attempt.getId(), now, duration, now);
            if (updated > 0) {
                attemptCount++;
                // ★ 事件以"已知条件更新结果"构造（status=CANCELLED / endTime=now /
                //   durationMs=计算值），不信任持久化上下文中更新前的实体快照；
                //   startTime/errorMessage/logOutput/scrapeStatus 与数据库 COALESCE 语义一致保留
                attemptEvents.add(NodeAttemptEventMapper.toEvent(
                        attempt, run.getJobId(), "CANCELLED", now, duration));
            }
        }

        run.setStatus(PipelineRunStatus.CANCELLED);
        if (run.getCancelRequestedAt() == null) {
            run.setCancelRequestedAt(now); // 首次取消才填写
        }
        run.setFinishedAt(now);
        run.setStatusMessage(effectiveReason);
        // errorMessage 保持为空 —— 用户取消不是错误（isError=false）
        runRepository.save(run);

        // ── 事件顺序（DEV-06B.2）：Attempt finished → Task statusChanged → Run → Job。
        // Run 进入终态前，前端刷新子列表已能读到一致的子状态；
        // 只为条件更新真实命中的行发布（errorMessage 恒为 null —— 取消不是失败）。
        for (var attemptEvent : attemptEvents) {
            for (var listener : eventListeners) {
                listener.onNodeAttemptFinished(attemptEvent);
            }
        }
        for (PipelineTask task : unstartedBefore) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        publishRunStatusChanged(run, PipelineRunStatus.CANCELLED, null);
        // Job 兼容投影：仅当目标 Run 是 Job 最新 Run 时覆盖（CANCELLED 非错误 → 清 Job.errorMessage）
        jobRepository.findById(run.getJobId()).ifPresent(job ->
                runService.syncJobCompatStatusFromCancellation(job, run));

        log.info("[RunCancellation] Run {} (job {}) QUEUED → CANCELLED: tasks={}, attempts={}, reason={}",
                run.getId(), run.getJobId(), taskCount, attemptCount, effectiveReason);
        return CancellationResult.of(run, true, taskCount, attemptCount, effectiveReason);
    }

    // ==================== RUNNING → CANCELLING ====================

    private CancellationResult enterCancelling(PipelineRun run, String reason) {
        LocalDateTime now = LocalDateTime.now();
        String effectiveReason = (reason == null || reason.isBlank()) ? DEFAULT_REASON : reason.trim();

        run.setStatus(PipelineRunStatus.CANCELLING);
        if (run.getCancelRequestedAt() == null) {
            run.setCancelRequestedAt(now); // 首次取消才填写
        }
        run.setStatusMessage(effectiveReason);
        // finishedAt 保持为空（尚未结束）；不触碰 Task/Attempt（DEV-06C 检查点负责）
        runRepository.save(run);
        // FIX-01 复核二轮：按组移除尚未开工的排队件——远端写额度被其他批次占用时，
        // 本 Run 的排队件不必等额度放行即可收口（future 以排队取消异常完成，
        // 业务链把已领取任务收敛为 CANCELLED 并释放执行权）。调度器取消是
        // 非事务副作用：挪到取消事务提交后执行——事务回滚（如取消入口后置
        // 环节抛错）时原本有效的工作不再被误杀。
        abortQueuedWorksAfterCommit(run.getId());

        publishRunStatusChanged(run, PipelineRunStatus.CANCELLING, null);
        // Job 兼容投影：CANCELLING 投影为 RUNNING（前端无需改造），仅最新 Run 覆盖
        jobRepository.findById(run.getJobId()).ifPresent(job ->
                runService.syncJobCompatStatusFromCancellation(job, run));

        log.info("[RunCancellation] Run {} (job {}) RUNNING → CANCELLING (等待执行器在安全检查点结束): reason={}",
                run.getId(), run.getJobId(), effectiveReason);
        return CancellationResult.of(run, true, 0, 0, effectiveReason);
    }

    /** 按组取消排队件；无调度器（单测旧构造）时跳过。 */
    private void abortQueuedWorks(UUID runId) {
        if (schedulerProvider == null) return;
        var scheduler = schedulerProvider.getIfAvailable();
        if (scheduler == null) return;
        try {
            int aborted = scheduler.cancelPending(runId);
            if (aborted > 0) {
                log.info("[RunCancellation] Run {} aborted {} queued work item(s) at cancel", runId, aborted);
            }
        } catch (RuntimeException failure) {
            log.warn("[RunCancellation] Run {} queued-work abort failed: {}", runId, failure.getMessage());
        }
    }

    /** 排队件取消的事务一致性（FIX-01 复核二轮）：调度器 cancelPending 是进程内
     *  副作用、无法随数据库回滚——只在取消事务真正提交后执行；取消事务回滚时
     *  原本有效的工作保持排队／在飞，照常执行。无活动事务（防御路径）就地执行。 */
    private void abortQueuedWorksAfterCommit(UUID runId) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() {
                            // 提交回调跑在原事务线程上：此刻事务已提交而资源绑定尚未解绑
                            // （清理在其后才发生）——收敛里的悲观锁收口查询在该线程会以
                            // 「无事务进行中」失败并被链回调静默吞掉（TwoRunCancel 回归红）。
                            // 挪到独立线程执行：仓储各自开新事务，与业务池线程上的常规
                            // 收口语义一致。
                            ABORT_WORKS.execute(() -> abortQueuedWorks(runId));
                        }
                    });
            return;
        }
        abortQueuedWorks(runId);
    }

    /** 提交后排队件扫除线程：单线程足够（扫除是快速进程内操作），守护不阻停机。 */
    private static final java.util.concurrent.ExecutorService ABORT_WORKS =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "run-cancel-abort-works");
                thread.setDaemon(true);
                return thread;
            });

    // ==================== 幂等（CANCELLING / CANCELLED） ====================

    private CancellationResult idempotentAck(PipelineRun run) {
        log.info("[RunCancellation] Run {} already {} — idempotent ack (no state/event change)",
                run.getId(), run.getStatus());
        return CancellationResult.of(run, false, 0, 0,
                run.getStatusMessage() != null ? run.getStatusMessage() : DEFAULT_REASON);
    }

    /** 仅在真实转换时发布一次 runStatusChanged（幂等重复取消不发布） */
    private void publishRunStatusChanged(PipelineRun run, PipelineRunStatus status, String errorMessage) {
        for (var listener : eventListeners) {
            listener.onRunStatusChanged(run.getId(), run.getJobId(), status.name(), errorMessage);
        }
    }

    // ==================== 取消收敛（DEV-06C.1） ====================

    /**
     * 统一取消收敛入口（DEV-06C.1）— 执行器检查点退出后调用，把
     * {@code CANCELLING} Run 推进为 {@code CANCELLED}（或确认已收敛）。
     * <p>
     * 收敛规则：
     * <ul>
     *   <li>Run 不是 CANCELLING/CANCELLED（RUNNING/QUEUED/终态）→ 不修改，
     *       返回 {@code completed=false, touched=false}（"无需收敛"）；</li>
     *   <li>已 CANCELLED → 幂等返回，不改时间/原因、不重复发事件；</li>
     *   <li>CANCELLING →
     *       ① 仍为 PENDING/QUEUED 的 Task 置 CANCELLED；
     *       ② 仍为 PENDING（未真正开始）的 Attempt 置 CANCELLED；
     *       本阶段不强行覆盖 RUNNING Task/Attempt（C.2 在安全检查点处理）；
     *       ③ 仍存在 RUNNING Task 或 RUNNING Attempt → Run 保持 CANCELLING、
     *       finishedAt 保持 null、completed=false；
     *       ④ 无活动子项 → Run=CANCELLED、finishedAt=now、保留首次
     *       cancelRequestedAt/statusMessage、errorMessage 为空、
     *       Job 最新投影 → CANCELLED、发布 Run + 子状态事件。</li>
     * </ul>
     * <p>
     * ★ 取消意图优先于普通聚合：取消请求后自然结束的 Task（SUCCESS/FAILED）
     * 不影响 Run 最终收敛为 CANCELLED。
     */
    @Transactional
    public CancellationCompletion tryCompleteCancellation(UUID runId) {
        // 1. 无锁标量预读 jobId（与 cancel 同一锁序：Job → Run → Task/Attempt）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            return CancellationCompletion.notCancellable(runId);
        }
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new RunNotFoundException("Job not found: " + jobId));
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new RunNotFoundException("Run " + runId + " does not belong to job " + jobId);
        }

        // 2. 非 CANCELLING/CANCELLED → 不修改（无需收敛）
        if (run.getStatus() != PipelineRunStatus.CANCELLING
                && run.getStatus() != PipelineRunStatus.CANCELLED) {
            return CancellationCompletion.notCancellable(runId);
        }

        // 3. 已 CANCELLED → 幂等返回（不发事件、不改字段）
        if (run.getStatus() == PipelineRunStatus.CANCELLED) {
            log.info("[RunCancellation] Run {} already CANCELLED — completion idempotent ack", runId);
            return CancellationCompletion.completed(runId, run.getStatus(), 0, 0, true);
        }

        // 4. CANCELLING → 取消未开始的 Task / 未真正开始的 Attempt
        //    （PLUGIN-01C.2：PENDING_ARBITRATION Task 也在取消范围 —— 仲裁取消路径）
        LocalDateTime now = LocalDateTime.now();
        List<PipelineTask> unstartedBefore = taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "QUEUED"));
        int taskCount = taskRepository.cancelUnstartedByRunId(run.getId(), now);
        int arbTaskCount = taskRepository.cancelPendingArbitrationByRunId(run.getId(), now);
        taskCount += arbTaskCount;

        List<com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent> attemptEvents = new ArrayList<>();
        int attemptCount = 0;
        for (PipelineTaskNodeLog attempt : nodeLogRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING"))) {
            int updated = nodeLogRepository.cancelUnfinishedById(
                    attempt.getId(), now, null, now);
            if (updated > 0) {
                attemptCount++;
                attemptEvents.add(NodeAttemptEventMapper.toEvent(
                        attempt, run.getJobId(), "CANCELLED", now, null));
            }
        }

        // 5. 活动子项检查（RUNNING Task / RUNNING Attempt —— 本阶段不强行覆盖）
        boolean hasRunningTask = taskRepository.existsByRunIdAndStatus(run.getId(), "RUNNING");
        boolean hasRunningAttempt = nodeLogRepository.existsByRunIdAndStatus(run.getId(), "RUNNING");
        if (hasRunningTask || hasRunningAttempt) {
            log.info("[RunCancellation] Run {} still has running task/attempt, stay CANCELLING", run.getId());
            return CancellationCompletion.completed(runId, PipelineRunStatus.CANCELLING,
                    taskCount, attemptCount, false);
        }

        // 6. 无活动子项 → CANCELLED（保留首次 cancelRequestedAt / statusMessage；errorMessage 空）
        run.setStatus(PipelineRunStatus.CANCELLED);
        if (run.getCancelRequestedAt() == null) run.setCancelRequestedAt(now);
        run.setFinishedAt(now);
        // statusMessage 保留第一次取消原因，不覆盖；errorMessage 保持为空 —— 取消不是错误
        runRepository.save(run);

        // 7. 事件（B.2 契约）：Attempt finished → Task statusChanged → Run statusChanged → Job 投影
        for (var attemptEvent : attemptEvents) {
            for (var listener : eventListeners) listener.onNodeAttemptFinished(attemptEvent);
        }
        for (PipelineTask task : unstartedBefore) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        publishRunStatusChanged(run, PipelineRunStatus.CANCELLED, null);
        jobRepository.findById(run.getJobId()).ifPresent(job ->
                runService.syncJobCompatStatusFromCancellation(job, run));

        log.info("[RunCancellation] Run {} (job {}) CANCELLING → CANCELLED: tasks={}, attempts={}",
                run.getId(), run.getJobId(), taskCount, attemptCount);
        return CancellationCompletion.completed(runId, PipelineRunStatus.CANCELLED,
                taskCount, attemptCount, true);
    }

    // ==================== 单文件取消收敛（DEV-06C.2） ====================

    /**
     * 单文件取消收敛（DEV-06C.2）— 执行器在单文件 / 节点边界检查点检测到取消后，
     * 把【当前 Task】与【当前轮次的活动 Attempt】幂等收敛为 CANCELLED，
     * 随后推进 Run 收敛（{@link #tryCompleteCancellation(UUID)}）。
     * <p>
     * 规则：
     * <ul>
     *   <li>防漂移：Task 不存在或不属于 {@code runId} → 不做任何修改（反漂移校验）；</li>
     *   <li>Task：仅 PENDING / QUEUED / RUNNING → CANCELLED（不写 errorMessage）；
     *       已终态（SUCCESS/WARN/FAILED/SKIPPED/PENDING_ARBITRATION/CANCELLED）绝不覆盖；</li>
     *   <li>Attempt：仅当前 Task 当前轮次（taskAttemptNo）的 PENDING/RUNNING
     *       → CANCELLED（endTime=now、durationMs 按 startTime 补齐）；
     *       历史 Attempt（成功/警告/失败/跳过/待裁决/已取消）绝不触碰；</li>
     *   <li>事件只为真实条件更新命中的行发布（Attempt finished → Task statusChanged 顺序）；</li>
     *   <li>Run 已 CANCELLED 但残留 RUNNING Task/Attempt → 仍然幂等清理；</li>
     *   <li>不删除任何记录、不递增 attemptNo、不写错误信息（取消不是错误）。</li>
     * </ul>
     * <p>
     * 锁顺序（DEV-05.1 契约）：Job → Run → Task → Attempt。
     * Task/Attempt 的条件更新都在 Run 行锁之后 —— 与"取消入口 / 收敛入口 /
     * 执行权领取"串行化，不会互相覆盖。
     */
    @Transactional
    public CancellationCompletion cancelCurrentExecution(UUID runId, UUID taskId, Integer taskAttemptNo) {
        // 1. 无锁标量预读 jobId（锁序：Job → Run → Task → Attempt）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            return CancellationCompletion.notCancellable(runId);
        }
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new RunNotFoundException("Job not found: " + jobId));
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new RunNotFoundException("Run " + runId + " does not belong to job " + jobId);
        }
        boolean inCancellationFlow = run.getStatus() == PipelineRunStatus.CANCELLING
                || run.getStatus() == PipelineRunStatus.CANCELLED;

        // 2. Task 行锁 + 防漂移校验：Task 必须归属当前 Run
        LocalDateTime now = LocalDateTime.now();
        PipelineTask task = taskRepository.lockById(taskId)
                .orElse(null);
        if (task == null || !runId.equals(task.getRunId())) {
            log.warn("[RunCancellation] cancelCurrentExecution: task {} does not belong to run {} — skip",
                    taskId, runId);
            return CancellationCompletion.notCancellable(runId);
        }
        int round = taskAttemptNo != null && taskAttemptNo >= 1 ? taskAttemptNo : 1;

        // 3. Attempt：当前轮次的 PENDING/RUNNING → CANCELLED（终态/历史轮次绝不触碰）。
        //    快照 + 逐条条件更新（与 QUEUED 取消同一模式）：只为真实命中的行发布事件。
        List<PipelineTaskNodeLog> activeAttempts = nodeLogRepository
                .findByTaskIdAndTaskAttemptNoOrderBySequenceNoAscIdAsc(taskId, round).stream()
                .filter(a -> "PENDING".equals(a.getStatus()) || "RUNNING".equals(a.getStatus()))
                .toList();
        List<com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent> attemptEvents = new ArrayList<>();
        int attemptCount = 0;
        for (PipelineTaskNodeLog attempt : activeAttempts) {
            Long duration = attempt.getStartTime() != null
                    ? Duration.between(attempt.getStartTime(), now).toMillis() : null;
            int updated = nodeLogRepository.cancelUnfinishedById(
                    attempt.getId(), now, duration, now);
            if (updated > 0) {
                attemptCount++;
                attemptEvents.add(NodeAttemptEventMapper.toEvent(
                        attempt, run.getJobId(), "CANCELLED", now, duration));
            }
        }

        // 4. Task：仅 PENDING/QUEUED/RUNNING → CANCELLED（不写 errorMessage —— 取消不是错误）
        boolean taskActive = "PENDING".equals(task.getStatus())
                || "QUEUED".equals(task.getStatus())
                || "RUNNING".equals(task.getStatus());
        int taskCount = 0;
        if (taskActive) {
            taskCount = taskRepository.cancelActiveById(taskId, now);
        }

        // 5. 事件（只为真实命中的行发布）：Attempt finished → Task statusChanged
        for (var attemptEvent : attemptEvents) {
            for (var listener : eventListeners) listener.onNodeAttemptFinished(attemptEvent);
        }
        if (taskCount > 0) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(taskId, run.getJobId(), "CANCELLED", null);
            }
        }

        // 6. 推进 Run 收敛（CANCELLING → CANCELLED / 残留清理 / 幂等确认）
        CancellationCompletion completion = tryCompleteCancellation(runId);
        if (completion.isTouched() || inCancellationFlow) {
            log.info("[RunCancellation] cancelCurrentExecution: run={} task={} round={} "
                            + "cancelledTasks={} cancelledAttempts={}",
                    runId, taskId, round, taskCount, attemptCount);
        }
        // 命中数合并返回（completion 的计数不含本方法直接命中的当前 Task/Attempt）
        return taskCount > 0 || attemptCount > 0
                ? new CancellationCompletion(runId, completion.getStatus(),
                        completion.getCancelledTaskCount() + taskCount,
                        completion.getCancelledAttemptCount() + attemptCount,
                        true, completion.isCompleted())
                : completion;
    }

    /**
     * 收敛结果（DEV-06C.1）— {@code touched=false} 表示 Run 不处于
     * 取消流程（无需收敛，调用方继续正常 finalize）；{@code completed}
     * 表示 Run 是否已推进为 CANCELLED（false = 仍有 RUNNING 子项，保持 CANCELLING）。
     */
    @lombok.Value
    public static class CancellationCompletion {
        UUID runId;
        /** 收敛时的 Run 状态（CANCELLING / CANCELLED；非取消流程为当前状态） */
        PipelineRunStatus status;
        int cancelledTaskCount;
        int cancelledAttemptCount;
        /** Run 是否处于取消流程（CANCELLING/CANCELLED 才为 true） */
        boolean touched;
        /** Run 是否已收敛为 CANCELLED */
        boolean completed;

        static CancellationCompletion notCancellable(UUID runId) {
            return new CancellationCompletion(runId, null, 0, 0, false, false);
        }

        static CancellationCompletion completed(UUID runId, PipelineRunStatus status,
                                                int taskCount, int attemptCount, boolean done) {
            return new CancellationCompletion(runId, status, taskCount, attemptCount, true, done);
        }
    }

    // ==================== 启动恢复（DEV-06D.1） ====================

    /**
     * 启动恢复入口（DEV-06D.1）— 服务重启后由 {@code PipelineStartupRecovery}
     * 按 Run 逐个委托调用，把取消流程状态收敛到一致终态。
     * <p>
     * 规则（与运行期取消语义同源，不复制收敛逻辑之外的状态机）：
     * <ul>
     *   <li>Run=CANCELLING → Run=CANCELLED：finishedAt=now、保留首次
     *       cancelRequestedAt 与 statusMessage（取消语义，errorMessage 保持为空
     *       —— 取消不是错误）；其 PENDING/QUEUED/RUNNING Task → CANCELLED
     *       （不写 errorMessage）；PENDING/RUNNING Attempt → CANCELLED
     *       （endTime=now、durationMs 按 startTime 补齐、logOutput/errorMessage
     *       原样保留、attemptNo 不变）；已完成子项（SUCCESS/WARN/FAILED/SKIPPED/
     *       PENDING_ARBITRATION/CANCELLED）绝不触碰；Job 最新投影 → CANCELLED。</li>
     *   <li>Run=已 CANCELLED 但残留活动子项（异常崩溃留下的 PENDING/QUEUED/RUNNING
     *       Task 或 Attempt）→ 幂等清理为 CANCELLED；不改 Run 的
     *       finishedAt/cancelRequestedAt/statusMessage，不重复发 Run 事件。</li>
     *   <li>其他状态（QUEUED/RUNNING/终态）→ 不属于取消恢复职责，
     *       返回 {@code touched=false}（由启动恢复器按普通中断语义处理）。</li>
     * </ul>
     * <p>
     * 锁顺序（DEV-05.1 契约）：Job → Run → Task → Attempt；条件更新保证
     * 终态不被覆盖，重复调用（第二次恢复）完全幂等。
     */
    @Transactional
    public CancellationCompletion recoverCancellationAfterRestart(UUID runId) {
        // 1. 无锁标量预读 jobId（与 cancel/tryComplete 同一锁序：Job → Run → Task/Attempt）
        UUID jobId = runRepository.findJobIdById(runId).orElse(null);
        if (jobId == null) {
            return CancellationCompletion.notCancellable(runId);
        }
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new RunNotFoundException("Job not found: " + jobId));
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        if (!run.getJobId().equals(jobId)) {
            throw new RunNotFoundException("Run " + runId + " does not belong to job " + jobId);
        }

        // 2. 非取消流程状态（QUEUED/RUNNING/普通终态）→ 启动恢复器自行按中断语义处理
        if (run.getStatus() != PipelineRunStatus.CANCELLING
                && run.getStatus() != PipelineRunStatus.CANCELLED) {
            return CancellationCompletion.notCancellable(runId);
        }

        LocalDateTime now = LocalDateTime.now();
        boolean wasCancelling = run.getStatus() == PipelineRunStatus.CANCELLING;

        // 3. Task：PENDING/QUEUED 批量条件更新 + RUNNING 逐条条件更新
        //    （终态 Task 不在快照中 → 不触碰、不发事件）
        List<PipelineTask> unstartedBefore = taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "QUEUED"));
        int taskCount = taskRepository.cancelUnstartedByRunId(run.getId(), now);

        List<com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent> attemptEvents = new ArrayList<>();
        List<PipelineTask> cancelledRunningTasks = new ArrayList<>();
        int attemptCount = 0;
        for (PipelineTask runningTask : taskRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("RUNNING"))) {
            int updated = taskRepository.cancelActiveById(runningTask.getId(), now);
            if (updated > 0) {
                taskCount++;
                cancelledRunningTasks.add(runningTask);
            }
        }

        // 4. Attempt：PENDING/RUNNING → CANCELLED（endTime=now、durationMs 按 startTime 补齐；
        //    logOutput/errorMessage 历史字段原样保留、attemptNo 不变、终态不覆盖）
        for (PipelineTaskNodeLog attempt : nodeLogRepository.findByRunIdAndStatusIn(
                run.getId(), List.of("PENDING", "RUNNING"))) {
            Long duration = attempt.getStartTime() != null
                    ? Duration.between(attempt.getStartTime(), now).toMillis() : null;
            int updated = nodeLogRepository.cancelUnfinishedById(
                    attempt.getId(), now, duration, now);
            if (updated > 0) {
                attemptCount++;
                attemptEvents.add(NodeAttemptEventMapper.toEvent(
                        attempt, run.getJobId(), "CANCELLED", now, duration));
            }
        }

        // 5. CANCELLING → 推进 Run 终态；已 CANCELLED → 只清理残留、不改 Run 字段
        if (wasCancelling) {
            run.setStatus(PipelineRunStatus.CANCELLED);
            if (run.getCancelRequestedAt() == null) {
                run.setCancelRequestedAt(now); // 兜底：崩溃前未及写入首取消时间
            }
            run.setFinishedAt(now);
            // statusMessage 保留取消语义（原因为空时补默认取消原因）；errorMessage 保持为空
            if (run.getStatusMessage() == null || run.getStatusMessage().isBlank()) {
                run.setStatusMessage(DEFAULT_REASON);
            }
            runRepository.save(run);
            publishRunStatusChanged(run, PipelineRunStatus.CANCELLED, null);
            jobRepository.findById(run.getJobId()).ifPresent(job ->
                    runService.syncJobCompatStatusFromCancellation(job, run));
        }

        // 6. 事件（B.2 契约）：Attempt finished → Task statusChanged；只为真实命中的行发布
        for (var attemptEvent : attemptEvents) {
            for (var listener : eventListeners) listener.onNodeAttemptFinished(attemptEvent);
        }
        for (PipelineTask task : unstartedBefore) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        for (PipelineTask task : cancelledRunningTasks) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }

        log.info("[RunCancellation] recovery for run {} ({}): cancelledTasks={}, cancelledAttempts={}",
                run.getId(), wasCancelling ? "CANCELLING→CANCELLED" : "CANCELLED residue cleanup",
                taskCount, attemptCount);
        return CancellationCompletion.completed(runId, PipelineRunStatus.CANCELLED,
                taskCount, attemptCount, true);
    }

    // ==================== 终态运行内未开始任务的显式结束 ====================

    /** 终态运行内未开始任务的显式结束服务（独立职责，保留下方薄委派入口兼容既有调用方与单测）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UnstartedTaskTerminationService unstartedTaskTerminationService;

    private UnstartedTaskTerminationService terminationService() {
        return unstartedTaskTerminationService != null
                ? unstartedTaskTerminationService
                : new UnstartedTaskTerminationService(runRepository, taskRepository, eventListeners);
    }

    /** 显式结束的默认原因（不重新处理文件、不调用 AI）。 */
    public static final String DEFAULT_TERMINATE_REASON = "用户结束未执行任务（不重新处理文件）";
    /** 异常失败收口自动结束的来源标记。 */
    public static final String ORIGIN_RUN_FAILURE = "RUN_FAILURE_AUTO_CLOSE";
    /** 删除入口手动结束的来源标记。 */
    public static final String ORIGIN_MANUAL_TERMINATE = "MANUAL_TERMINATE";

    /** 派发层目标任务在自身生命周期 begin 之前即失败（来源缺失/恢复校验拒绝等）。 */
    public static final String ORIGIN_PRE_BEGIN_FAILURE = "EXECUTION_PRE_BEGIN";

    @Transactional
    public TaskTerminationResult terminateUnstartedTask(UUID taskId, String reason) {
        return terminationService().terminateUnstartedTask(taskId, reason);
    }

    @Transactional
    public TaskTerminationResult terminateUnstartedTasks(UUID runId, String reason) {
        return terminationService().terminateUnstartedTasks(runId, reason);
    }

    /** 结束结果 —— 稳定内部类型，HTTP 层直接序列化。 */
    @lombok.Value
    public static class TaskTerminationResult {
        UUID runId;
        PipelineRunStatus runStatus;
        int cancelledTaskCount;
        boolean transitioned;
        String message;

        static TaskTerminationResult of(PipelineRun run, int cancelledTaskCount, String message) {
            return new TaskTerminationResult(run.getId(), run.getStatus(),
                    cancelledTaskCount, cancelledTaskCount > 0, message);
        }
    }

    // ==================== 结果类型 ====================

    /**
     * 取消请求结果 — 稳定内部类型（非 Map），供领域层与后续 HTTP 层（DEV-06B.2）共同使用。
     */
    @lombok.Value
    @lombok.Builder
    public static class CancellationResult {
        UUID runId;
        UUID jobId;
        PipelineRunStatus status;
        LocalDateTime cancelRequestedAt;
        LocalDateTime finishedAt;
        String message;
        /** 本次调用是否真实发生状态转换（幂等重复取消 = false） */
        boolean transitioned;
        /** 本次直接取消的 Task 数（仅 QUEUED→CANCELLED 可能 > 0） */
        int cancelledTaskCount;
        /** 本次直接取消的 NodeAttempt 数（仅 QUEUED→CANCELLED 可能 > 0） */
        int cancelledAttemptCount;

        static CancellationResult of(PipelineRun run, boolean transitioned,
                                     int taskCount, int attemptCount, String message) {
            return CancellationResult.builder()
                    .runId(run.getId())
                    .jobId(run.getJobId())
                    .status(run.getStatus())
                    .cancelRequestedAt(run.getCancelRequestedAt())
                    .finishedAt(run.getFinishedAt())
                    .message(message)
                    .transitioned(transitioned)
                    .cancelledTaskCount(taskCount)
                    .cancelledAttemptCount(attemptCount)
                    .build();
        }
    }
}
