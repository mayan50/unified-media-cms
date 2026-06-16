package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;

import java.util.List;

/**
 * 单节点执行结果 — PipelineEngine 每个节点执行后产出，FileTaskExecutor 批量落库。
 */
public record NodeExecutionResult(
    String nodeName,
    String nodeLabel,
    String status,
    long durationMs,
    List<String> logs,
    String errorMessage,
    ScrapeStatus scrapeStatus,
    /** 节点真实开始时间（epoch millis），用于日志按执行顺序排序 */
    long startEpochMs
) {
    public NodeExecutionResult(String nodeName, String nodeLabel, String status,
                               long durationMs, List<String> logs, String errorMessage) {
        this(nodeName, nodeLabel, status, durationMs, logs, errorMessage, null, System.currentTimeMillis());
    }

    public NodeExecutionResult(String nodeName, String nodeLabel, String status,
                               long durationMs, List<String> logs, String errorMessage,
                               ScrapeStatus scrapeStatus) {
        this(nodeName, nodeLabel, status, durationMs, logs, errorMessage, scrapeStatus, System.currentTimeMillis());
    }
}