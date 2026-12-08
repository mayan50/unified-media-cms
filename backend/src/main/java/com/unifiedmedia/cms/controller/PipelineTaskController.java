package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.PipelineTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/pipeline/tasks")
public class PipelineTaskController {

    private final PipelineTaskService taskService;
    private final PipelineJobService jobService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService;
    private final com.unifiedmedia.cms.service.PipelineNodeRetryQueryService nodeRetryQueryService;
    private final com.unifiedmedia.cms.service.RecordReprocessingService reprocessing;
    private final com.unifiedmedia.cms.product.BookOldOriginalCleanupReview oldOriginalCleanupReview;

    @org.springframework.beans.factory.annotation.Autowired
    public PipelineTaskController(
            PipelineTaskService taskService,
            PipelineJobService jobService,
            com.unifiedmedia.cms.pipeline.run.PipelineRunService runService,
            com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor,
            com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService,
            com.unifiedmedia.cms.service.PipelineNodeRetryQueryService nodeRetryQueryService,
            com.unifiedmedia.cms.service.RecordReprocessingService reprocessing,
            @org.springframework.beans.factory.annotation.Autowired(required = false)
            com.unifiedmedia.cms.product.BookOldOriginalCleanupReview oldOriginalCleanupReview) {
        this.taskService = taskService;
        this.jobService = jobService;
        this.runService = runService;
        this.runExecutor = runExecutor;
        this.cancellationService = cancellationService;
        this.nodeRetryQueryService = nodeRetryQueryService;
        this.reprocessing = reprocessing;
        this.oldOriginalCleanupReview = oldOriginalCleanupReview;
    }

    public PipelineTaskController(
            PipelineTaskService taskService,
            PipelineJobService jobService,
            com.unifiedmedia.cms.pipeline.run.PipelineRunService runService,
            com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor,
            com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService,
            com.unifiedmedia.cms.service.PipelineNodeRetryQueryService nodeRetryQueryService,
            com.unifiedmedia.cms.service.RecordReprocessingService reprocessing) {
        this(taskService, jobService, runService, runExecutor, cancellationService, nodeRetryQueryService, reprocessing, null);
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listAllTasks(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "createdAt,desc") String sort) {
        return ResponseEntity.ok(taskService.getAllTasksPaged(page, size, search, status));
    }

    @GetMapping("/{taskId}")
    public ResponseEntity<PipelineTask> getTask(@PathVariable UUID taskId) {
        return taskService.getTask(taskId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{taskId}/logs")
    public ResponseEntity<List<PipelineTaskNodeLog>> getTaskNodeLogs(@PathVariable UUID taskId) {
        return ResponseEntity.ok(taskService.getTaskNodeLogs(taskId));
    }

    @GetMapping("/{taskId}/detail")
    public ResponseEntity<Map<String, Object>> getTaskDetail(@PathVariable UUID taskId) {
        return ResponseEntity.ok(taskService.getTaskDetail(taskId));
    }



    @DeleteMapping("/{taskId}")
    public ResponseEntity<Void> deleteTask(@PathVariable UUID taskId,
            @RequestParam(required = false, defaultValue = "false") boolean deleteAsset,
            @RequestParam(required = false, defaultValue = "false") boolean deleteSourceFiles) {
        taskService.deleteTask(taskId, deleteAsset, deleteSourceFiles);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{taskId}/retry")
    public ResponseEntity<Map<String, Object>> retryTask(@PathVariable UUID taskId) {
        // 同步校验 Task 存在性
        PipelineTask task = taskService.getTask(taskId).orElse(null);
        if (task == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", "Task not found: " + taskId));
        }
        if(java.util.Set.of("SUCCESS","WARN","CANCELLED","SKIPPED").contains(task.getStatus())) {
            var result=reprocessing.start("task",taskId);
            if(!runExecutor.dispatch("start",result.runId(),null,()->runExecutor.executeRun(result.runId())))
                return ResponseEntity.status(503).body(Map.of("message","重新处理未能派发","jobId",result.jobId(),"runId",result.runId()));
            return ResponseEntity.ok(Map.of("jobId",result.jobId(),"runId",result.runId(),"status",result.status()));
        }
        // 状态校验：RUNNING 的任务不能重试（正在执行中）
        // FAILED → 重试；SUCCESS/PENDING_ARBITRATION/SKIPPED → 重新执行
        if ("RUNNING".equals(task.getStatus())) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", "Task is currently running, cannot retry: " + task.getStatus()));
        }
        // ★ DEV-03.1：原子把 Task 所属 Run 切回活动状态（与 start/scheduler 一致的并发保护），
        //   事务提交后再调度异步 retry
        com.unifiedmedia.cms.entity.PipelineRun activated;
        try {
            activated = jobService.activateRunForRetry(taskId);
        } catch (com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict", "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", e.getMessage()));
        }
        // ★ DEV-03.3：统一派发入口 — 提交被拒时 Run/Task 已由 dispatch 终结，返回 503
        UUID runId = activated != null ? activated.getId() : null;
        boolean submitted = runExecutor.dispatch("retry", runId, taskId,
                () -> jobService.retryTask(taskId, runId));
        if (!submitted) {
            // ★ DEV-06C.3：taskStatus 反映派发后真实终态（取消竞态 → CANCELLED 而非 FAILED）
            String finalTaskStatus = taskService.getTask(taskId)
                    .map(t -> t.getStatus() != null ? t.getStatus() : "FAILED")
                    .orElse("FAILED");
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable", "message", "retry 异步任务提交被拒绝",
                    "taskId", taskId,
                    "runId", runId != null ? runId.toString() : "",
                    "taskStatus", finalTaskStatus));
        }
        return ResponseEntity.ok(Map.of("taskId", taskId, "status", "RETRYING"));
    }

