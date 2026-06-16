package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 流水线启动恢复器 — 应用启动时扫描所有中断的 Job/Task，
 * 标记为 FAILED 后自动重新执行（retry）。
 * <p>
 * 原因：后端重启后线程池丢失，RUNNING 状态的任务无法恢复执行，
 * 会变成"僵尸任务"永远卡在执行中。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineStartupRecovery {

    private final PipelineTaskRepository taskRepository;
    private final PipelineJobRepository jobRepository;
    private final PipelineJobService pipelineJobService;
    private final TransactionTemplate transactionTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOrphanedTasks() {
        // Phase 1: 在事务中标记所有 RUNNING 的 Task/Job 为 FAILED
        List<UUID> interruptedTaskIds = transactionTemplate.execute(status -> {
            List<UUID> ids = new ArrayList<>();

            // 1. 僵尸 Task：RUNNING 状态（线程丢失无法恢复）
            List<PipelineTask> orphanTasks = taskRepository.findByStatusIn(
                    List.of(PipelineTaskStatus.RUNNING.name()));
            if (!orphanTasks.isEmpty()) {
                log.warn("[StartupRecovery] Found {} orphaned tasks (RUNNING), marking as FAILED", orphanTasks.size());
                for (PipelineTask t : orphanTasks) {
                    t.setStatus(PipelineTaskStatus.FAILED.name());
                    t.setErrorMessage("服务重启，任务中断，正在自动重试...");
                    taskRepository.save(t);
                    ids.add(t.getId());
                    log.info("[StartupRecovery] Task {} ({}) → FAILED (will auto-retry)", t.getId(), t.getFilePath());
                }
            }

            // 2. 僵尸 Job：RUNNING → 标记为 FAILED（任务重试完成后 Job 状态会由 retryTask 更新）
            List<PipelineJob> orphanJobs = jobRepository.findByStatus(PipelineTaskStatus.RUNNING.name());
            if (!orphanJobs.isEmpty()) {
                log.warn("[StartupRecovery] Found {} orphaned jobs (RUNNING), marking as FAILED", orphanJobs.size());
                for (PipelineJob j : orphanJobs) {
                    j.setStatus(PipelineTaskStatus.FAILED.name());
                    j.setErrorMessage("服务重启，作业中断，任务正在自动重试...");
                    jobRepository.save(j);
                    log.info("[StartupRecovery] Job {} ({}) → FAILED (tasks will auto-retry)", j.getId(), j.getName());
                }
            }

            if (orphanTasks.isEmpty() && orphanJobs.isEmpty()) {
                log.info("[StartupRecovery] No orphaned tasks/jobs found, all clean");
            }

            return ids;
        });

        // Phase 2: 事务提交后，异步重新执行中断的任务
        if (interruptedTaskIds != null && !interruptedTaskIds.isEmpty()) {
            // 延迟 2 秒，确保应用完全就绪（插件加载、WebSocket 等初始化完成）
            new Thread(() -> {
                try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
                log.info("[StartupRecovery] Auto-retrying {} interrupted tasks...", interruptedTaskIds.size());
                for (UUID taskId : interruptedTaskIds) {
                    try {
                        pipelineJobService.retryTask(taskId);
                        log.info("[StartupRecovery] Auto-retry queued for task {}", taskId);
                    } catch (Exception e) {
                        log.error("[StartupRecovery] Auto-retry failed for task {}: {}", taskId, e.getMessage());
                    }
                }
            }, "startup-recovery").start();
        }
    }
}
