package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskContext;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.payload.NodeExecutionResult;
import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * 任务日志管理器 — 所有日志写操作使用 {@code REQUIRES_NEW} 独立事务，
 * 确保即使主流程回滚，日志也能落库，前端不会变成"瞎子"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineTaskLogManager {

    private final PipelineTaskRepository taskRepository;
    private final PipelineTaskNodeLogRepository taskNodeLogRepository;
    private final List<PipelineEventListener> eventListeners;

    /** 写启动日志 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveStartLog(UUID taskId, UUID jobId, PipelineTaskContext ctx, String message) {
        String fp = PipelineTaskContext.getRemotePath(ctx);
        PipelineTask t = findOrCreateTask(jobId, fp);
        t.setAssetId(ctx.getAssetId());
        t.setStatus(PipelineTaskStatus.RUNNING.name());
        t.setErrorMessage(null);  // 清除旧错误信息（retry 场景）
        taskRepository.save(t);

        String logOutput = "1   系统前置检查\n    [OK] " + message;
        PipelineTaskNodeLog nodeLog = PipelineTaskNodeLog.builder()
                .taskId(t.getId()).nodeName("PreCheck").nodeLabel("系统前置检查")
                .status(PipelineTaskStatus.SUCCESS.name()).startTime(java.time.LocalDateTime.now()).endTime(java.time.LocalDateTime.now())
                .durationMs(0L).logOutput(logOutput).build();
        taskNodeLogRepository.save(nodeLog);

        var logEvent = new NodeLogEvent(t.getId(), jobId, nodeLog.getId(),
                "PreCheck", "系统前置检查", PipelineTaskStatus.SUCCESS.name(),
                nodeLog.getStartTime().toString(), nodeLog.getEndTime().toString(),
                0L, logOutput, null);
        for (var listener : eventListeners) {
            listener.onNodeLogCreated(t.getId(), jobId, logEvent);
        }
    }

    /** 写单条节点执行结果日志（实时写入，每完成一个节点就调用） */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveSingleNodeResult(UUID jobId, PipelineTaskContext ctx, NodeExecutionResult r) {
        String fp = PipelineTaskContext.getRemotePath(ctx);
        if (fp == null) return;
        PipelineTask t = findOrCreateTask(jobId, fp);

        // 写节点日志
        String logOutput = null;
        if (!r.logs().isEmpty()) {
            int stepNum = taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(t.getId()).size() + 1;
            StringBuilder sb = new StringBuilder();
            sb.append(stepNum).append("   ").append(r.nodeLabel()).append("\n");
            for (String l : r.logs()) sb.append("    ").append(l).append("\n");
            logOutput = sb.toString().trim();
        }
        PipelineTaskNodeLog nodeLog = PipelineTaskNodeLog.builder()
                .taskId(t.getId()).nodeName(r.nodeName()).nodeLabel(r.nodeLabel())
                .status(r.status()).durationMs(r.durationMs()).logOutput(logOutput)
                .scrapeStatus(r.scrapeStatus() != null ? r.scrapeStatus().name() : null)
                .startTime(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(r.startEpochMs()),
                        java.time.ZoneId.systemDefault()))
                .endTime(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(r.startEpochMs() + r.durationMs()),
                        java.time.ZoneId.systemDefault()))
                .errorMessage(r.errorMessage()).build();
        taskNodeLogRepository.save(nodeLog);

        // 推送 WS 事件
        var logEvent = new NodeLogEvent(t.getId(), jobId, nodeLog.getId(),
                r.nodeName(), r.nodeLabel(), r.status(),
                nodeLog.getStartTime().toString(), nodeLog.getEndTime().toString(),
                r.durationMs(), logOutput, r.errorMessage());
        for (var listener : eventListeners) {
            listener.onNodeLogCreated(t.getId(), jobId, logEvent);
        }

        // 实时更新 Task 状态
        if (PipelineTaskStatus.FAILED.name().equals(r.status())) {
            t.setStatus(PipelineTaskStatus.FAILED.name());
            t.setErrorMessage(r.errorMessage());
        } else if (PipelineTaskStatus.PENDING_ARBITRATION.name().equals(r.status())) {
            t.setStatus(PipelineTaskStatus.PENDING_ARBITRATION.name());
        } else if (PipelineTaskStatus.SUCCESS.name().equals(r.status())) {
            t.setLastCompletedNode(r.nodeName());
            // 不急着标 SUCCESS，可能后面还有节点要跑
        }

        // 更新 scrapeStatus
        if (r.scrapeStatus() != null) {
            t.setScrapeStatus(r.scrapeStatus().name());
            for (var listener : eventListeners) {
                listener.onScrapeStatusChanged(t.getId(), jobId, r.scrapeStatus().name());
            }
        }

        taskRepository.save(t);

        // 推送 Task 状态变化事件
        for (var listener : eventListeners) {
            listener.onTaskStatusChanged(t.getId(), jobId, t.getStatus(), t.getErrorMessage());
        }
    }

    /** 写节点执行结果日志（批量写入，兼容旧调用） */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveNodeResults(UUID jobId, PipelineTaskContext ctx, List<NodeExecutionResult> results) {
        String fp = PipelineTaskContext.getRemotePath(ctx);
        if (fp == null || results.isEmpty()) return;
        PipelineTask t = findOrCreateTask(jobId, fp);
        for (var r : results) {
            String logOutput = null;
            if (!r.logs().isEmpty()) {
                int stepNum = taskNodeLogRepository.findByTaskIdOrderByStartTimeAsc(t.getId()).size() + 1;
                StringBuilder sb = new StringBuilder();
                sb.append(stepNum).append("   ").append(r.nodeLabel()).append("\n");
                for (String l : r.logs()) sb.append("    ").append(l).append("\n");
                logOutput = sb.toString().trim();
            }
            PipelineTaskNodeLog nodeLog = PipelineTaskNodeLog.builder()
                    .taskId(t.getId()).nodeName(r.nodeName()).nodeLabel(r.nodeLabel())
                    .status(r.status()).durationMs(r.durationMs()).logOutput(logOutput)
                    .scrapeStatus(r.scrapeStatus() != null ? r.scrapeStatus().name() : null)
                    .startTime(java.time.LocalDateTime.ofInstant(
                            java.time.Instant.ofEpochMilli(r.startEpochMs()),
                            java.time.ZoneId.systemDefault()))
                    .endTime(java.time.LocalDateTime.ofInstant(
                            java.time.Instant.ofEpochMilli(r.startEpochMs() + r.durationMs()),
                            java.time.ZoneId.systemDefault()))
                    .errorMessage(r.errorMessage()).build();
            taskNodeLogRepository.save(nodeLog);

            var logEvent = new NodeLogEvent(t.getId(), jobId, nodeLog.getId(),
                    r.nodeName(), r.nodeLabel(), r.status(),
                    nodeLog.getStartTime().toString(), nodeLog.getEndTime().toString(),
                    r.durationMs(), logOutput, r.errorMessage());
            for (var listener : eventListeners) {
                listener.onNodeLogCreated(t.getId(), jobId, logEvent);
                listener.onTaskStatusChanged(t.getId(), jobId, t.getStatus(), t.getErrorMessage());
            }
        }
        // 取最后一个 SUCCESS 状态的节点作为断点续跑的检查点
        // （不能取最后一个 result，因为最后一个可能是 SKIPPED/FAILED）
        results.stream()
                .filter(r -> PipelineTaskStatus.SUCCESS.name().equals(r.status()))
                .reduce((first, last2) -> last2)
                .ifPresent(r -> t.setLastCompletedNode(r.nodeName()));

        // Determine task status
        boolean hasFailed = results.stream().anyMatch(r -> PipelineTaskStatus.FAILED.name().equals(r.status()));
        boolean hasArbitration = results.stream().anyMatch(r -> PipelineTaskStatus.PENDING_ARBITRATION.name().equals(r.status()));
        boolean hasSuccess = results.stream().anyMatch(r -> PipelineTaskStatus.SUCCESS.name().equals(r.status()));
        boolean allSkipped = !hasFailed && !hasArbitration && !hasSuccess;
        if (hasFailed) {
            t.setStatus(PipelineTaskStatus.FAILED.name());
        } else if (hasArbitration) {
            t.setStatus(PipelineTaskStatus.PENDING_ARBITRATION.name());
        } else if (allSkipped) {
            // 所有节点都被跳过 → 任务标记为 SKIPPED（非 SUCCESS，因为没有实际处理）
            t.setStatus(PipelineTaskStatus.SKIPPED.name());
            log.warn("[TaskLogManager] All nodes SKIPPED for task {} (file={}) — no processor matched the format",
                    t.getId(), fp);
        } else {
            t.setStatus(PipelineTaskStatus.SUCCESS.name());
        }

        // Aggregate scrapeStatus from results
        results.stream()
                .filter(r -> r.scrapeStatus() != null)
                .reduce((first, last2) -> last2)
                .ifPresent(r -> {
                    t.setScrapeStatus(r.scrapeStatus().name());
                    for (var listener : eventListeners) {
                        listener.onScrapeStatusChanged(t.getId(), jobId, r.scrapeStatus().name());
                    }
                });

        taskRepository.save(t);
    }

    /** 写最终状态 — 仅当 Task 尚未标记为终态时才设为 SUCCESS */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFinalStatus(UUID jobId, PipelineTaskContext ctx) {
        String fp = PipelineTaskContext.getRemotePath(ctx);
        if (fp == null) return;
        PipelineTask t = findOrCreateTask(jobId, fp);
        t.setAssetId(ctx.getAssetId());
        // 只有非终态（RUNNING/PENDING）才升级为 SUCCESS，
        // 避免覆盖 saveNodeResults() 中已设置的 FAILED / PENDING_ARBITRATION
        String currentStatus = t.getStatus();
        if (currentStatus == null || PipelineTaskStatus.RUNNING.name().equals(currentStatus) || PipelineTaskStatus.PENDING.name().equals(currentStatus)) {
            t.setStatus(PipelineTaskStatus.SUCCESS.name());
        }
        taskRepository.save(t);
    }

    /** 写失败日志 — 同时将 Task 状态标记为 FAILED（避免僵尸 RUNNING 状态） */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailLog(UUID taskId, String errorMessage) {
        log.error("[PipelineTaskLogManager] PipelineTask {} failed: {}", taskId, errorMessage);
        if (taskId == null) return;
        taskRepository.findById(taskId).ifPresent(t -> {
            t.setStatus(PipelineTaskStatus.FAILED.name());
            t.setErrorMessage(errorMessage != null && errorMessage.length() > 2000
                    ? errorMessage.substring(0, 2000) : errorMessage);
            taskRepository.save(t);
            for (var listener : eventListeners) {
                listener.onTaskStatusChanged(t.getId(), t.getJobId(), t.getStatus(), t.getErrorMessage());
            }
        });
    }

    private PipelineTask findOrCreateTask(UUID jobId, String filePath) {
        if (filePath == null) {
            // filePath 为 null 时无法唯一标识 Task，与旧逻辑保持一致：始终创建新 Task
            return PipelineTask.builder().jobId(jobId).filePath(filePath).build();
        }
        return taskRepository.findByJobIdAndFilePath(jobId, filePath)
                .orElseGet(() -> PipelineTask.builder().jobId(jobId).filePath(filePath).build());
    }
}
