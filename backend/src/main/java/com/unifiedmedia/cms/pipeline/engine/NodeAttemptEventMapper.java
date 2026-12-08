package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.pipeline.payload.NodeAttemptEvent;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * {@link PipelineTaskNodeLog} 实体 → {@link NodeAttemptEvent}（SPI 载荷）的唯一共享映射器
 * （DEV-06B.2）。
 * <p>
 * 仅供历史节点记录取消收敛时构造事件。新固定流程不产生节点记录。
 * 本类只做实体 → SPI payload 转换：不访问数据库、不发布事件、无状态。
 * <p>
 * ★ 陈旧实体防线（DEV-06B.1A 语义）：JPQL 批量更新绕过一级缓存，禁止把"更新前"
 * 实体当"更新后"状态发送。取消路径使用
 * {@link #toEvent(PipelineTaskNodeLog, UUID, String, LocalDateTime, Long)}，
 * 以<b>已知条件更新结果</b>（status/endTime/durationMs）构造不可变事件，
 * 而非信任持久化上下文中的实体状态。
 */
public final class NodeAttemptEventMapper {

    private NodeAttemptEventMapper() {
    }

    /**
     * 实体当前状态 → 事件（18 字段完整；LEGACY runId 可能为 null，不伪造）。
     * 适用于：实体状态与数据库行一致的场景（如正常节点 finished 事件）。
     */
    public static NodeAttemptEvent toEvent(PipelineTaskNodeLog a, UUID jobId) {
        return toEvent(a, jobId, a.getStatus(), a.getEndTime(), a.getDurationMs());
    }

    /**
     * 实体 + 已知更新结果覆盖 → 事件（DEV-06B.2 取消路径专用）。
     * <ul>
     *   <li>status/endTime/durationMs 用条件更新实际写入数据库的值覆盖
     *       （而非更新前实体上的旧值）；</li>
     *   <li>startTime/errorMessage/logOutput/scrapeStatus 按数据库
     *       {@code COALESCE(:x, 原值)} 语义保留实体原值（取消不写错误、不清日志）；</li>
     *   <li>started 与 finished 使用同一 attemptId（主键不变）。</li>
     * </ul>
     */
    public static NodeAttemptEvent toEvent(PipelineTaskNodeLog a, UUID jobId,
                                           String statusOverride, LocalDateTime endTimeOverride,
                                           Long durationMsOverride) {
        return new NodeAttemptEvent(
                a.getId(), a.getRunId(), a.getTaskId(), jobId,
                a.getTaskAttemptNo(), a.getNodeId(), a.getNodeName(), a.getNodeLabel(),
                a.getNodeAttemptNo(), a.getSequenceNo(), a.getTriggerType(),
                statusOverride != null ? statusOverride : a.getStatus(),
                a.getStartTime() != null ? a.getStartTime().toString() : null,
                endTimeOverride != null ? endTimeOverride.toString()
                        : (a.getEndTime() != null ? a.getEndTime().toString() : null),
                durationMsOverride != null ? durationMsOverride : a.getDurationMs(),
                a.getErrorMessage(),
                a.getScrapeStatus(),
                a.getLogOutput(),
                a.getFailureMode(),
                a.getExecutionTryNo(),
                a.getExecutionTryLimit());
    }
}
