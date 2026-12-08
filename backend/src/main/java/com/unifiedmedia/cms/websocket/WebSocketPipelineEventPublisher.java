package com.unifiedmedia.cms.websocket;

import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketPipelineEventPublisher implements PipelineEventListener {

    private final SimpMessagingTemplate messagingTemplate;
    private final PipelineTaskRepository taskRepository;

    /** Task 事件补充 runId（SPI 方法签名保持兼容，runId 由后端查询补充） */
    private UUID resolveRunId(UUID taskId) {
        if (taskId == null) return null;
        return taskRepository.findById(taskId).map(t -> t.getRunId()).orElse(null);
    }

    /**
     * 通知里直接显示文件名，避免前端再按 taskId 反查；
     * 事件本身仍只带任务标识，标题为空时前端回退到短 ID。
     */
    private com.unifiedmedia.cms.entity.PipelineTask loadTask(UUID taskId) {
        return taskId == null ? null : taskRepository.findById(taskId).orElse(null);
    }

    @Override
    public void onNodeLogCreated(UUID taskId, UUID jobId, NodeLogEvent logEvent) {
        messagingTemplate.convertAndSend("/topic/task/" + taskId, Map.of(
                "type", "nodeLog",
                "taskId", taskId,
                "jobId", jobId,
                "data", logEvent
        ));
        Map<String, Object> jobEvent = new LinkedHashMap<>();
        jobEvent.put("type", "nodeLog");
        jobEvent.put("taskId", taskId);
        jobEvent.put("jobId", jobId);
        UUID nodeLogRunId = resolveRunId(taskId);
        if (nodeLogRunId != null) jobEvent.put("runId", nodeLogRunId); // DEV-04.1：Job 事件补充 runId
        jobEvent.put("data", logEvent);
        messagingTemplate.convertAndSend("/topic/job/" + jobId, jobEvent);
        log.info("[WS] Pushed nodeLog to task/{} and job/{}", taskId, jobId);
    }

    @Override
    public void onTaskStatusChanged(UUID taskId, UUID jobId, String status, String errorMessage) {
        var task = loadTask(taskId);
        UUID runId = task != null ? task.getRunId() : null;
        String fileName = task != null ? task.getDisplayFileName() : null;
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "statusChanged");
        event.put("taskId", taskId);
        event.put("jobId", jobId != null ? jobId : "");
        if (runId != null) event.put("runId", runId);  // DEV-03：兼容扩展字段
        event.put("status", status);
        event.put("errorMessage", errorMessage != null ? errorMessage : "");
        if (fileName != null && !fileName.isBlank()) event.put("displayFileName", fileName);
        messagingTemplate.convertAndSend("/topic/task/" + taskId, event);
        if (jobId != null) {
            Map<String, Object> jobEvent = new LinkedHashMap<>();
            jobEvent.put("type", "taskStatusChanged");
            jobEvent.put("taskId", taskId);
            jobEvent.put("jobId", jobId);
            if (runId != null) jobEvent.put("runId", runId);
            jobEvent.put("status", status);
            if (fileName != null && !fileName.isBlank()) jobEvent.put("displayFileName", fileName);
            messagingTemplate.convertAndSend("/topic/job/" + jobId, jobEvent);
        }
        // 全局推送：任何页面都能收到任务状态变化通知
        messagingTemplate.convertAndSend("/topic/pipeline", event);
        log.info("[WS] Pushed taskStatusChanged for task/{} to job/{}", taskId, jobId);
    }

    @Override
    public void onJobStatusChanged(UUID jobId, String status) {
        Map<String, Object> event = Map.of(
                "type", "jobStatusChanged",
                "jobId", jobId,
                "status", status
        );
        messagingTemplate.convertAndSend("/topic/job/" + jobId, event);
        // 全局推送
        messagingTemplate.convertAndSend("/topic/pipeline", event);
        log.info("[WS] Pushed jobStatusChanged for job/{}", jobId);
    }

    @Override
    public void onNodeLogsCleared(UUID taskId, UUID jobId) {
        messagingTemplate.convertAndSend("/topic/task/" + taskId, Map.of(
                "type", "logsCleared",
                "taskId", taskId
        ));
        Map<String, Object> jobEvent = new LinkedHashMap<>();
        jobEvent.put("type", "logsCleared");
        jobEvent.put("taskId", taskId);
        jobEvent.put("jobId", jobId);
        UUID clearRunId = resolveRunId(taskId);
        if (clearRunId != null) jobEvent.put("runId", clearRunId); // DEV-04.1：Job 事件补充 runId
        messagingTemplate.convertAndSend("/topic/job/" + jobId, jobEvent);
        log.info("[WS] Pushed logsCleared for task/{} and job/{}", taskId, jobId);
    }

    /**
     * Run 状态变化事件（DEV-03 新增）— 推送到 /topic/run/{runId} 与 /topic/job/{jobId}，
     * 供后续运行历史界面实时刷新。SPI 中以 default 方法扩展，不破坏现有实现。
     */
    @Override
    public void onRunStatusChanged(UUID runId, UUID jobId, String status, String errorMessage) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "runStatusChanged");
        event.put("runId", runId);
        event.put("jobId", jobId);
        event.put("status", status);
        event.put("errorMessage", errorMessage != null ? errorMessage : "");
        event.put("timestamp", System.currentTimeMillis());
        messagingTemplate.convertAndSend("/topic/run/" + runId, event);
        if (jobId != null) messagingTemplate.convertAndSend("/topic/job/" + jobId, event);
        messagingTemplate.convertAndSend("/topic/pipeline", event);
        log.info("[WS] Pushed runStatusChanged for run/{} to job/{}: {}", runId, jobId, status);
    }

    @Override
    public void onScrapeStatusChanged(UUID taskId, UUID jobId, String scrapeStatus) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "scrapeStatusChanged");
        payload.put("taskId", taskId);
        payload.put("jobId", jobId);
        payload.put("scrapeStatus", scrapeStatus);
        payload.put("timestamp", System.currentTimeMillis());
        UUID scrapeRunId = resolveRunId(taskId);
        if (scrapeRunId != null) payload.put("runId", scrapeRunId); // DEV-04.1：Job 事件补充 runId

        messagingTemplate.convertAndSend("/topic/task/" + taskId, payload);
        if (jobId != null) messagingTemplate.convertAndSend("/topic/job/" + jobId, payload);
    }

    /**
     * 节点 Attempt 开始事件（DEV-05）— 推送到 /topic/task/{taskId} 与 /topic/job/{jobId}。
     * 两个 topic 的字段完全一致；runId 直接来自事件载荷（LEGACY 可为 null，不伪造）。
     */
    @Override
    public void onNodeAttemptStarted(com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent event) {
        publishAttemptEvent("nodeAttemptStarted", event);
    }

    /** 节点 Attempt 结束事件（DEV-05）— 同一 attemptId 已更新为终态。 */
    @Override
    public void onNodeAttemptFinished(com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent event) {
        publishAttemptEvent("nodeAttemptFinished", event);
    }

    private void publishAttemptEvent(String type, com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("attemptId", event.attemptId());
        if (event.runId() != null) payload.put("runId", event.runId());
        payload.put("taskId", event.taskId());
        payload.put("jobId", event.jobId());
        payload.put("taskAttemptNo", event.taskAttemptNo());
        payload.put("nodeId", event.nodeId());
        payload.put("nodeName", event.nodeName());
        payload.put("nodeLabel", event.nodeLabel());
        payload.put("nodeAttemptNo", event.nodeAttemptNo());
        payload.put("sequenceNo", event.sequenceNo());
        payload.put("triggerType", event.triggerType());
        payload.put("status", event.status());
        payload.put("startTime", event.startTime());
        payload.put("endTime", event.endTime());
        payload.put("durationMs", event.durationMs());
        if (event.errorMessage() != null) payload.put("errorMessage", event.errorMessage());
        if (event.scrapeStatus() != null) payload.put("scrapeStatus", event.scrapeStatus());
        if (event.logOutput() != null) payload.put("logOutput", event.logOutput());
        // PLUGIN-03A：失败策略与尝试进度（第 X/Y 次自动尝试）
        if (event.failureMode() != null) payload.put("failureMode", event.failureMode());
        if (event.executionTryNo() != null) payload.put("executionTryNo", event.executionTryNo());
        if (event.executionTryLimit() != null) payload.put("executionTryLimit", event.executionTryLimit());
        payload.put("timestamp", System.currentTimeMillis());

        messagingTemplate.convertAndSend("/topic/task/" + event.taskId(), payload);
        if (event.jobId() != null) messagingTemplate.convertAndSend("/topic/job/" + event.jobId(), payload);
        log.info("[WS] Pushed {} attempt={} to task/{} and job/{}", type, event.attemptId(), event.taskId(), event.jobId());
    }
}
