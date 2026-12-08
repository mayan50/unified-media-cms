package com.unifiedmedia.cms.pipeline.run;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Run 异步执行器 — 独立 Bean，保证 {@code @Async} 走 Spring 代理生效
 * （不允许同一 Bean 内部方法调用假装异步）。
 * <p>
 * 调用时机：Run 创建事务提交之后（PipelineRunService.executeAfterCommit 注册的
 * afterCommit 回调），确保异步线程读到已提交的 Run 快照。
 */
@Slf4j
@Component
public class PipelineRunExecutor {

    private final PipelineJobServiceGateway gateway;
    private final PipelineRunService runService;
    private final com.unifiedmedia.cms.plugin.PluginRuntimeGate pluginRuntime;
    /** DEV-06C.3：取消权威检查（DB Run 状态）— 直接构造器注入，不再使用 ObjectProvider 绕行 */
    private final java.util.function.Supplier<PipelineCancellationGuard> cancellationGuardSupplier;
    /** DEV-06C.3：取消收敛领域服务 — 直接构造器注入，不再使用 ObjectProvider 绕行 */
    private final java.util.function.Supplier<PipelineRunCancellationService> cancellationServiceSupplier;

    @Autowired
    public PipelineRunExecutor(PipelineJobServiceGateway gateway,
                               PipelineRunService runService,
                               PipelineCancellationGuard cancellationGuard,
                               PipelineRunCancellationService cancellationService,
                               com.unifiedmedia.cms.plugin.PluginRuntimeGate pluginRuntime) {
        this.pluginRuntime = pluginRuntime;
        this.gateway = gateway;
        this.runService = runService;
        this.cancellationGuardSupplier = () -> cancellationGuard;
        this.cancellationServiceSupplier = () -> cancellationService;
    }

    /** 兼容既有单测直调构造器（传入 ObjectProvider）。 */
    public PipelineRunExecutor(PipelineJobServiceGateway gateway,PipelineRunService runs,
            org.springframework.beans.factory.ObjectProvider<PipelineCancellationGuard> guard,
            org.springframework.beans.factory.ObjectProvider<PipelineRunCancellationService> cancellation) {
        this.pluginRuntime = new com.unifiedmedia.cms.plugin.PluginRuntimeGate();
        this.gateway = gateway;
        this.runService = runs;
        this.cancellationGuardSupplier = guard != null ? guard::getIfAvailable : () -> null;
        this.cancellationServiceSupplier = cancellation != null ? cancellation::getIfAvailable : () -> null;
    }

