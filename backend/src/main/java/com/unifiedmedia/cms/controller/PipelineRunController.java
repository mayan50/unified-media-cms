package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.run.CancelRunErrorResponse;
import com.unifiedmedia.cms.pipeline.run.CancelRunRequest;
import com.unifiedmedia.cms.pipeline.run.CancelRunResponse;
import com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.RunCancellationRejectedException;
import com.unifiedmedia.cms.pipeline.run.RunDetailDTO;
import com.unifiedmedia.cms.pipeline.run.RunNotFoundException;
import com.unifiedmedia.cms.pipeline.run.TaskTerminationRejectedException;
import com.unifiedmedia.cms.service.PipelineTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Run API（DEV-03）— 运行记录查询；DEV-06B.2 新增 Run 取消入口。
 * <p>
 * 稳定 DTO 输出：列表不返回完整 executionGraphSnapshot，详情才返回快照；
 * 分页格式与现有 {@code {items,total,page,size}} 一致；
 * Run 不存在或 run/job 不匹配时返回 404。
 * <p>
 * 取消入口（POST /runs/{runId}/cancel）只做：HTTP 输入校验（reason 长度）、
 * 调用领域服务、{@code CancellationResult → CancelRunResponse} 映射、
 * 领域异常 → 404/409 映射。不访问 Repository、不判断 Run 状态、
 * 不重复实现取消状态机、不发 WebSocket 事件。
 */
@RestController
@RequestMapping("/api/pipeline")
@RequiredArgsConstructor
public class PipelineRunController {

    /** reason 最大长度（DEV-06B.2 建议）；超长返回 400 且不进入领域服务 */
    static final int MAX_REASON_LENGTH = 500;

    private final PipelineRunService runService;
    private final PipelineTaskService taskService;
    private final PipelineRunCancellationService cancellationService;

    /** GET /api/pipeline/runs/{runId} — Run 详情（含配置快照） */
    @GetMapping("/runs/{runId}")
    public ResponseEntity<?> getRun(@PathVariable UUID runId) {
        try {
            RunDetailDTO dto = runService.getRun(runId);
            return ResponseEntity.ok(dto);
        } catch (IllegalArgumentException e) {
            return notFound(e.getMessage());
        }
    }

    /** GET /api/pipeline/runs/{runId}/tasks — 该次执行中的单文件任务分页 */
    @GetMapping("/runs/{runId}/tasks")
    public ResponseEntity<?> getRunTasks(
            @PathVariable UUID runId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status) {
        try {
            runService.getRun(runId);
        } catch (IllegalArgumentException e) {
            return notFound(e.getMessage());
        }
        return ResponseEntity.ok(taskService.getRunTasksPaged(runId, page, size, search, status));
    }

    /**
     * POST /api/pipeline/runs/{runId}/cancel — 取消 Run（DEV-06B.2）。
     * <p>
     * 请求体可省略 / 空 JSON / reason 空白 → 领域服务默认原因；
     * reason 超 500 字符 → 400（INVALID_CANCEL_REQUEST），不进入领域服务；
     * QUEUED→CANCELLED 与 RUNNING→CANCELLING 及幂等确认均返回 200（不用 202，
     * 前端根据 {@code status=CANCELLING} 判断尚未完全停止）；
     * Run 不存在 → 404（RUN_NOT_FOUND）；终态 Run → 409（RUN_NOT_CANCELLABLE）。
     */
    @PostMapping("/runs/{runId}/cancel")
    public ResponseEntity<?> cancelRun(
            @PathVariable UUID runId,
            @RequestBody(required = false) CancelRunRequest request) {
        // 1. HTTP 输入校验（不进入领域服务、不改任何状态）
        String reason = request != null ? request.reason() : null;
        if (reason != null && reason.length() > MAX_REASON_LENGTH) {
            return ResponseEntity.badRequest().body(CancelRunErrorResponse.of(
                    CancelRunErrorResponse.CODE_INVALID_CANCEL_REQUEST,
                    "reason 超过最大长度 " + MAX_REASON_LENGTH + " 字符", runId));
        }

        // 2. 领域服务（单事务：锁 + 条件更新 + 投影 + 事件）
        PipelineRunCancellationService.CancellationResult result;
        try {
            result = cancellationService.cancel(runId, reason);
        } catch (RunNotFoundException e) {
            return ResponseEntity.status(404).body(CancelRunErrorResponse.of(
                    CancelRunErrorResponse.CODE_RUN_NOT_FOUND, "Run 不存在: " + runId, runId));
        } catch (RunCancellationRejectedException e) {
            return ResponseEntity.status(409).body(CancelRunErrorResponse.of(
                    CancelRunErrorResponse.CODE_RUN_NOT_CANCELLABLE,
                    "Run 已结束，不能取消", runId));
        }

        // 3. 稳定 DTO 映射（非手工 Map）
        return ResponseEntity.ok(CancelRunResponse.from(result));
    }

    private ResponseEntity<Map<String, Object>> notFound(String message) {
        return ResponseEntity.status(404).body(Map.of("error", "Not Found", "message", message));
    }

    /**
     * POST /api/pipeline/runs/{runId}/terminate-unstarted — 结束终态运行内全部从未开始
     * （PENDING/QUEUED）的任务，不重新处理文件、不调用 AI。活跃/待裁决运行 → 409
     * （应走 /cancel）；存在 RUNNING 子项 → 409 活动执行保护；无未开始任务时幂等零命中。
     */
    @PostMapping("/runs/{runId}/terminate-unstarted")
    public ResponseEntity<?> terminateUnstarted(@PathVariable UUID runId,
                                                 @RequestBody(required = false) Map<String, String> request) {
        String reason = request == null ? null : request.get("reason");
        try {
            return ResponseEntity.ok(cancellationService.terminateUnstartedTasks(runId, reason));
        } catch (TaskTerminationRejectedException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "error", "Conflict", "code", "TASK_NOT_TERMINABLE", "message", e.getMessage()));
        } catch (RunNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of(
                    "error", "Not Found", "message", e.getMessage()));
        }
    }
}
