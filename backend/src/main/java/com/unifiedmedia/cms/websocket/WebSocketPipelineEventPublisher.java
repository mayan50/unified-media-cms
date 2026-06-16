package com.unifiedmedia.cms.websocket;

import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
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

    @Override
    public void onNodeLogCreated(UUID taskId, UUID jobId, NodeLogEvent logEvent) {
        messagingTemplate.convertAndSend("/topic/task/" + taskId, Map.of(
                "type", "nodeLog",
                "taskId", taskId,
                "jobId", jobId,
                "data", logEvent
        ));
        messagingTemplate.convertAndSend("/topic/job/" + jobId, Map.of(
                "type", "nodeLog",
                "taskId", taskId,
                "data", logEvent
        ));
        log.info("[WS] Pushed nodeLog to task/{} and job/{}", taskId, jobId);
    }

    @Override
    public void onTaskStatusChanged(UUID taskId, UUID jobId, String status, String errorMessage) {
        Map<String, Object> event = Map.of(
                "type", "statusChanged",
                "taskId", taskId,
                "jobId", jobId != null ? jobId : "",
                "status", status,
                "errorMessage", errorMessage != null ? errorMessage : ""
        );
        messagingTemplate.convertAndSend("/topic/task/" + taskId, event);
        if (jobId != null) {
            messagingTemplate.convertAndSend("/topic/job/" + jobId, Map.of(
                    "type", "taskStatusChanged",
                    "taskId", taskId,
                    "status", status
            ));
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
        messagingTemplate.convertAndSend("/topic/job/" + jobId, Map.of(
                "type", "logsCleared",
                "taskId", taskId
        ));
        log.info("[WS] Pushed logsCleared for task/{} and job/{}", taskId, jobId);
    }

    @Override
    public void onScrapeStatusChanged(UUID taskId, UUID jobId, String scrapeStatus) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "scrapeStatusChanged");
        payload.put("taskId", taskId);
        payload.put("jobId", jobId);
        payload.put("scrapeStatus", scrapeStatus);
        payload.put("timestamp", System.currentTimeMillis());

        messagingTemplate.convertAndSend("/topic/task/" + taskId, payload);
        if (jobId != null) messagingTemplate.convertAndSend("/topic/job/" + jobId, payload);
    }
}
