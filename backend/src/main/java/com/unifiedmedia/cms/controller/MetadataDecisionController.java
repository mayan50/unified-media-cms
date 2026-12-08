package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.PipelineMetadataDecision;
import com.unifiedmedia.cms.pipeline.core.MetadataCompletenessChecker;
import com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository;
import com.unifiedmedia.cms.service.MetadataDecisionCommandService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PLUGIN-03C 三.4：元数据完整性裁决 API —— 一次展示全部缺失字段；人工补充 / 本次允许缺失。
 * Controller 只做 HTTP 校验与响应映射；状态机在 {@link MetadataDecisionCommandService}
 * 单一事务内（锁序 Job→Run→Task→Decision；取消优先；乐观锁并发收口）。
 */
@Slf4j
@RestController
@RequestMapping("/api/scrape/tasks/{taskId}/metadata-decision")
@RequiredArgsConstructor
public class MetadataDecisionController {

    private final MetadataDecisionCommandService commandService;
    private final PipelineMetadataDecisionRepository decisionRepository;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    private final com.unifiedmedia.cms.product.BookTaskResumption lifecycleManager;

    /** 提交后单次恢复派发（PLUGIN-03B.2 语义复用：activateRunForResume 原子激活 + dispatch）。 */
    private String dispatchAfterCommit(UUID taskId, UUID runId) {
        try {
            var activated = runService.activateRunForResume(taskId, t -> {
                t.setStatus(com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus.PENDING.name());
                t.setScrapeStatus(com.unifiedmedia.cms.pipeline.core.ScrapeStatus.ARBITRATION_RESOLVED.name());
                // 接管即消费：这次资料裁决的续跑凭据只兑现一次。
                com.unifiedmedia.cms.service.ResumeCredential.consume(t);
            });
            return runExecutor.dispatch("resume", activated.getId(), taskId,
                    () -> lifecycleManager.resumeTask(taskId, activated.getId()))
                    ? HANDOVER_DISPATCHED : HANDOVER_FAILED;
        } catch (com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException busy) {
            // 同作业其他任务正在执行：裁决已保存，凭据留在任务行上，执行结束即接手。
            log.info("[MetadataDecisionController] resume queued behind the running execution for task {}: {}",
                    taskId, busy.getMessage());
            return HANDOVER_QUEUED;
        } catch (Exception e) {
            log.error("[MetadataDecisionController] post-commit resume dispatch failed for task {}: {}",
                    taskId, e.getMessage());
            return HANDOVER_FAILED;
        }
    }

    private static final String HANDOVER_DISPATCHED = "DISPATCHED";
    private static final String HANDOVER_QUEUED = "QUEUED_BEHIND_RUN";
    private static final String HANDOVER_FAILED = "FAILED";

