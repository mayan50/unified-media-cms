package com.unifiedmedia.cms.pipeline.run;

/**
 * Run 取消请求被拒绝（DEV-06B.1）— 领域异常，HTTP 状态码映射推迟到
 * 取消接口阶段（DEV-06B.2）：本异常 → 409，Run 不存在 → 404。
 * <p>
 * 典型触发：Run 已处于 SUCCESS / FAILED / SKIPPED / PENDING_ARBITRATION 等终态。
 * 抛出时机在锁内、任何副作用之前 —— 事务回滚不产生任何状态变化。
 */
public class RunCancellationRejectedException extends RuntimeException {
    public RunCancellationRejectedException(String message) { super(message); }
}