    /** 便捷构造（LEGACY 测试/调用方）：guard/收敛服务缺失时取消感知自动降级为不取消 */
    public PipelineRunExecutor(PipelineJobServiceGateway gateway, PipelineRunService runService) {
        this(gateway, runService, (PipelineCancellationGuard) null, (PipelineRunCancellationService) null, new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
    }

    private PipelineCancellationGuard guard() {
        return cancellationGuardSupplier.get();
    }

    /**
     * DEV-06C.3：Run 是否已处于取消流程（CANCELLING/CANCELLED）— DB 为唯一取消权威。
     * guard 缺失 / Run 不存在 / 查询异常 → false（绝不假装取消）。
     */
    private boolean isCancelling(UUID runId) {
        PipelineCancellationGuard guard = guard();
        if (runId == null || guard == null) return false;
        try {
            return guard.isCancellationRequested(runId);
        } catch (Exception e) {
            log.warn("[PipelineRunExecutor] cancellation check failed for run {}: {}", runId, e.getMessage());
            return false;
        }
    }

    /**
     * DEV-06C.3：取消收敛 — 委托 {@link PipelineRunCancellationService#cancelCurrentExecution}
     * 将当前轮次活动 Attempt/Task 收敛为 CANCELLED 并尝试完成 Run 取消终态。
     * 失败仅记录，绝不转 FAILED。
     */
    private void convergeCancellation(UUID runId, UUID taskId, String kind) {
        try {
            PipelineRunCancellationService cancellationService = cancellationServiceSupplier.get();
            if (cancellationService == null) {
                log.warn("[PipelineRunExecutor] cannot converge cancellation for run {}: "
                        + "cancellation service unavailable", runId);
                return;
            }
            // taskId 可能为 null（start/continue/scheduler 无目标 Task）— 收敛入口内部
            // 通过 lockById 判空跳过 Task 段，仅推进 Run 取消终态
            var completion = cancellationService.cancelCurrentExecution(runId, taskId, null);
            log.info("[PipelineRunExecutor] cancellation converged for run {}: status={} "
                    + "cancelledTasks={} cancelledAttempts={} (kind={})",
                    runId, completion.getStatus(), completion.getCancelledTaskCount(),
                    completion.getCancelledAttemptCount(), kind);
        } catch (Exception convergenceError) {
            log.error("[PipelineRunExecutor] cancellation convergence failed for run {}: {}",
                    runId, convergenceError.getMessage());
        }
    }

    /**
     * 统一异步派发入口（DEV-03.3）— 手动 start / continue / scheduler / retry /
     * async resume 五个入口共用：submission 内部必须包含 @Async 代理调用
     * （如 {@code () -> runExecutor.executeRun(runId)}），提交被拒
     * （{@link TaskRejectedException}，线程池饱和等）时：
     * <ul>
     *   <li>★ DEV-06C.3：Run 已 CANCELLING/CANCELLED → 取消优先，绝不 markRunFailed /
     *       failDispatchedTask（不写 FAILED），走取消收敛，Task → CANCELLED；</li>
     *   <li>否则（无取消）→ Run=FAILED（finishedAt/errorMessage/Job 投影/WS 事件）、
     *       Task=FAILED（retry/resume）。绝不留下 QUEUED/RUNNING Run 或 PENDING/RUNNING Task。</li>
     * </ul>
     *
     * @param kind     派发来源（start/continue/scheduler/retry/resume），用于日志与错误消息
     * @param runId    已创建/激活的 Run
     * @param taskId   retry/resume 场景的目标 Task（其余为 null）
     * @param submission 包含 @Async 代理调用的提交动作
     * @return true=已成功提交；false=提交被拒（Run/Task 已终结，HTTP 层应返回 503）
     */
    public boolean dispatch(String kind, UUID runId, UUID taskId, Runnable submission) {
        try {
            submission.run();
            return true;
        } catch (TaskRejectedException e) {
            // ★ DEV-06C.3：取消竞态 — Run 已 CANCELLING/CANCELLED 时取消收敛优先于失败语义
            if (isCancelling(runId)) {
                log.info("[PipelineRunExecutor] dispatch rejected but run {} is cancelling — "
                        + "converging to CANCELLED instead of FAILED (kind={}, taskId={})",
                        runId, kind, taskId);
                convergeCancellation(runId, taskId, kind);
                return false;
            }
            String message = kind + " 异步任务提交被拒绝（线程池饱和或已关闭）: " + e.getMessage();
            log.error("[PipelineRunExecutor] dispatch rejected (kind={}, runId={}, taskId={}): {}",
                    kind, runId, taskId, e.getMessage());
            try {
                if (runId != null) {
                    runService.markRunFailed(runId, message);
                }
                if (taskId != null && runService.taskExists(taskId)) {
                    runService.failDispatchedTask(taskId, kind, message);
                }
            } catch (Exception fallbackError) {
                log.error("[PipelineRunExecutor] dispatch-failure handling failed for run {}: {}",
                        runId, fallbackError.getMessage());
            }
            return false;
        }
    }

    @Async
    public void executeRun(UUID runId) {
        // Keep plugin code borrowed through cancellation convergence and resource unwinding as well.
        try(var ignored=pluginRuntime.borrow()){executeBorrowedRun(runId);}
    }

    private void executeBorrowedRun(UUID runId) {
        log.info("[PipelineRunExecutor] Executing run {} asynchronously", runId);
        try {
            gateway.executeRun(runId);
        } catch (Exception e) {
            // ★ DEV-06C.3：取消优先于失败 — 原因链携带取消（多层包装）或 Run 已取消中
            //   → 走取消收敛，绝不把取消写成 FAILED
            if (PipelineCancellationException.unwrap(e) != null || isCancelling(runId)) {
                log.info("[PipelineRunExecutor] Run {} execution cancelled — converging instead of FAILED", runId);
                convergeCancellation(runId, null, "executeRun");
                return;
            }
            // ★ DEV-03.1：最终兜底 — 仅凭 runId 把 Run 标记为 FAILED（含 finishedAt/errorMessage、
            //   同步 Job 兼容状态并发布 WS 事件），不能只记录日志而留下 RUNNING Run
            log.error("[PipelineRunExecutor] Run {} execution failed, marking FAILED: {}", runId, e.getMessage(), e);
            try {
                runService.markRunFailed(runId, "执行器兜底失败: " + e.getMessage());
            } catch (Exception fallbackError) {
                log.error("[PipelineRunExecutor] markRunFailed fallback also failed for run {}: {}",
                        runId, fallbackError.getMessage());
            }
        }
    }

    /**
     * 网关接口 — 由 PipelineJobService 实现，避免 Run 执行器与 Job 服务之间的
     * 构造器循环依赖（PipelineJobService 需要 executor，executor 需要 executeRun）。
     */
    public interface PipelineJobServiceGateway {
        void executeRun(UUID runId);
    }
}
