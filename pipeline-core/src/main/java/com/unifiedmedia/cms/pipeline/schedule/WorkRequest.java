package com.unifiedmedia.cms.pipeline.schedule;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * 一件可调度工作。执行闭包携带任务身份、所需资源与输入引用；
 * 闭包返回值即完成结果（阶段交接的受管文件、哈希与资料由闭包结果自带）。
 *
 * @param group       取消组（通常为 Run）：{@code WorkScheduler#cancelPending} 按组
 *                    移除尚未开工的排队件；组内各阶段共用同一组身份
 * @param taskId      任务身份（归属、日志定位与取消核对）
 * @param category    工作类别（读取／处理／写入三队列之一）
 * @param resources   所需资源逻辑名（账号、目标节点、重 OCR 额度等），
 *                    由 {@link ResourceGate} 逐键核对额度；空集表示无外部额度
 * @param stagedBytes 读取件在准入时预留的暂存字节：按文件粒度跨交接持续计入，
 *                    由文件最后一个使用者经 {@code WorkScheduler#releaseStaging} 归还；
 *                    处理/写入件传 0（额度已由读取件持有）
 * @param execution   执行本体（开工先查取消，结果即完成结果）
 */
public record WorkRequest<R>(
        UUID group,
        UUID taskId,
        WorkScheduler.Category category,
        Set<String> resources,
        long stagedBytes,
        Callable<R> execution) {

    public WorkRequest {
        resources = resources == null ? Set.of() : Set.copyOf(resources);
        if (group == null) group = taskId;
        if (stagedBytes < 0) throw new IllegalArgumentException("暂存字节不能为负");
        if (execution == null) throw new IllegalArgumentException("缺少执行本体");
    }

    public WorkRequest(UUID taskId, WorkScheduler.Category category, Callable<R> execution) {
        this(null, taskId, category, Set.of(), 0L, execution);
    }

    public WorkRequest(UUID taskId, WorkScheduler.Category category, Set<String> resources,
            long stagedBytes, Callable<R> execution) {
        this(null, taskId, category, resources, stagedBytes, execution);
    }
}
