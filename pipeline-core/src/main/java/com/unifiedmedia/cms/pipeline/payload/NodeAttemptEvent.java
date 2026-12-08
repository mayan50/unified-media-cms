package com.unifiedmedia.cms.pipeline.payload;

import java.util.UUID;

/**
 * NodeAttempt 生命周期事件载体（DEV-05）— 从引擎抛给 PipelineEventListener，
 * 完全与 JPA Entity 解耦。
 * <p>
 * 一个 Attempt 先广播 started（status=RUNNING），结束后广播 finished（终态），
 * 两次事件携带相同的 {@code attemptId}，前端据此更新同一条记录而不是重复追加。
 *
 * @param attemptId     Attempt 主键（pipeline_task_node_logs.id）
 * @param runId         执行归属 Run；LEGACY 历史可能为 null（不伪造）
 * @param taskId        Task 主键
 * @param jobId         Job 主键（兼容保留）
 * @param taskAttemptNo Task 执行轮次（第几次 retry/resume/node retry）
 * @param nodeId        DAG 图节点实例 ID（PreCheck 为合成 ID __precheck__）
 * @param nodeName      节点类型名
 * @param nodeLabel     节点展示名
 * @param nodeAttemptNo 同一 Task、同一 nodeId 的第几次尝试
 * @param sequenceNo    轮次内稳定顺序（从 1 开始）
 * @param triggerType   INITIAL / TASK_RETRY / RESUME / NODE_RETRY / LEGACY
 * @param status        RUNNING / SUCCESS / WARN / FAILED / SKIPPED / PENDING_ARBITRATION
 * @param startTime     开始时间（ISO 字符串，可为 null）
 * @param endTime       结束时间（ISO 字符串，可为 null）
 * @param durationMs    耗时毫秒（可为 null）
 * @param errorMessage  错误摘要（可为 null）
 * @param scrapeStatus  刮削状态（DEV-05.1：WS 载荷完整性，可为 null）
 * @param logOutput     节点日志全文（DEV-05.1：WS 载荷完整性，可为 null）
 * @param failureMode   PLUGIN-03A：本次尝试的失败策略（REQUIRED / BEST_EFFORT）
 * @param executionTryNo    PLUGIN-03A：本次真实执行的尝试序号（1..executionTryLimit）
 * @param executionTryLimit 本节点本轮次配置的总尝试上限（包含首次执行）
 */
public record NodeAttemptEvent(
    UUID attemptId,
    UUID runId,
    UUID taskId,
    UUID jobId,
    Integer taskAttemptNo,
    String nodeId,
    String nodeName,
    String nodeLabel,
    Integer nodeAttemptNo,
    Integer sequenceNo,
    String triggerType,
    String status,
    String startTime,
    String endTime,
    Long durationMs,
    String errorMessage,
    String scrapeStatus,
    String logOutput,
    String failureMode,
    Integer executionTryNo,
    Integer executionTryLimit
) {
    /** PLUGIN-03A 前兼容构造：policy 字段取缺省（REQUIRED / 1 / 1）。 */
    public NodeAttemptEvent(UUID attemptId, UUID runId, UUID taskId, UUID jobId,
                            Integer taskAttemptNo, String nodeId, String nodeName, String nodeLabel,
                            Integer nodeAttemptNo, Integer sequenceNo, String triggerType,
                            String status, String startTime, String endTime, Long durationMs,
                            String errorMessage, String scrapeStatus, String logOutput) {
        this(attemptId, runId, taskId, jobId, taskAttemptNo, nodeId, nodeName, nodeLabel,
                nodeAttemptNo, sequenceNo, triggerType, status, startTime, endTime, durationMs,
                errorMessage, scrapeStatus, logOutput, "REQUIRED", 1, 1);
    }
}
