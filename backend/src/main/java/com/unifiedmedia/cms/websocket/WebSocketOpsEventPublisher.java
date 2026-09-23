package com.unifiedmedia.cms.websocket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * 运维事件 WS 推送器。
 * 复用现有 STOMP 架构，向 /topic/ops/jobs 和 /topic/storage/stats 推送事件。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketOpsEventPublisher {

    private final SimpMessagingTemplate messagingTemplate;

    /**
     * 运维 Job 状态变更推送。
     */
    public void onJobStatusChanged(UUID jobId, String status) {
        messagingTemplate.convertAndSend("/topic/ops/jobs", Map.of(
                "type", "jobStatusChanged",
                "jobId", jobId.toString(),
                "status", status
        ));
        log.debug("[WS-Ops] Pushed jobStatusChanged: job={}, status={}", jobId, status);
    }

    /**
     * 运维 Task 完成推送（触发容量变化推送）。
     */
    public void onTaskCompleted(UUID jobId, UUID taskId) {
        messagingTemplate.convertAndSend("/topic/ops/jobs", Map.of(
                "type", "taskCompleted",
                "jobId", jobId.toString(),
                "taskId", taskId.toString()
        ));
        // 同时推送存储容量变化
        messagingTemplate.convertAndSend("/topic/storage/stats", Map.of(
                "type", "storageStatChanged",
                "reason", "migration_task_completed",
                "taskId", taskId.toString()
        ));
        log.debug("[WS-Ops] Pushed taskCompleted: job={}, task={}", jobId, taskId);
    }

    /**
     * 推送存储容量数据。
     */
    public void pushStorageStats(java.util.List<Map<String, Object>> stats) {
        messagingTemplate.convertAndSend("/topic/storage/stats", Map.of(
                "type", "storageStatsRefreshed",
                "data", stats
        ));
    }
}
