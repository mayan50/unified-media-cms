package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 裁决恢复派发器（PLUGIN-01C.1 2.3）— 事务提交后恰好一次派发异步 resume。
 * <p>
 * 独立 Bean：resolveBatch 的激活事务已提交后，控制器调用本组件经
 * {@link PipelineRunExecutor#dispatch} 提交 {@code resumeTask}（@Async 代理）。
 * 提交被拒（线程池饱和等）时 dispatch 内部已把 Run/Task 收敛为终态
 * （取消竞态 → CANCELLED；否则 FAILED），控制器返回 503 + 诊断性 taskStatus。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetDecisionResumeDispatcher {

    private final PipelineRunExecutor runExecutor;
    private final PipelineRunService runService;
    private final PipelineTaskRepository taskRepository;
    private final com.unifiedmedia.cms.product.BookTaskResumption lifecycleManager;

    /**
     * 派发裁决恢复（事务已提交后调用）。恰好一次：调用方依据
     * {@code BatchResolveResult.activated}（Run 状态原子迁移）判定。
     *
     * @return true = 已提交；false = 提交被拒（Run/Task 已终结）
     */
    public boolean dispatchResume(UUID taskId) {
        var task = taskRepository.findById(taskId).orElse(null);
        if (task == null || task.getRunId() == null) {
            log.error("[AssetDecisionResume] Cannot dispatch resume: task {} or run missing", taskId);
            return false;
        }
        UUID runId = task.getRunId();
        log.info("[AssetDecisionResume] Dispatching arbitration resume for task {} (run {})", taskId, runId);
        return runExecutor.dispatch("resume", runId, taskId,
                () -> lifecycleManager.resumeTask(taskId, runId));
    }

    /** 派发失败后的诊断性 Task 状态（503 响应体；查询失败返回 UNKNOWN，不抛异常）。 */
    public String currentTaskStatus(UUID taskId) {
        try {
            return taskRepository.findById(taskId)
                    .map(t -> t.getStatus() != null ? t.getStatus() : "UNKNOWN")
                    .orElse("GONE");
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }
}
