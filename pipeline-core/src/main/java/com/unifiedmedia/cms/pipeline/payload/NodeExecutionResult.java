package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;

import java.util.List;

/**
 * 单节点执行结果 — PipelineEngine 每个节点执行后产出，FileTaskExecutor 批量落库。
 * <p>
 * DEV-05：新增 {@code nodeId}（DAG 图节点实例 ID），用于区分同一 DAG 中
 * 多个同类型节点；由 Orchestrator 从 {@code PlannedNode.nodeId()} 直接贯穿，
 * 不通过 nodeName 反查。
 *
 * @param nodeId      图节点实例 ID（可能为 null：旧调用路径未提供）
 * @param nodeName    节点类型/注册名
 */
public record NodeExecutionResult(
    String nodeId,
    String nodeName,
    String nodeLabel,
    String status,
    long durationMs,
    List<String> logs,
    String errorMessage,
    ScrapeStatus scrapeStatus,
    /** 节点真实开始时间（epoch millis），用于日志按执行顺序排序 */
    long startEpochMs,
    /** PLUGIN-03A.1 P0：attempt-only 终结（本 Attempt=FAILED 但不推进 Task：中间失败可重试 / BEST_EFFORT 最终失败） */
    boolean attemptOnly
) {
    /** PLUGIN-03A.1 P0 兼容构造：attemptOnly=false（既有调用方语义不变）。 */
    public NodeExecutionResult(String nodeId, String nodeName, String nodeLabel, String status,
                               long durationMs, List<String> logs, String errorMessage,
                               ScrapeStatus scrapeStatus, long startEpochMs) {
        this(nodeId, nodeName, nodeLabel, status, durationMs, logs, errorMessage,
                scrapeStatus, startEpochMs, false);
    }

    /** 兼容构造：无 nodeId（旧调用路径） */
    public NodeExecutionResult(String nodeName, String nodeLabel, String status,
                               long durationMs, List<String> logs, String errorMessage) {
        this(null, nodeName, nodeLabel, status, durationMs, logs, errorMessage, null, System.currentTimeMillis());
    }

    /** 兼容构造：无 nodeId、带 scrapeStatus（旧调用路径） */
    public NodeExecutionResult(String nodeName, String nodeLabel, String status,
                               long durationMs, List<String> logs, String errorMessage,
                               ScrapeStatus scrapeStatus) {
        this(null, nodeName, nodeLabel, status, durationMs, logs, errorMessage, scrapeStatus, System.currentTimeMillis());
    }
}
