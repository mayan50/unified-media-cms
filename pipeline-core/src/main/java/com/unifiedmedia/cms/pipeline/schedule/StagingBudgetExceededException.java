package com.unifiedmedia.cms.pipeline.schedule;

/**
 * 单件暂存需求超过调度器总预算：该件永不可能等到额度，不入队等待。
 * 调用方须在建行后给出明确任务结果（如 FAILED＋可操作提示），并让
 * 其余可执行文件继续。
 */
public class StagingBudgetExceededException extends RuntimeException {
    private final long requestedBytes;
    private final long budgetBytes;

    public StagingBudgetExceededException(long requestedBytes, long budgetBytes) {
        super("文件暂存需求 " + requestedBytes + " 字节超过总预算 " + budgetBytes + " 字节，该件不排队等待");
        this.requestedBytes = requestedBytes;
        this.budgetBytes = budgetBytes;
    }

    public long requestedBytes() { return requestedBytes; }
    public long budgetBytes() { return budgetBytes; }
}