    /**
     * A01：新成品、本地索引与作品资料均已完成，旧原件因路径对象已变化或存储缺少安全删除能力导致清理失败时，
     * 允许用户对本次任务一次性确认「保留旧件并完成」（保留旧原件与登记，任务记为 WARN「已完成，有提醒」，只适用于本次任务）。
     */
    @PostMapping("/{taskId}/old-original-cleanup/keep-and-finish")
    public ResponseEntity<Map<String, Object>> keepOldOriginalAndFinish(@PathVariable UUID taskId) {
        com.unifiedmedia.cms.product.BookOldOriginalCleanupReview.DecisionSaved saved;
        try {
            saved = oldOriginalCleanupReview.confirmKeepOld(taskId);
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(409).body(Map.of(
                    "error", "Conflict",
                    "message", conflict.getMessage()));
        }
        com.unifiedmedia.cms.entity.PipelineRun activated;
        try {
            activated = jobService.activateRunForRetry(taskId);
        } catch (com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException busy) {
            boolean queued = jobService.queueFailedRetryIfRunActive(taskId);
            if (queued) {
                return ResponseEntity.status(202).body(Map.of(
                        "dispatchAccepted", true,
                        "queued", true,
                        "decision", com.unifiedmedia.cms.product.BookOldOriginalCleanupReview.DECISION_KEEP_OLD,
                        "taskId", taskId,
                        "runId", saved.runId(),
                        "message", "已确认本次保留旧件，已排入当前运行续跑队列，当前执行结束后自动完成收口"));
            }
            return ResponseEntity.status(409).body(Map.of(
                    "error", "Conflict",
                    "message", busy.getMessage()));
        } catch (IllegalArgumentException missing) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", missing.getMessage()));
        }
        UUID runId = activated != null ? activated.getId() : saved.runId();
        boolean submitted = runExecutor.dispatch("retry", runId, taskId, () -> jobService.retryTask(taskId, runId));
        if (!submitted) {
            return ResponseEntity.status(503).body(Map.of(
                    "dispatchAccepted", false,
                    "decision", com.unifiedmedia.cms.product.BookOldOriginalCleanupReview.DECISION_KEEP_OLD,
                    "taskId", taskId,
                    "runId", runId != null ? runId.toString() : "",
                    "message", "保留旧件决定已保存，但任务未能派发，请点击「继续完成」沿用已保存决定完成收口"));
        }
        return ResponseEntity.ok(Map.of(
                "dispatchAccepted", true,
                "queued", false,
                "decision", com.unifiedmedia.cms.product.BookOldOriginalCleanupReview.DECISION_KEEP_OLD,
                "taskId", taskId,
                "runId", runId));
    }

    /**
     * 结束终态运行内"从未开始"的单个任务（PENDING/QUEUED → CANCELLED）。
     * 不重新处理文件、不调用 AI；活跃运行/待裁决运行 → 409，任务不存在 → 404，
     * 重复调用幂等（已终态时零命中返回当前运行状态）。
     */
    @PostMapping("/{taskId}/terminate")
    public ResponseEntity<?> terminateTask(@PathVariable UUID taskId,
                                           @RequestBody(required = false) Map<String, String> request) {
        String reason = request == null ? null : request.get("reason");
        try {
            var result = cancellationService.terminateUnstartedTask(taskId, reason);
            return ResponseEntity.ok(result);
        } catch (com.unifiedmedia.cms.pipeline.run.TaskTerminationRejectedException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "error", "Conflict", "code", "TASK_NOT_TERMINABLE", "message", e.getMessage()));
        } catch (com.unifiedmedia.cms.pipeline.run.RunNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "error", "Not Found", "message", e.getMessage()));
        }
    }

    // ==================== DEV-05：NodeAttempt 查询与节点级重试 ====================

    /**
     * Task 的节点执行历史（NodeAttempt 列表，分页）。
     * 每条附加重试判定（retryable / retryBlockedReason）。
     */
    @GetMapping("/{taskId}/node-attempts")
    public ResponseEntity<?> getNodeAttempts(@PathVariable UUID taskId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "100") int size) {
        if (taskService.getTask(taskId).isEmpty()) {
            return ResponseEntity.status(404).body(Map.of(
                    "error", "Not Found", "message", "Task not found: " + taskId));
        }
        return ResponseEntity.ok(nodeRetryQueryService.getNodeAttempts(taskId, page, size));
    }

    /**
     * 节点级重试 — 基于失败 attemptId 从该节点按原 Run 快照继续，不重跑上游。
     * 冲突 409 / 缺失 404 / 参数错误 400 / 派发拒绝 503 / 上下文不可重建 409 NODE_RETRY_NOT_SAFE。
     */
    @PostMapping("/{taskId}/node-attempts/{attemptId}/retry")
    public ResponseEntity<?> retryNodeAttempt(@PathVariable UUID taskId, @PathVariable UUID attemptId) {
        return ResponseEntity.status(410).body(Map.of("error","NODE_RETRY_RETIRED",
                "message","节点编排已退役，历史记录仅供查看；请重新发起整理"));
    }
}