    /** 当前裁决状态（缺失字段 + 状态）；404 表示无裁决（任务不是元数据完整性裁决）。 */
    @GetMapping
    public ResponseEntity<?> get(@PathVariable UUID taskId) {
        var decision = decisionRepository.findByTaskId(taskId).orElse(null);
        if (decision == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found",
                    "message", "该任务没有元数据完整性裁决", "taskId", taskId.toString()));
        }
        return ResponseEntity.ok(toDto(decision));
    }

    /** 人工补充一个或多个缺失字段（同事务写 Asset/BookDetail + 自动锁 + RESOLVED）。 */
    @PostMapping("/supply")
    public ResponseEntity<?> supply(@PathVariable UUID taskId,
                                    @RequestBody SupplyRequest request) {
        if (request.getFieldValues() == null || request.getFieldValues().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", "必须至少补充一个字段"));
        }
        MetadataDecisionCommandService.SupplyResult result;
        try {
            result = commandService.supplyFields(
                    new MetadataDecisionCommandService.SupplyCommand(taskId, request.getFieldValues(),request.getExpectedDecisionId()));
        } catch (MetadataDecisionCommandService.MetadataDecisionNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request",
                    "message", e.getMessage()));
        }
        // 八（3B.1 语义）：事务提交成功后一次性派发异步 resume
        String handover = result.runId() == null ? HANDOVER_FAILED
                : dispatchAfterCommit(taskId, result.runId());
        if (HANDOVER_QUEUED.equals(handover)) {
            // FIX-01 三段：与 ScrapeController 排队响应同合同——决策已保存即 dispatchAccepted=true，
            // 修前缺该字段会被前端误报「派发失败」。
            return ResponseEntity.status(202).body(Map.of(
                    "success", true, "resumed", false, "queued", true, "dispatchAccepted", true,
                    "handover", handover,
                    "message", "裁决已保存，已排入本次运行的续跑队列，当前执行结束后自动继续",
                    "suppliedFields", result.suppliedFields(),
                    "taskId", taskId.toString()));
        }
        if (HANDOVER_FAILED.equals(handover)) {
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable",
                    "message", "裁决已保存，但恢复任务派发失败",
                    "resumed", false, "dispatchAccepted", false,
                    "suppliedFields", result.suppliedFields(),
                    "taskId", taskId.toString()));
        }
        return ResponseEntity.ok(Map.of(
                "success", true,
                "resumed", true,
                "dispatchAccepted", true,
                "handover", handover,
                "suppliedFields", result.suppliedFields(),
                "decisionStatus", "RESOLVED"));
    }

    /** 本次允许缺失并继续（WAIVED；仅当前裁决有效）。 */
    @PostMapping("/waive")
    public ResponseEntity<?> waive(@PathVariable UUID taskId,@RequestBody(required=false) DecisionRequest request) {
        MetadataDecisionCommandService.SupplyResult result;
        try {
            result = commandService.waiveFields(taskId,request==null?null:request.expectedDecisionId());
        } catch (MetadataDecisionCommandService.MetadataDecisionNotFoundException e) {
            return ResponseEntity.status(404).body(Map.of("error", "Not Found",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", "Conflict",
                    "message", e.getMessage(), "taskId", taskId.toString()));
        }
        String handover = result.runId() == null ? HANDOVER_FAILED
                : dispatchAfterCommit(taskId, result.runId());
        if (HANDOVER_QUEUED.equals(handover)) {
            return ResponseEntity.status(202).body(Map.of(
                    "success", true, "resumed", false, "queued", true, "dispatchAccepted", true,
                    "handover", handover,
                    "message", "裁决已保存（WAIVED），已排入本次运行的续跑队列",
                    "taskId", taskId.toString()));
        }
        if (HANDOVER_FAILED.equals(handover)) {
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Service Unavailable",
                    "message", "裁决已保存（WAIVED），但恢复任务派发失败",
                    "resumed", false, "dispatchAccepted", false,
                    "taskId", taskId.toString()));
        }
        return ResponseEntity.ok(Map.of(
                "success", true,
                "resumed", true,
                "dispatchAccepted", true,
                "handover", handover,
                "waived", true,
                "decisionStatus", PipelineMetadataDecision.STATUS_WAIVED));
    }

    /** 后端权威字段定义 DTO（前端多选必需字段用；不让用户猜字段名）。 */
    @GetMapping("/field-definitions")
    public ResponseEntity<?> fieldDefinitions() {
        return ResponseEntity.ok(MetadataCompletenessChecker.KNOWN_FIELDS.stream()
                .map(d -> Map.of("key", d.key(), "label", d.label(), "coverSlot", d.coverSlot()))
                .toList());
    }

    private Map<String, Object> toDto(PipelineMetadataDecision decision) {
        return Map.of(
                "decisionId",decision.getId().toString(),
                "taskId", decision.getTaskId().toString(),
                "runId", decision.getRunId().toString(),
                "status", decision.getStatus(),
                "missingFields", parseMissing(decision.getMissingFieldsJson()),
                "createdAt", String.valueOf(decision.getCreatedAt()),
                "resolvedAt", decision.getResolvedAt() != null ? String.valueOf(decision.getResolvedAt()) : "");
    }

    private List<Map<String, Object>> parseMissing(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, List.class);
        } catch (Exception e) {
            return List.of();
        }
    }

    @lombok.Data
    @lombok.NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class SupplyRequest {
        private Map<String, Object> fieldValues;
        private UUID expectedDecisionId;
        public SupplyRequest(Map<String,Object> fieldValues) { this(fieldValues,null); }
    }
    public record DecisionRequest(UUID expectedDecisionId) {}
    public ResponseEntity<?> waive(UUID taskId) { return waive(taskId,null); }
}
