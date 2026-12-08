package com.unifiedmedia.cms.pipeline.schedule;

/**
 * 排队件在开工前被按组取消（{@code WorkScheduler#cancelPending}）：
 * 执行闭包从未运行。调用方将其按自身取消语义收敛终态（如 CANCELLED），
 * 不需要也不得执行任何新的业务调用。
 */
public class ScheduledWorkAbortedException extends RuntimeException {
    public ScheduledWorkAbortedException() { super("排队件在开工前被按组取消"); }
}
