package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent;
import com.unifiedmedia.cms.pipeline.payload.NodeLogEvent;

import java.util.UUID;

/**
 * 管线事件监听器 — 引擎在关键节点遍历所有实现，推送状态变更和日志追加。
 * 实现类（如 WebSocket 推送）放在外围基础设施包中，核心引擎不依赖任何通信协议。
 */
public interface PipelineEventListener {

    void onNodeLogCreated(UUID taskId, UUID jobId, NodeLogEvent logEvent);

    void onTaskStatusChanged(UUID taskId, UUID jobId, String status, String errorMessage);

    void onJobStatusChanged(UUID jobId, String status);

    /** 领域事件：任务的历史日志在数据库中被清空 */
    default void onNodeLogsCleared(UUID taskId, UUID jobId) {}

    /**
     * 领域事件：Run 状态变化（DEV-03）。
     * default 方法保证现有实现（插件/测试桩）无需修改。
     */
    default void onRunStatusChanged(UUID runId, UUID jobId, String status, String errorMessage) {}

    /** 刮削数据状态变更（NO_DATA / SINGLE_RESULT / MULTI_RESULT / ARBITRATION_RESOLVED） */
    default void onScrapeStatusChanged(UUID taskId, UUID jobId, String scrapeStatus) {}

    /**
     * 节点 Attempt 开始（DEV-05）：Attempt 已以 RUNNING 状态落库。
     * default 方法保证现有实现（插件/测试桩）无需修改。
     */
    default void onNodeAttemptStarted(NodeAttemptEvent event) {}

    /**
     * 节点 Attempt 结束（DEV-05）：同一条 Attempt（相同 attemptId）已更新为终态。
     * 与 {@link #onNodeAttemptStarted} 携带相同字段，前端按 attemptId 合并而非重复追加。
     */
    default void onNodeAttemptFinished(NodeAttemptEvent event) {}
}
