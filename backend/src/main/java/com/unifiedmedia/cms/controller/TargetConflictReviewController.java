package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.product.BookTargetConflictReview;
import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.service.ResumeCredential;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@RestController
@RequestMapping("/api/pipeline/tasks/{taskId}/target-conflict")
public final class TargetConflictReviewController {
    private final BookTargetConflictReview reviews;
    private final PipelineRunService runs;
    private final PipelineRunExecutor executor;
    private final BookTaskResumption lifecycle;

    public TargetConflictReviewController(BookTargetConflictReview reviews, PipelineRunService runs,
                                          PipelineRunExecutor executor, BookTaskResumption lifecycle) {
        this.reviews = reviews;
        this.runs = runs;
        this.executor = executor;
        this.lifecycle = lifecycle;
    }

    public record Decision(String inputHash, String choice) {}

    @PostMapping
    public ResponseEntity<?> decide(@PathVariable UUID taskId, @RequestBody Decision decision) {
        var saved = reviews.decide(taskId, decision.inputHash(), decision.choice());
        boolean accepted = false;
        boolean queued = false;
        try {
            var activated = runs.activateRunForResume(taskId, task -> {
                ResumeCredential.verifyAndConsume(task, saved.credentialId());
                if (task.getOrganizationOutcome() != null && task.getOrganizationOutcome().containsKey("waiting")) {
                    var outcome = new LinkedHashMap<>(task.getOrganizationOutcome());
                    outcome.remove("waiting");
                    task.setOrganizationOutcome(outcome);
                }
                task.setStatus(PipelineTaskStatus.PENDING.name());
            });
            if (!Objects.equals(activated.getId(), saved.runId())) throw new IllegalStateException();
            accepted = executor.dispatch("resume", saved.runId(), taskId, () -> lifecycle.resumeTask(taskId, saved.runId()));
        } catch (PipelineRunService.ActiveRunExistsException busy) {
            queued = true;
        } catch (ResumeCredential.StaleResumeCredentialException alreadyTaken) {
            accepted = true;
        } catch (Exception unavailable) {
            // 决策与续跑凭据已持久化，用户可通过刷新或继续任务恢复。
        }
        if (queued) {
            return ResponseEntity.status(202).body(Map.of(
                    "dispatchAccepted", true,
                    "queued", true,
                    "choice", saved.choice(),
                    "message", "选择已保存，已排入本次运行的续跑队列，当前执行结束后自动继续"));
        }
        return accepted
                ? ResponseEntity.ok(Map.of("dispatchAccepted", true, "queued", false, "choice", saved.choice()))
                : ResponseEntity.status(503).body(Map.of("dispatchAccepted", false, "message", "选择已保存，任务未能恢复，请点击继续任务"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("message", error.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> conflict(IllegalStateException error) {
        return ResponseEntity.status(409).body(Map.of("message", error.getMessage()));
    }
}
