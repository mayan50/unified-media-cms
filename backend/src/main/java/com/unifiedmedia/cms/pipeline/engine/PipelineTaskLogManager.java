package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskContext;
import com.unifiedmedia.cms.pipeline.payload.NodeExecutionResult;
import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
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
        String fp = PipelineTaskContext.getLocalPath(ctx);
        PipelineTask t = findOrCreateTask(jobId, fp);
        t.setAssetId(ctx.getAssetId());
        t.setStatus("RUNNING");
        taskRepository.save(t);

        String logOutput = "1   系统前置检查\n    [OK] " + message;
        PipelineTaskNodeLog nodeLog = PipelineTaskNodeLog.builder()
                .taskId(t.getId()).nodeName("PreCheck").nodeLabel("系统前置检查")
                .status("SUCCESS").startTime(java.time.LocalDateTime.now()).endTime(java.time.LocalDateTime.now())
                .durationMs(0L).logOutput(logOutput).build();
        taskNodeLogRepository.save(nodeLog);

        var logEvent = new NodeLogEvent(t.getId(), jobId, nodeLog.getId(),
                "PreCheck", "系统前置检查", "SUCCESS",
                nodeLog.getStartTime().toString(), nodeLog.getEndTime().toString(),
                0L, logOutput, null);
        for (var listener : eventListeners) {
            listener.onNodeLogCreated(t.getId(), jobId, logEvent);
        }
    }

    /** 写节点执行结果日志 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveNodeResults(UUID jobId, PipelineTaskContext ctx, List<NodeExecutionResult> results) {
        String fp = PipelineTaskContext.getLocalPath(ctx);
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
                    .startTime(java.time.LocalDateTime.now().minus(r.durationMs(), java.time.temporal.ChronoUnit.MILLIS))
                    .endTime(java.time.LocalDateTime.now()).errorMessage(r.errorMessage()).build();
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
        var last = results.get(results.size() - 1);
        if ("SUCCESS".equals(last.status())) t.setLastCompletedNode(last.nodeName());

        // Determine task status
        boolean hasFailed = results.stream().anyMatch(r -> "FAILED".equals(r.status()));
        boolean hasArbitration = results.stream().anyMatch(r -> "PENDING_ARBITRATION".equals(r.status()));
        if (hasFailed) {
            t.setStatus("FAILED");
        } else if (hasArbitration) {
            t.setStatus("PENDING_ARBITRATION");
        } else {
            t.setStatus("SUCCESS");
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

    /** 写最终状态 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFinalStatus(UUID jobId, PipelineTaskContext ctx) {
        String fp = PipelineTaskContext.getLocalPath(ctx);
        if (fp == null) return;
        PipelineTask t = findOrCreateTask(jobId, fp);
        t.setAssetId(ctx.getAssetId());
        t.setStatus("SUCCESS");
        taskRepository.save(t);
    }

    /** 写失败日志 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailLog(UUID taskId, String errorMessage) {
        // Task 已在 startLog 中创建，这里仅记录错误
        log.error("[PipelineTaskLogManager] PipelineTask {} failed: {}", taskId, errorMessage);
    }

    private PipelineTask findOrCreateTask(UUID jobId, String filePath) {
        List<PipelineTask> tasks = taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        for (int i = tasks.size() - 1; i >= 0; i--) {
            String taskFilePath = tasks.get(i).getFilePath();
            if (filePath != null && filePath.equals(taskFilePath)) return tasks.get(i);
        }
        return PipelineTask.builder().jobId(jobId).filePath(filePath).build();
    }
}
