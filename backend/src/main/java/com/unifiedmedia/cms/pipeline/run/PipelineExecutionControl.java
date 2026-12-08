package com.unifiedmedia.cms.pipeline.run;

/**
 * 保存操作的协作式取消检查点。
 * <p>
 * 保存层不直接依赖数据库；固定流程通过发布批次注入执行权与取消检查。
 * 无运行归属的独立保存调用可使用 {@link #none()}。
 * <p>
 * 契约：
 * <ul>
 *   <li>{@link #checkpoint()} 只允许在阶段边界调用（不在文件读取/IO 循环内部轮询）；</li>
 *   <li>取消已请求时抛出 {@link PipelineCancellationException}（协作式退出，
 *       不是错误 —— 捕获方不得转换为 FAILED，不得写入 errorMessage）；</li>
 *   <li>不引入任何内存取消标志 / ThreadLocal / 线程中断 —— 权威事实源始终是数据库。</li>
 * </ul>
 */
@FunctionalInterface
public interface PipelineExecutionControl {

    /**
     * 安全检查点：Run 已请求取消（CANCELLING / CANCELLED）时抛出
     * {@link PipelineCancellationException}；否则正常返回。
     */
    void checkpoint();

    /** 仅供无运行归属的保存操作使用。整理、重试和恢复必须传入真实检查。 */
    static PipelineExecutionControl none() {
        return () -> {};
    }
}
