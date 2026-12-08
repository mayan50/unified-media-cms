package com.unifiedmedia.cms.dto;

/**
 * 节点级重试成功响应（DEV-05.1 七）— 稳定 DTO，替代手工 Map&lt;String,Object&gt;。
 * 字段名与序列化后的 JSON 保持一致，前端契约固定不变。
 */
public record NodeRetryResponse(
        java.util.UUID taskId,
        java.util.UUID attemptId,
        java.util.UUID runId,
        int taskAttemptNo,
        String status
) {
    public static NodeRetryResponse retrying(java.util.UUID taskId, java.util.UUID attemptId,
                                             java.util.UUID runId, int taskAttemptNo) {
        return new NodeRetryResponse(taskId, attemptId, runId, taskAttemptNo, "RETRYING");
    }
}
