package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.core.TargetConflictChoice;
import com.unifiedmedia.cms.pipeline.executor.TargetConflictPendingException;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.ResumeCredential;
import com.unifiedmedia.cms.service.TaskResumePreparation;
import com.unifiedmedia.cms.service.TaskResumePreparations;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 目标同名文件冲突确认：与 {@link BookDocumentPurposeReview} 采用同一套锁序（Job→Run→Task）
 * 与 {@link ResumeCredential} 续跑凭据机制。
 */
@Service
@Order(20)
public class BookTargetConflictReview implements TaskResumePreparation {
    public static final String WAITING_KIND = "TARGET_CONFLICT";

    @Override
    public boolean supports(com.unifiedmedia.cms.entity.PipelineTask task, String previousStatus, String waitingKind) {
        return WAITING_KIND.equals(waitingKind);
    }

    @Override
    public void prepare(com.unifiedmedia.cms.entity.PipelineTask task, String waitingKind) {
        TaskResumePreparations.clearWaitingOutcome(task);
    }

    private final PipelineTaskRepository tasks;
    private final PipelineRunRepository runs;
    private final BookTaskEvents events;
    private final ObjectMapper json;

    public BookTargetConflictReview(PipelineTaskRepository tasks, PipelineRunRepository runs,
                                    BookTaskEvents events, ObjectMapper json) {
        this.tasks = tasks;
        this.runs = runs;
        this.events = events;
        this.json = json;
    }

    public record DecisionSaved(UUID taskId, UUID runId, String credentialId, String choice) {}

    /** 读取本任务已保存且与本次输入指纹匹配的完整冲突快照（含用户决定与目标特征，用于续跑二次核对）。 */
    public TargetConflictPendingException.ConflictSnapshot savedDecision(UUID taskId, String inputHash) {
        var task = tasks.findById(taskId).orElse(null);
        if (task == null || task.getOrganizationOutcome() == null) return null;
        Object raw = task.getOrganizationOutcome().get("targetConflictReview");
        if (raw == null) return null;
        var stored = json.convertValue(raw, TargetConflictPendingException.ConflictSnapshot.class);
        if (stored == null || stored.inputHash() == null || !stored.inputHash().equals(inputHash)) return null;
        if (stored.decision() == null || "PENDING".equals(stored.decision())) return null;
        return stored;
    }

    /** 读取本任务已保存且与本次输入指纹匹配的冲突选择（没有或未决定时返回 null）。 */
    public TargetConflictChoice savedChoice(UUID taskId, String inputHash) {
        var stored = savedDecision(taskId, inputHash);
        return stored == null ? null : TargetConflictChoice.parse(stored.decision());
    }

    @Transactional
    public DecisionSaved decide(UUID taskId, String inputHash, String rawChoice) {
        if (inputHash == null || !inputHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("文件冲突确认信息无效");
        }
        TargetConflictChoice choice = TargetConflictChoice.parse(rawChoice);
        var locator = tasks.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new IllegalStateException("任务不存在"));
        if (locator.getJobId() == null || locator.getRunId() == null) {
            throw new IllegalStateException("旧任务不支持目标冲突确认");
        }
        runs.lockJobForUpdate(locator.getJobId())
                .orElseThrow(() -> new IllegalStateException("作业不存在"));
        var run = runs.lockById(locator.getRunId())
                .orElseThrow(() -> new IllegalStateException("运行不存在"));
        var task = tasks.lockById(taskId)
                .orElseThrow(() -> new IllegalStateException("任务不存在"));
        if (!locator.getJobId().equals(task.getJobId())
                || !locator.getRunId().equals(task.getRunId())
                || !run.getJobId().equals(task.getJobId())
                || !run.getId().equals(task.getRunId())) {
            throw new IllegalStateException("任务归属已变化，拒绝操作");
        }
        if (run.getStatus() == PipelineRunStatus.CANCELLING || run.getStatus() == PipelineRunStatus.CANCELLED) {
            throw new IllegalStateException("运行正在取消或已取消，不能提交冲突决定");
        }
        if (!"PENDING_ARBITRATION".equals(task.getStatus()) || task.getOrganizationOutcome() == null) {
            throw new IllegalStateException("当前任务已不需要目标冲突确认");
        }
        if (!WAITING_KIND.equals(ResumeCredential.waitingKind(task))) {
            throw new IllegalStateException("当前任务不在目标冲突确认阶段");
        }
        var outcome = new LinkedHashMap<>(task.getOrganizationOutcome());
        var previous = json.convertValue(outcome.get("targetConflictReview"), TargetConflictPendingException.ConflictSnapshot.class);
        if (previous == null || !inputHash.equals(previous.inputHash())) {
            throw new IllegalStateException("文件已变化，请刷新任务");
        }
        if (!"PENDING".equals(previous.decision())) {
            throw new IllegalStateException("冲突决定已保存，请勿重复提交");
        }
        var decided = new TargetConflictPendingException.ConflictSnapshot(
                previous.storageNodeId(), previous.plannedDestination(), previous.canonicalDestination(),
                previous.fileName(), previous.inputHash(), previous.incomingSize(), previous.incomingModifiedAt(),
                previous.existingSize(), previous.existingModifiedAt(), previous.contentMatches(), choice.name());
        outcome.put("targetConflictReview", json.convertValue(decided, Map.class));
        task.setOrganizationOutcome(outcome);
        ResumeCredential.grant(task);
        String credentialId = ResumeCredential.idOf(task);
        tasks.saveAndFlush(task);
        if (events != null) events.changed(task);
        return new DecisionSaved(taskId, run.getId(), credentialId, choice.name());
    }
}
