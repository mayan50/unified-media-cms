package com.unifiedmedia.cms.pipeline.schedule;

/**
 * 调度器已关闭（服务停机）或线程池拒绝提交：该件未开工。
 * 调用方须把已领取的任务收敛为明确终态（已保存成果保留），不得留 RUNNING。
 */
public class SchedulerClosedException extends RuntimeException {
    public SchedulerClosedException() { super("任务调度已关闭（服务停机或线程池拒绝），该件未开工"); }
    public SchedulerClosedException(String message) { super(message); }
}
