package com.unifiedmedia.cms.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.service.AssetDecisionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 通用资产裁决 API（PLUGIN-01C.1 2.3）— 不再把裁决逻辑塞入 ScrapeController。
 * <p>
 * 契约：
 * <ul>
 *   <li>{@code GET /api/pipeline/tasks/{taskId}/asset-decisions} — 一次返回全部槽位；</li>
 *   <li>{@code POST /api/pipeline/tasks/{taskId}/asset-decisions/resolve} — 批量 resolve；</li>
 *   <li>400 无效候选 ID；409 冲突/已取消/终态；404 任务或裁决不存在；
 *       503 恢复派发被拒（Run/Task 已由派发失败处理收敛为终态）；5xx 固定安全结构。</li>
 * </ul>
 * 恢复语义（2.3）：全部必要裁决解决且 {@code BatchResolveResult.activated=true} 时，
 * 事务<b>提交后</b>经 {@link PipelineRunExecutor#dispatch} 恰好一次派发异步 resume；
 * 并发激活只允许一次（Run 状态原子迁移裁决）。派发被拒 → Run/Task 已终结，
 * 返回 503 + 稳定错误码 + 诊断性 taskStatus，前端刷新真实状态。
 * DTO 不序列化 JPA 实体；响应不含敏感来源引用。
 */
@Slf4j
@RestController
@RequestMapping("/api/pipeline/tasks/{taskId}/asset-decisions")
@RequiredArgsConstructor
public class AssetDecisionController {

    private final AssetDecisionService decisionService;
    private final ObjectMapper objectMapper;
    private final AssetDecisionResumeDispatcher resumeDispatcher;

    /** 一次返回当前 Task 的全部裁决（含历史已决议）。 */
    @GetMapping
    public ResponseEntity<List<AssetDecisionService.AssetDecisionDto>> list(
            @PathVariable UUID taskId) {
        var dtos = decisionService.listByTask(taskId).stream()
                .map(d -> AssetDecisionService.AssetDecisionDto.from(d, objectMapper))
                .toList();
        return ResponseEntity.ok(dtos);
    }

    /** 批量 resolve：一次提交同一 Task 的多个槽位决定。 */
    @PostMapping("/resolve")
    public ResponseEntity<?> resolve(@PathVariable UUID taskId,
                                     @RequestBody ResolveBatchRequest body) {
        try {
            if (body == null || body.requests() == null || body.requests().isEmpty()) {
                return badRequest("resolve 请求不能为空");
            }
            var result = decisionService.resolveBatch(taskId, body.requests());
            if (result.activated()) {
                // 事务已提交（resolveBatch 返回即提交）—— 此时派发 resume（恰好一次）
                boolean submitted = resumeDispatcher.dispatchResume(taskId);
                if (!submitted) {
                    // 派发被拒：Run/Task 已由 dispatch 失败处理收敛为终态（FAILED/CANCELLED）
                    String diagnosticStatus = resumeDispatcher.currentTaskStatus(taskId);
                    return ResponseEntity.status(503).body(Map.of(
                            "error", Map.of("code", "RESUME_DISPATCH_REJECTED",
                                    "message", "恢复任务提交被拒绝（执行线程池饱和或已关闭），Run 已终结，请稍后重试"),
                            "resolved", result.affected().size(),
                            "remainingPending", result.remainingPending(),
                            "allResolved", result.allResolved(),
                            "taskId", taskId.toString(),
                            "taskStatus", diagnosticStatus));
                }
            }
            return ResponseEntity.ok(Map.of(
                    "resolved", result.affected().size(),
                    "remainingPending", result.remainingPending(),
                    "allResolved", result.allResolved()));
        } catch (AssetDecisionService.InvalidDecisionRequestException e) {
            return badRequest(safeMessage(e));
        } catch (AssetDecisionService.DecisionNotFoundException e) {
            return ResponseEntity.status(404).body(errorBody("NOT_FOUND", safeMessage(e)));
        } catch (AssetDecisionService.DecisionConflictException e) {
            return ResponseEntity.status(409).body(errorBody("CONFLICT", safeMessage(e)));
        } catch (Exception e) {
            log.error("[AssetDecision] resolve failed for task {}", taskId, e);
            return ResponseEntity.status(500).body(errorBody("INTERNAL", "裁决处理失败，请稍后重试"));
        }
    }

    private static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.status(400).body(errorBody("BAD_REQUEST", message));
    }

    private static Map<String, Object> errorBody(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }

    private static String safeMessage(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? "请求非法" : msg;
    }

    /** 批量 resolve 请求体。 */
    public record ResolveBatchRequest(List<AssetDecisionService.ResolveRequest> requests) {
    }
}
