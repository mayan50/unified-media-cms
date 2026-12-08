package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;

import java.util.UUID;

/**
 * 专用取消控制流异常（DEV-06C.1）— 执行器在安全检查点检测到
 * {@code CANCELLING / CANCELLED} 时抛出，用于协作式退出文件调度。
 * <p>
 * 契约：
 * <ul>
 *   <li>只用于执行器内部协作式退出，不是错误；</li>
 *   <li>捕获方（executeRun 统一边界）必须调用
 *       {@link PipelineRunCancellationService#tryCompleteCancellation(UUID)} 收敛，
 *       绝不能把它标记为 FAILED、不能写入 errorMessage；</li>
 *   <li>不向 HTTP 暴露（从不离开执行线程边界）；</li>
 *   <li>禁用堆栈填充（纯控制流，无需栈回溯）。</li>
 * </ul>
 */
public class PipelineCancellationException extends RuntimeException {

    private final UUID runId;
    private final PipelineRunStatus status;

    public PipelineCancellationException(UUID runId, PipelineRunStatus status, String message) {
        // 第四参数 writableStackTrace=false：控制流异常不填充堆栈
        super(message, null, false, false);
        this.runId = runId;
        this.status = status;
    }

    public UUID getRunId() { return runId; }

    /** 检测到取消时的 Run 状态（CANCELLING 或 CANCELLED） */
    public PipelineRunStatus getStatus() { return status; }

    /** 原因链遍历上限 — 有界遍历保证循环引用 / 超长链下必然终止 */
    private static final int MAX_CAUSE_DEPTH = 16;

    /**
     * 统一的原因链识别（DEV-06C.2）— 在多层包装
     * （{@code CompletionException} / {@code ExecutionException} / 任意
     * {@code RuntimeException} 包装）中定位本异常。
     * <p>
     * 有界 + 自引用防护：最多向下遍历 {@value #MAX_CAUSE_DEPTH} 层 cause，
     * 且 {@code cause == this} 的循环引用立即终止 —— 不可能死循环。
     *
     * @return 链上的 {@code PipelineCancellationException} 实例；不存在则 {@code null}
     */
    public static PipelineCancellationException unwrap(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof PipelineCancellationException cancellation) {
                return cancellation;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return null;
    }
}
