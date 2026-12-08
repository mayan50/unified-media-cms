package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 终态运行内"从未开始"（PENDING/QUEUED）任务的显式人工结束服务。
 * <p>
 * 从 {@link PipelineRunCancellationService} 拆出，使取消服务专注「活跃运行取消与收敛」，
 * 本服务专注「已终结运行中残留未开始任务的收尾」，两者互不混杂。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UnstartedTaskTerminationService {

    private final PipelineRunRepository runRepository;
    private final PipelineTaskRepository taskRepository;
    private final List<PipelineEventListener> eventListeners;

    /**
     * 结束单个"从未开始"（PENDING/QUEUED）任务 —— 不重新处理文件、不调用 AI、
     * 不触碰冻结输入/哈希/日志，只在任务 outcome 留结束事实并置 CANCELLED。
     */
    @Transactional
    public PipelineRunCancellationService.TaskTerminationResult terminateUnstartedTask(UUID taskId, String reason) {
        PipelineTaskRepository.RunJobLocator locator = taskRepository
                .findRunJobLocatorById(taskId)
                .orElseThrow(() -> new RunNotFoundException("Task not found: " + taskId));
        PipelineRun run = lockTerminalRunForTermination(locator.getRunId());
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new RunNotFoundException("Task not found: " + taskId));
        if (!run.getId().equals(task.getRunId())) {
            throw new TaskTerminationRejectedException("任务归属运行已变化，请刷新后重试");
        }
        if ("RUNNING".equals(task.getStatus())) {
            throw new TaskTerminationRejectedException("任务正在执行，不能结束；请先取消运行");
        }
        LocalDateTime now = LocalDateTime.now();
        String effectiveReason = effectiveTerminationReason(reason);
        List<PipelineTask> targets = "PENDING".equals(task.getStatus()) || "QUEUED".equals(task.getStatus())
                ? List.of(task) : List.of();
        recordTerminationOutcome(targets, effectiveReason, PipelineRunCancellationService.ORIGIN_MANUAL_TERMINATE, now);
        int hit = targets.isEmpty() ? 0 : taskRepository.cancelUnstartedById(taskId, now);
        if (hit > 0) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(taskId, run.getJobId(), "CANCELLED", null);
            }
        }
        log.info("[UnstartedTaskTermination] terminateUnstartedTask {} in run {} ({}): hit={}, reason={}",
                taskId, run.getId(), run.getStatus(), hit, effectiveReason);
        return PipelineRunCancellationService.TaskTerminationResult.of(run, Math.max(hit, 0), effectiveReason);
    }

    /**
     * 结束一个终态 Run 下全部"从未开始"任务（删除入口的 Run 级操作）。
     */
    @Transactional
    public PipelineRunCancellationService.TaskTerminationResult terminateUnstartedTasks(UUID runId, String reason) {
        PipelineRun run = lockTerminalRunForTermination(runId);
        if (taskRepository.existsByRunIdAndStatus(runId, "RUNNING")) {
            throw new TaskTerminationRejectedException(
                    "运行仍有执行中的任务，请先取消运行再结束未执行任务");
        }
        LocalDateTime now = LocalDateTime.now();
        String effectiveReason = effectiveTerminationReason(reason);
        List<PipelineTask> targets = taskRepository.findByRunIdAndStatusIn(
                runId, List.of("PENDING", "QUEUED"));
        recordTerminationOutcome(targets, effectiveReason, PipelineRunCancellationService.ORIGIN_MANUAL_TERMINATE, now);
        int hit = targets.isEmpty() ? 0 : taskRepository.cancelUnstartedByRunId(runId, now);
        for (PipelineTask task : targets) {
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(task.getId(), run.getJobId(), "CANCELLED", null);
            }
        }
        log.info("[UnstartedTaskTermination] terminateUnstartedTasks run {} ({}): hit={}/{}, reason={}",
                runId, run.getStatus(), hit, targets.size(), effectiveReason);
        return PipelineRunCancellationService.TaskTerminationResult.of(run, hit, effectiveReason);
    }

    private PipelineRun lockTerminalRunForTermination(UUID runId) {
        UUID jobId = runRepository.findJobIdById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        runRepository.lockJobForUpdate(jobId)
                .orElseThrow(() -> new RunNotFoundException("Job not found: " + jobId));
        PipelineRun run = runRepository.lockById(runId)
                .orElseThrow(() -> new RunNotFoundException("Run not found: " + runId));
        if (!jobId.equals(run.getJobId())) {
            throw new RunNotFoundException(
                    "Run " + runId + " does not belong to job " + jobId);
        }
        if (run.getStatus() == null || PipelineRunStatus.isActive(run.getStatus().name())) {
            throw new TaskTerminationRejectedException(
                    "运行仍在排队/执行/取消中，请先取消运行再结束未执行任务");
        }
        if (run.getStatus() == PipelineRunStatus.PENDING_ARBITRATION) {
            throw new TaskTerminationRejectedException(
                    "运行待人工裁决，请使用取消运行功能结束整次处理");
        }
        return run;
    }

    private void recordTerminationOutcome(List<PipelineTask> targets, String reason, String origin, LocalDateTime now) {
        for (PipelineTask task : targets) {
            var outcome = task.getOrganizationOutcome() == null
                    ? new LinkedHashMap<String, Object>()
                    : new LinkedHashMap<>(task.getOrganizationOutcome());
            outcome.put("termination", Map.of(
                    "origin", origin,
                    "reason", reason,
                    "previousStatus", String.valueOf(task.getStatus()),
                    "terminatedAt", now.toString()));
            task.setOrganizationOutcome(outcome);
            taskRepository.save(task);
        }
    }

    private static String effectiveTerminationReason(String reason) {
        String safe = SafeErrorSummaries.summarize(reason);
        if (safe == null || safe.isBlank()) safe = PipelineRunCancellationService.DEFAULT_TERMINATE_REASON;
        return safe.length() > 255 ? safe.substring(0, 255) : safe;
    }
}
