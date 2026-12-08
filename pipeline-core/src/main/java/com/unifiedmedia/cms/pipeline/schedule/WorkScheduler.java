package com.unifiedmedia.cms.pipeline.schedule;

import java.util.concurrent.CompletableFuture;

/**
 * 二段：通用读取／处理／写入三队列调度 SPI。
 *
 * <p>分工边界（沿现有模块设计，调度器不依赖具体实现）：
 * <ul>
 *   <li><b>本接口的使用方（具体业务或插件）</b>决定一件工作分哪些步骤、
 *       如何读取与处理、下一步是什么——即构造 {@link WorkRequest} 序列，
 *       在执行闭包里携带输入引用，在完成回调里提交后续工作；</li>
 *   <li><b>调度器</b>只认工作类别、资源键与暂存字节，负责选取可执行工作、
 *       并发额度、阶段交接的时机与整体取消配合——不按图书、视频、文件后缀、
 *       插件 ID 或具体实现类做任何分支。三类工作可以跳过或重复
 *       （如视频探测只需读→写，重解码才安排处理工作）。</li>
 * </ul>
 *
 * <p>取消配合：调度器不自行感知 Run 级取消语义；执行闭包内部沿用既有
 * 取消检查点（开工先查取消），排空中的工作在真正执行时自然收敛。
 */
public interface WorkScheduler {

    /** 逻辑队列类别：读取、处理、写入。 */
    enum Category { READ, PROCESS, WRITE }

    /**
     * 提交一件工作：入队不阻塞；立即返回按件完成的 future。
     * 空位（队列、线程池、资源额度、暂存预算）不足时该件留在队列，
     * 其他可运行工作先走。
     *
     * <p>单件暂存需求超过总预算（{@link #exceedsStagingBudget(long)}）的读取件
     * 永不排队：立即以 {@link StagingBudgetExceededException} 完成future，
     * 由调用方给出明确任务结果。
     */
    <R> CompletableFuture<R> submit(WorkRequest<R> work);

    /**
     * 单件暂存需求是否超过总预算。超限件即使等到队列空闲也永不可能被准入，
     * 调用方须在建行后给出明确任务结果（如 FAILED），不得排队等待。
     */
    boolean exceedsStagingBudget(long bytes);

    /**
     * 暂存总预算（FIX-01 复核五轮组4）：固化输入的受限整件下载上限——
     * 适配器据此在写入前拒绝超限远端件（{@code downloadExclusive} 的
     * {@code maxBytes}）。无预算概念的实现返回 {@link Long#MAX_VALUE}。
     */
    default long stagingBudgetBytes() { return Long.MAX_VALUE; }

    /**
     * 大小未知的输入按实际读取量核验计入（原子：超预算返回 false 且不计入）。
     * 返回 false 时调用方须收口该件并释放已读取的输入副本。
     */
    boolean tryAccountStaging(long bytes);

    /**
     * 归还已计入的暂存字节——按文件粒度：预读前随读取件准入计入，
     * 跨读、处理、写交接持续占用，文件最后一个使用者释放后再调用。
     */
    void releaseStaging(long bytes);

    /**
     * 按组取消尚未开工的排队件：future 以 {@link ScheduledWorkAbortedException}
     * 完成，调用方将其收敛为自身的取消终态；已在执行的件不受影响
     * （它们沿用闭包内的取消检查点收口）。返回本次移除的件数。
     */
    int cancelPending(Object group);
}
