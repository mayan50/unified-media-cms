package com.unifiedmedia.cms.websocket;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent;
import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * DEV-04.1 — WebSocket 事件契约测试：
 * 发往 /topic/job/{jobId} 的 Task 相关事件（nodeLog / taskStatusChanged /
 * logsCleared / scrapeStatusChanged）必须携带正确的 runId（Task 有归属时）；
 * LEGACY Task（无 Run 归属）不写入 runId 字段。
 */
@ExtendWith(MockitoExtension.class)
class WebSocketPipelineEventPublisherTest {

    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private PipelineTaskRepository taskRepository;

    private WebSocketPipelineEventPublisher publisher;

    private final UUID taskId = UUID.randomUUID();
    private final UUID jobId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

    /** 记录所有 (destination, payload) 发送 */
    private final List<Map.Entry<String, Map<String, Object>>> sent = new ArrayList<>();

    @BeforeEach
    void setUp() {
        publisher = new WebSocketPipelineEventPublisher(messagingTemplate, taskRepository);
        lenient().doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) inv.getArgument(1);
            String destination = inv.getArgument(0, String.class);
            sent.add(new AbstractMap.SimpleEntry<>(destination, payload));
            return null;
        }).when(messagingTemplate).convertAndSend(any(String.class), any(Object.class));
        lenient().when(taskRepository.findById(taskId)).thenReturn(Optional.of(
                PipelineTask.builder().id(taskId).jobId(jobId).runId(runId).build()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jobPayload(String type) {
        return sent.stream()
                .filter(e -> e.getKey().equals("/topic/job/" + jobId))
                .map(Map.Entry::getValue)
                .filter(p -> type.equals(p.get("type")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "未找到 destination=/topic/job/" + jobId + " type=" + type + " 的事件"));
    }

    private NodeAttemptEvent attemptEvent(String status, String endTime, Long durationMs,
                                          String errorMessage, String scrapeStatus, String logOutput) {
        return new NodeAttemptEvent(
                UUID.randomUUID(), runId, taskId, jobId, 2,
                "node-a", "ArchiveNode", "归档写入", 3, 4,
                "NODE_RETRY", status, "2026-09-09T01:00:00", endTime,
                durationMs, errorMessage, scrapeStatus, logOutput);
    }

    @Test
    @DisplayName("nodeLog 的 Job 事件携带 type/taskId/jobId/runId 完整字段")
    void nodeLogJobEventHasRunId() {
        NodeLogEvent logEvent = new NodeLogEvent(
                taskId, jobId, UUID.randomUUID(), "N", "L", "SUCCESS",
                null, null, 0L, "log", null);
        publisher.onNodeLogCreated(taskId, jobId, logEvent);

        Map<String, Object> payload = jobPayload("nodeLog");
        assertThat(payload.get("type")).isEqualTo("nodeLog");
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
    }

    @Test
    @DisplayName("taskStatusChanged 的 Job 事件携带 type/taskId/jobId/runId 完整字段")
    void taskStatusChangedJobEventHasRunId() {
        publisher.onTaskStatusChanged(taskId, jobId, "RUNNING", null);

        Map<String, Object> payload = jobPayload("taskStatusChanged");
        assertThat(payload.get("type")).isEqualTo("taskStatusChanged");
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("status")).isEqualTo("RUNNING");
    }

    @Test
    @DisplayName("logsCleared 的 Job 事件携带 type/taskId/jobId/runId 完整字段")
    void logsClearedJobEventHasRunId() {
        publisher.onNodeLogsCleared(taskId, jobId);

        Map<String, Object> payload = jobPayload("logsCleared");
        assertThat(payload.get("type")).isEqualTo("logsCleared");
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
    }

    @Test
    @DisplayName("scrapeStatusChanged 的 Job 事件携带 type/taskId/jobId/runId 完整字段")
    void scrapeStatusChangedJobEventHasRunId() {
        publisher.onScrapeStatusChanged(taskId, jobId, "ARBITRATION_RESOLVED");

        Map<String, Object> payload = jobPayload("scrapeStatusChanged");
        assertThat(payload.get("type")).isEqualTo("scrapeStatusChanged");
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
        assertThat(payload.get("scrapeStatus")).isEqualTo("ARBITRATION_RESOLVED");
    }

    @Test
    @DisplayName("Task 无 Run 归属（LEGACY）时不写入 runId 字段，事件仍正常发送")
    void legacyTaskOmitsRunId() {
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(
                PipelineTask.builder().id(taskId).jobId(jobId).runId(null).build()));

        publisher.onTaskStatusChanged(taskId, jobId, "FAILED", "x");

        Map<String, Object> payload = jobPayload("taskStatusChanged");
        assertThat(payload).doesNotContainKey("runId");
        assertThat(payload.get("type")).isEqualTo("taskStatusChanged");
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
    }

    @Test
    @DisplayName("nodeAttemptStarted 的 Task/Job 事件携带可原地插入的完整身份与轮次字段")
    void nodeAttemptStartedPayloadIsComplete() {
        NodeAttemptEvent event = attemptEvent("RUNNING", null, null, null, null, null);

        publisher.onNodeAttemptStarted(event);

        Map<String, Object> payload = jobPayload("nodeAttemptStarted");
        assertThat(payload).containsEntry("attemptId", event.attemptId())
                .containsEntry("runId", runId)
                .containsEntry("taskId", taskId)
                .containsEntry("jobId", jobId)
                .containsEntry("taskAttemptNo", 2)
                .containsEntry("nodeId", "node-a")
                .containsEntry("nodeName", "ArchiveNode")
                .containsEntry("nodeLabel", "归档写入")
                .containsEntry("nodeAttemptNo", 3)
                .containsEntry("sequenceNo", 4)
                .containsEntry("triggerType", "NODE_RETRY")
                .containsEntry("status", "RUNNING")
                .containsKey("timestamp");
        assertThat(sent.stream().filter(e -> e.getKey().equals("/topic/task/" + taskId))).hasSize(1);
    }

    @Test
    @DisplayName("nodeAttemptFinished 携带终态、日志和刮削状态，可由前端按 attemptId 原地合并")
    void nodeAttemptFinishedPayloadIsComplete() {
        NodeAttemptEvent event = attemptEvent(
                "FAILED", "2026-09-09T01:00:05", 5_000L,
                "节点失败", "FAILED", "完整节点日志");

        publisher.onNodeAttemptFinished(event);

        Map<String, Object> payload = jobPayload("nodeAttemptFinished");
        assertThat(payload).containsEntry("attemptId", event.attemptId())
                .containsEntry("status", "FAILED")
                .containsEntry("endTime", "2026-09-09T01:00:05")
                .containsEntry("durationMs", 5_000L)
                .containsEntry("errorMessage", "节点失败")
                .containsEntry("scrapeStatus", "FAILED")
                .containsEntry("logOutput", "完整节点日志");
    }

    // ==================== DEV-06B.2 — 取消事件契约 ====================

    @Test
    @DisplayName("取消：Task CANCELLED 事件携带 taskId/jobId/runId/status，errorMessage 不发送（取消≠失败）")
    void taskCancelledEventCarriesIdentityFields() {
        publisher.onTaskStatusChanged(taskId, jobId, "CANCELLED", null);

        Map<String, Object> payload = jobPayload("taskStatusChanged");
        assertThat(payload.get("type")).isEqualTo("taskStatusChanged");
        assertThat(payload.get("taskId")).isEqualTo(taskId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("status")).isEqualTo("CANCELLED");
        assertThat(payload).doesNotContainKey("errorMessage");
    }

    @Test
    @DisplayName("取消：Attempt CANCELLED 事件同时发往 /topic/task/{taskId} 与 /topic/job/{jobId}")
    void attemptCancelledEventSentToBothTopics() {
        NodeAttemptEvent event = attemptEvent(
                "CANCELLED", "2026-09-09T01:00:05", 5_000L, null, "SUCCESS", "部分日志");

        publisher.onNodeAttemptFinished(event);

        List<Map<String, Object>> taskTopicPayloads = sent.stream()
                .filter(e -> e.getKey().equals("/topic/task/" + taskId))
                .map(Map.Entry::getValue)
                .toList();
        Map<String, Object> taskPayload = jobPayload("nodeAttemptFinished");
        assertThat(taskPayload.get("status")).isEqualTo("CANCELLED");
        assertThat(taskTopicPayloads).hasSize(1);
        assertThat(taskTopicPayloads.get(0)).isEqualTo(taskPayload); // 两个 topic 载荷完全一致
    }

    @Test
    @DisplayName("取消：Attempt CANCELLED 事件两个 topic 的载荷字段完全一致且身份字段完整")
    void attemptCancelledPayloadIdenticalAcrossTopics() {
        NodeAttemptEvent event = attemptEvent(
                "CANCELLED", "2026-09-09T01:00:05", 5_000L, null, "SUCCESS", "部分日志");

        publisher.onNodeAttemptFinished(event);

        List<Map<String, Object>> bothTopics = sent.stream()
                .filter(e -> e.getKey().equals("/topic/task/" + taskId)
                        || e.getKey().equals("/topic/job/" + jobId))
                .map(Map.Entry::getValue)
                .toList();
        assertThat(bothTopics).hasSize(2);
        assertThat(bothTopics.get(0)).isEqualTo(bothTopics.get(1));
        assertThat(bothTopics.get(0)).containsEntry("attemptId", event.attemptId())
                .containsEntry("runId", runId)
                .containsEntry("taskId", taskId)
                .containsEntry("jobId", jobId)
                .containsEntry("status", "CANCELLED")
                .containsEntry("endTime", "2026-09-09T01:00:05")
                .containsEntry("durationMs", 5_000L)
                .containsEntry("scrapeStatus", "SUCCESS")
                .containsEntry("logOutput", "部分日志");
        // errorMessage 为 null（取消不写错误）→ 不写入该字段
        assertThat(bothTopics.get(0)).doesNotContainKey("errorMessage");
    }

    @Test
    @DisplayName("取消：runStatusChanged(CANCELLED) 发往 /topic/run/{runId} 与 /topic/job/{jobId}，errorMessage 为空串非错误文本")
    void runCancelledEventCarriesStatus() {
        publisher.onRunStatusChanged(runId, jobId, "CANCELLED", null);

        Map<String, Object> payload = jobPayload("runStatusChanged");
        assertThat(payload.get("runId")).isEqualTo(runId);
        assertThat(payload.get("jobId")).isEqualTo(jobId);
        assertThat(payload.get("status")).isEqualTo("CANCELLED");
        assertThat(payload.get("errorMessage")).isEqualTo("");
        assertThat(sent.stream().anyMatch(e -> e.getKey().equals("/topic/run/" + runId))).isTrue();
        assertThat(sent.stream().anyMatch(e -> e.getKey().equals("/topic/pipeline"))).isTrue();
    }

    @Test
    @DisplayName("取消：runStatusChanged(CANCELLING) 只发 Run 转换中状态（Task/Attempt 未动）")
    void runCancellingEventCarriesStatus() {
        publisher.onRunStatusChanged(runId, jobId, "CANCELLING", null);

        Map<String, Object> payload = jobPayload("runStatusChanged");
        assertThat(payload.get("status")).isEqualTo("CANCELLING");
        assertThat(sent.stream().filter(e -> e.getKey().equals("/topic/run/" + runId))).hasSize(1);
    }

    @Test
    @DisplayName("取消：LEGACY Attempt（runId=null）不伪造 runId 字段，事件仍发往两个 topic")
    void legacyAttemptCancelledOmitsRunId() {
        NodeAttemptEvent event = new NodeAttemptEvent(
                UUID.randomUUID(), null, taskId, jobId, 2,
                "node-a", "ArchiveNode", "归档写入", 3, 4,
                "NODE_RETRY", "CANCELLED", "2026-09-09T01:00:00", "2026-09-09T01:00:05",
                5_000L, null, null, null);

        publisher.onNodeAttemptFinished(event);

        Map<String, Object> payload = jobPayload("nodeAttemptFinished");
        assertThat(payload).doesNotContainKey("runId");
        assertThat(payload.get("status")).isEqualTo("CANCELLED");
        assertThat(sent.stream().filter(e -> e.getKey().equals("/topic/task/" + taskId))).hasSize(1);
    }
}
