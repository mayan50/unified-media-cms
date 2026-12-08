package com.unifiedmedia.cms.pipeline.run;

/**
 * 终态运行内"从未开始"任务的显式结束被拒绝 —— 领域异常，HTTP 映射为 409。
 * <p>
 * 典型触发：所属 Run 仍在排队/执行/取消中（应走 Run 取消能力）、
 * Run 处于待裁决（应走裁决取消）、目标 Task 正在执行（活动执行保护）。
 * 抛出时机在锁内、任何副作用之前 —— 事务回滚不产生状态变化。
 */
public class TaskTerminationRejectedException extends RuntimeException {
    public TaskTerminationRejectedException(String message) { super(message); }
}
