package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 流水线启动恢复器 — 以 PipelineRun 为恢复单位（DEV-03；DEV-06D.1 补充取消状态恢复）。
 * <p>
 * 服务启动时（ApplicationReadyEvent，晚于 Flyway、JPA 校验和全部
 * ApplicationRunner）按 Run 的数据库权威状态分流：
 * <ul>
 *   <li><b>CANCELLING Run</b>（取消请求已提交、收敛前进程崩溃）：委托取消领域服务
 *       {@link PipelineRunCancellationService#recoverCancellationAfterRestart(UUID)}
 *       收敛为 CANCELLED（finishedAt=now、保留首次 cancelRequestedAt/statusMessage、
 *       errorMessage 为空 —— 取消语义优先，不伪装成 FAILED）；其 PENDING/QUEUED/RUNNING
 *       Task 与 PENDING/RUNNING NodeAttempt 一并 CANCELLED，并发布运行期同源的状态事件；</li>
 *   <li><b>已 CANCELLED Run 的残留活动子项</b>（异常崩溃遗留）：仅幂等清理子项为
 *       CANCELLED，不触碰 Run 终态字段、不重复发 Run 事件；</li>
 *   <li><b>普通 QUEUED/RUNNING Run</b>：Run=FAILED（"服务重启导致执行中断"，原子
 *       条件更新 —— 与并发取消互斥，绝不把取消态改写成 FAILED），其归属 Task/Attempt
 *       一并 FAILED（Run 级范围，绝不跨 Run 误伤）；条件更新返回 0（取消竞态获胜）
 *       时改走取消恢复委托，保证最终只可能是 CANCELLED 或 FAILED 之一且与用户意图一致；</li>
 *   <li><b>LEGACY 数据</b>（runId 为空的遗留 Task/Attempt）：保持原有
 *       "重启中断 → FAILED" 语义，不伪装取消；</li>
 *   <li><b>SUCCESS/FAILED/PENDING_ARBITRATION/SKIPPED 终态 Run 及其子项</b>：
 *       完全不触碰（不扫描、不覆盖）；</li>
 *   <li>Job 兼容状态投影与 Run 最终状态一致（取消 → CANCELLED、中断 → FAILED）。</li>
 * </ul>
 * <p>
 * 历史真实性优先：中断就是中断（FAILED），用户取消就是取消（CANCELLED），互不伪装。
 * 不创建重复 Run、不删除历史、不静默重跑 — 用户可显式重试 Task 或启动新 Run。
 * <p>
 * 恢复在一个事务内完成；分类只依赖标量投影（id/status），Run 实体一律由取消领域服务
 * 的 {@code lockById} 在行锁下首次水合 —— 不把预读实体放进持久化上下文（避免一级缓存
 * 陈旧副本污染锁后判定）。任何恢复异常向上抛出并中止启动（避免带着不一致的
 * 取消/中断状态继续对外服务）。
 * <p>
 * 事件：取消恢复路径复用运行期事件契约发布 Run/Task/Attempt 状态变化（启动早期可能
 * 暂无 WebSocket 订阅者，无人接收不影响正确性；第二次幂等恢复零事件）。普通中断
 * FAILED 路径沿用 DEV-03 语义不发布事件 —— 页面加载时直接读到数据库终态。
 * <p>
 * ⚠️ 单实例假设：本恢复器假设重启前只有一个实例在写库（多实例安全恢复
 * 需要分布式租约，明确不在本阶段范围）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineStartupRecovery {

    private static final String INTERRUPTED_MESSAGE = "服务重启导致执行中断";

    private final PipelineTaskRepository taskRepository;
    private final PipelineJobRepository jobRepository;
    private final PipelineRunRepository runRepository;
    private final PipelineTaskNodeLogRepository nodeLogRepository;
    private final PipelineRunCancellationService cancellationService;
    private final TransactionTemplate transactionTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOrphanedRuns() {
        transactionTemplate.executeWithoutResult(status -> {
            // This recovery already requires a single live application instance. No expiry permits
            // another worker to take over a slow request while its original owner is still alive.
            runRepository.clearInterruptedExecutionOwners();
            int runsToCancelled = 0, tasksCancelled = 0, attemptsCancelled = 0;
            int runsToFailed = 0, tasksFailed = 0, attemptsFailed = 0, legacyFailed = 0;
            LocalDateTime now = LocalDateTime.now();

            // 1. CANCELLING Run（取消请求已提交、收敛前崩溃）→ CANCELLED（含活动子项）
            for (UUID runId : runRepository.findIdsByStatusIn(
                    List.of(PipelineRunStatus.CANCELLING.name()))) {
                var completion = cancellationService.recoverCancellationAfterRestart(runId);
                if (completion.isTouched()) {
                    runsToCancelled++;
                    tasksCancelled += completion.getCancelledTaskCount();
                    attemptsCancelled += completion.getCancelledAttemptCount();
                    log.warn("[StartupRecovery] Run {} (job={}) CANCELLING → CANCELLED (取消状态恢复): "
                                    + "tasks={}, attempts={}",
                            runId, runRepository.findJobIdById(runId).orElse(null),
                            completion.getCancelledTaskCount(), completion.getCancelledAttemptCount());
                }
            }

            // 2. 已 CANCELLED Run 的残留活动子项（崩溃遗留）→ 幂等清理，不改 Run 终态字段。
            //    标量扫描定位（PENDING/QUEUED/RUNNING Task、PENDING/RUNNING Attempt）；
            //    非取消流程的 QUEUED/RUNNING Run 由委托方法内部判定归属并返回 touched=false。
            Set<UUID> residueRunIds = new LinkedHashSet<>();
            residueRunIds.addAll(taskRepository.findRunIdsOfActiveTasks());
            residueRunIds.addAll(nodeLogRepository.findRunIdsOfActiveAttempts());
            for (UUID runId : residueRunIds) {
                var completion = cancellationService.recoverCancellationAfterRestart(runId);
                if (completion.isTouched() && runRepository.findStatusById(runId).orElse(null)
                        == PipelineRunStatus.CANCELLED) {
                    runsToCancelled++;
                    tasksCancelled += completion.getCancelledTaskCount();
                    attemptsCancelled += completion.getCancelledAttemptCount();
                    log.warn("[StartupRecovery] Run {} (job={}) 残留活动子项清理: "
                                    + "tasks={}, attempts={}",
                            runId, runRepository.findJobIdById(runId).orElse(null),
                            completion.getCancelledTaskCount(), completion.getCancelledAttemptCount());
                }
            }

            // 3. 普通 QUEUED/RUNNING Run → FAILED（服务重启导致执行中断）。
            //    Run 状态用原子条件更新写入（写锁下重查，与并发取消互斥：命中 0 = 取消
            //    竞态获胜，改走取消恢复，绝不把 CANCELLING/CANCELLED 覆盖成 FAILED）。
            for (UUID runId : runRepository.findIdsByStatusIn(List.of(
                    PipelineRunStatus.QUEUED.name(), PipelineRunStatus.RUNNING.name()))) {
                int updated = runRepository.failQueuedOrRunningById(
                        runId, INTERRUPTED_MESSAGE, now);
                if (updated == 0) {
                    PipelineRunStatus current = runRepository.findStatusById(runId).orElse(null);
                    if (current == PipelineRunStatus.CANCELLING
                            || current == PipelineRunStatus.CANCELLED) {
                        var completion = cancellationService.recoverCancellationAfterRestart(runId);
                        if (completion.isTouched()) {
                            runsToCancelled++;
                            tasksCancelled += completion.getCancelledTaskCount();
                            attemptsCancelled += completion.getCancelledAttemptCount();
                            log.warn("[StartupRecovery] Run {} 取消竞态获胜 → CANCELLED: "
                                            + "tasks={}, attempts={}",
                                    runId, completion.getCancelledTaskCount(),
                                    completion.getCancelledAttemptCount());
                        }
                    }
                    continue;
                }
                runsToFailed++;
                UUID jobId = runRepository.findJobIdById(runId).orElse(null);
                log.warn("[StartupRecovery] Run {} (job={}) → FAILED: {}",
                        runId, jobId, INTERRUPTED_MESSAGE);

                // 归属 Task：逐条条件更新（终态不覆盖，绝不跨 Run 误伤）
                for (PipelineTask task : taskRepository.findByRunIdAndStatusIn(runId,
                        List.of(PipelineTaskStatus.PENDING.name(),
                                PipelineTaskStatus.QUEUED.name(),
                                PipelineTaskStatus.RUNNING.name()))) {
                    int hit = taskRepository.failActiveById(
                            task.getId(), INTERRUPTED_MESSAGE, now);
                    if (hit > 0) {
                        tasksFailed++;
                        log.info("[StartupRecovery] Task {} ({}) → FAILED: {}",
                                task.getId(), task.getFilePath(), INTERRUPTED_MESSAGE);
                    }
                }

                // 归属 RUNNING Attempt：FAILED + endTime/durationMs（历史字段保留）
                for (PipelineTaskNodeLog attempt : nodeLogRepository.findByRunIdAndStatusIn(
                        runId, List.of("RUNNING"))) {
                    Long duration = attempt.getStartTime() != null
                            ? Duration.between(attempt.getStartTime(), now).toMillis() : null;
                    int hit = nodeLogRepository.finishRunningAttempt(
                            attempt.getId(), "FAILED", null, now, duration,
                            null, INTERRUPTED_MESSAGE, now);
                    if (hit > 0) {
                        attemptsFailed++;
                    }
                }

                // Job 兼容投影：以最新 Run 状态为准（FAILED）
                if (jobId != null) {
                    jobRepository.findById(jobId).ifPresent(job -> {
                        job.setStatus(PipelineRunStatus.FAILED.name());
                        job.setErrorMessage(INTERRUPTED_MESSAGE);
                        jobRepository.save(job);
                        log.info("[StartupRecovery] Job {} compat status → FAILED", job.getId());
                    });
                }
            }

            // 4. LEGACY 数据（runId 为空的遗留 Task/Attempt）：重启中断 → FAILED（不伪装取消）
            for (PipelineTask legacyTask : taskRepository.findByRunIdIsNullAndStatusIn(List.of(
                    PipelineTaskStatus.PENDING.name(),
                    PipelineTaskStatus.QUEUED.name(),
                    PipelineTaskStatus.RUNNING.name()))) {
                legacyTask.setStatus(PipelineTaskStatus.FAILED.name());
                legacyTask.setErrorMessage(INTERRUPTED_MESSAGE);
                taskRepository.save(legacyTask);
                legacyFailed++;
                log.info("[StartupRecovery] LEGACY Task {} ({}) → FAILED: {}",
                        legacyTask.getId(), legacyTask.getFilePath(), INTERRUPTED_MESSAGE);
            }
            for (PipelineTaskNodeLog legacyAttempt : nodeLogRepository.findByRunIdIsNullAndStatus("RUNNING")) {
                Long duration = legacyAttempt.getStartTime() != null
                        ? Duration.between(legacyAttempt.getStartTime(), now).toMillis() : null;
                int hit = nodeLogRepository.finishRunningAttempt(
                        legacyAttempt.getId(), "FAILED", null, now, duration,
                        null, INTERRUPTED_MESSAGE, now);
                if (hit > 0) {
                    legacyFailed++;
                }
            }

            // 5. 汇总日志（不输出任何凭证/连接信息；含"未能收敛"探测）
            long unconverged = taskRepository.countActiveTasksOfTerminalRuns()
                    + nodeLogRepository.countActiveAttemptsOfTerminalRuns();
            if (runsToCancelled == 0 && runsToFailed == 0 && tasksFailed == 0
                    && attemptsCancelled == 0 && attemptsFailed == 0 && legacyFailed == 0
                    && unconverged == 0) {
                log.info("[StartupRecovery] No orphaned runs/tasks/attempts found, all clean");
            } else {
                log.warn("[StartupRecovery] Recovery summary: "
                                + "runs→CANCELLED={}, cancelledTasks={}, cancelledAttempts={}, "
                                + "runs→FAILED={}, failedTasks={}, failedAttempts={}, legacyFailed={}, "
                                + "unconvergedRecords={}; history preserved, no auto-retry",
                        runsToCancelled, tasksCancelled, attemptsCancelled,
                        runsToFailed, tasksFailed, attemptsFailed, legacyFailed,
                        unconverged > 0);
            }
        });
    }
}
