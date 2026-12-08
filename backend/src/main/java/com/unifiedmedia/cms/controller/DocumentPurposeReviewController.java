package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.product.BookDocumentPurposeReview;
import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.service.ResumeCredential;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/pipeline/tasks/{taskId}/purpose")
public final class DocumentPurposeReviewController {
    private final BookDocumentPurposeReview reviews;
    private final PipelineRunService runs;
    private final PipelineRunExecutor executor;
    private final BookTaskResumption lifecycle;

    public DocumentPurposeReviewController(BookDocumentPurposeReview reviews, PipelineRunService runs,
                                           PipelineRunExecutor executor, BookTaskResumption lifecycle) {
        this.reviews = reviews;
        this.runs = runs;
        this.executor = executor;
        this.lifecycle = lifecycle;
    }

    public record Decision(String inputHash, boolean include) {}

    @PostMapping
    public ResponseEntity<?> decide(@PathVariable UUID taskId, @RequestBody Decision decision) {
        var saved = reviews.decide(taskId, decision.inputHash(), decision.include());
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
            // 同作业其他任务仍在执行：决策与续跑凭据已持久化，执行权释放后由 RunResumeHandover 自动接手。
            queued = true;
        } catch (ResumeCredential.StaleResumeCredentialException alreadyTaken) {
            // 提交到激活间隙已被收割线程凭同一凭据接管。
            accepted = true;
        } catch (Exception unavailable) {
            // 决策已落库并保留续跑凭据，用户可通过刷新或继续运行恢复。
        }
        if (queued) {
            return ResponseEntity.status(202).body(Map.of(
                    "dispatchAccepted", true,
                    "queued", true,
                    "decision", saved.decision(),
                    "message", "选择已保存，已排入本次运行的续跑队列，当前执行结束后自动继续"));
        }
        return accepted
                ? ResponseEntity.ok(Map.of("dispatchAccepted", true, "queued", false, "decision", saved.decision()))
                : ResponseEntity.status(503).body(Map.of("dispatchAccepted", false, "message", "选择已保存，任务未能恢复，请重试任务"));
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
