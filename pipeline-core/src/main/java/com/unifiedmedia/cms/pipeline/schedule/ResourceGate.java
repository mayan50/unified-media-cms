package com.unifiedmedia.cms.pipeline.schedule;

/**
 * 资源额度核对：调度器在把工作提交给线程池<b>之前</b>逐键核对。
 *
 * <p>取不到额度的工作留在队列中，让其他可运行工作先走——等同一 115 账号
 * 写锁、等账号冷却、等重 OCR 额度都属于此类。额度是即取即还的计数语义：
 * 执行结束必须 release，任何等待都发生在队列而非线程上。
 * 具体业务保留自己的串行与间隔（如 115 既有账号串行写入、请求间隔与冷却），
 * 本接口只决定“现在能不能开工”。
 */
public interface ResourceGate {

    /** 该闸门负责的资源键前缀归属（如 {@code "115:"}、{@code "scrape:"}、{@code "ocr:"}）。 */
    boolean supports(String resource);

    /** 立即尝试取额度：成功返回 true（执行结束后调度器必调 release）；
     *  取不到返回 false，该工作留在队列稍后重试。 */
    boolean acquire(String resource);

    /** 归还额度。 */
    void release(String resource);

    /**
     * 锁外键解析（FIX-01 三段）：把调用方声明的资源键（如 {@code "storage-write:<节点>"}
     * 绑定到实际计量的稳定身份键（如共享 115 账号的两节点归并为同一键）。
     * 调度器在持锁解析阶段之外调用，可能含数据库／注册表查询；
     * 返回的键即 acquire／release 的计量键。默认原样返回。
     */

    default String normalize(String resource) { return resource; }

    /** 唤醒定时器：把重扫描任务推迟 {@code delayMillis} 后执行（调度器自带，随调度器关闭）。 */
    @FunctionalInterface
    interface WakeTimer {
        void schedule(Runnable recheck, long delayMillis);
    }

    /**
     * 冷却唤醒挂钩（FIX-01 复核二轮）：调度器构造时向闸门登记「额度状态可能
     * 自行解除」的重扫描入口与定时器。 {@code acquire} 因<b>可自行解除</b>的
     * 条件（如提供方限频冷却）返回 false 时，闸门应按解除时刻安排一次重扫描——
     * 否则冷却结束后，排队件只能等下一次无关提交或归还才能开工（复核反例：
     * 冷却中的写入件在冷却解除后无新提交则永挂队列）。持闸门锁的 acquire 内
     * 只许安排定时（零网络 IO）；被同键他人归还触发的重扫描不需要定时。
     * 默认无实现（无自行解除条件的闸门无需参与）。
     */
    default void attachWake(Runnable recheck, WakeTimer timer) {}
}
