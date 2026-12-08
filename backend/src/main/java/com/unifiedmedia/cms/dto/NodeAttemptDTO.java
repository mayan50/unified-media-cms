package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * NodeAttempt API DTO（DEV-05）— {@code GET /api/pipeline/tasks/{taskId}/node-attempts}。
 * <p>
 * 除 Attempt 持久化字段外，附加重试判定：
 * <ul>
 *   <li>retryable — 该 Attempt 是否满足节点级重试的静态前提；</li>
 *   <li>retryBlockedReason — retryable=false 时的原因说明（前端 tooltip）。</li>
 * </ul>
 * 动态前提（无活跃 Run、上下文可重建等）由 retry 端点执行时再次校验。
 */
@Data
@Builder
public class NodeAttemptDTO {

    private UUID id;
    private UUID runId;
    private UUID taskId;
    private Integer taskAttemptNo;
    private String nodeId;
    private String nodeName;
    private String nodeLabel;
    private Integer nodeAttemptNo;
    private Integer sequenceNo;
    private String triggerType;
    private String status;
    private String scrapeStatus;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Long durationMs;
    private String logOutput;
    private String errorMessage;
    /** PLUGIN-03A：本次尝试的失败策略（REQUIRED / BEST_EFFORT） */
    private String failureMode;
    /** PLUGIN-03A：本次真实执行的尝试序号（1..executionTryLimit） */
    private Integer executionTryNo;
    /** 本节点本轮次配置的总尝试上限（包含首次执行）。 */
    private Integer executionTryLimit;
    private boolean retryable;
    private String retryBlockedReason;
    private LocalDateTime createdAt;

    public static NodeAttemptDTO from(PipelineTaskNodeLog a, boolean retryable, String retryBlockedReason) {
        return NodeAttemptDTO.builder()
                .id(a.getId())
                .runId(a.getRunId())
                .taskId(a.getTaskId())
                .taskAttemptNo(a.getTaskAttemptNo())
                .nodeId(a.getNodeId())
                .nodeName(a.getNodeName())
                .nodeLabel(a.getNodeLabel())
                .nodeAttemptNo(a.getNodeAttemptNo())
                .sequenceNo(a.getSequenceNo())
                .triggerType(a.getTriggerType())
                .status(a.getStatus())
                .scrapeStatus(a.getScrapeStatus())
                .startTime(a.getStartTime())
                .endTime(a.getEndTime())
                .durationMs(a.getDurationMs())
                .logOutput(com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(a.getLogOutput()))
                .errorMessage(com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(a.getErrorMessage()))
                .failureMode(a.getFailureMode())
                .executionTryNo(a.getExecutionTryNo())
                .executionTryLimit(a.getExecutionTryLimit())
                .retryable(retryable)
                .retryBlockedReason(retryBlockedReason)
                .createdAt(a.getCreatedAt())
                .build();
    }
}
