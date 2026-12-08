package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.security.SafeErrorSummaries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * LATEST 旧原件清理失败的「本次保留旧件并完成」决策服务：
 * - 与 {@link BookTargetConflictReview} 采用同一锁序（Job → Run → Task）；
 * - 仅当新成品、本地索引登记、作品资料写回均已完成，且旧原件清理因路径对象变化、
 *   存储缺少安全删除能力、登记漂移或共享引用等原样重试无法解决的原因失败时开放；
 * - 决策仅保存在当前任务的 organizationOutcome 中，只适用于本次任务，不修改全局/作业配置。
 */
@Service
public class BookOldOriginalCleanupReview {

    public static final String OUTCOME_KEY = "oldOriginalCleanupReview";
    public static final String DECISION_PENDING = "PENDING";
    public static final String DECISION_KEEP_OLD = "KEEP_OLD";

    public record Item(
            UUID assetFileId,
            UUID storageNodeId,
            String remotePath,
            String reason,
            String kind,
            boolean keepOldRecommended) {}

    public record Review(
            String inputHash,
            boolean keepOldAvailable,
            String decision,
            String decidedAt,
            List<Item> items) {}

    public record DecisionSaved(UUID taskId, UUID runId, int retainedCount) {}

    private final PipelineTaskRepository tasks;
    private final PipelineRunRepository runs;
    private final BookTaskEvents events;
    private final ObjectMapper json;

    public BookOldOriginalCleanupReview(
            PipelineTaskRepository tasks,
            PipelineRunRepository runs,
            BookTaskEvents events,
            ObjectMapper json) {
        this.tasks = tasks;
        this.runs = runs;
        this.events = events;
        this.json = json;
    }

    public static Review pending(String inputHash, BookOriginalPublication.OldOriginalCleanupException failure) {
        List<Item> items = failure.items().stream()
                .map(i -> new Item(
                        i.assetFileId(),
                        i.storageNodeId(),
                        i.remotePath(),
                        SafeErrorSummaries.summarize(i.reason()),
                        i.kind(),
                        i.keepOldRecommended()))
                .toList();
        return new Review(inputHash, failure.keepOldAvailable(), DECISION_PENDING, null, items);
    }

    public static Review transientFailure(String inputHash, List<BookOriginalPublication.PendingPreviousOriginal> pending, String reason) {
        String safeReason = SafeErrorSummaries.summarize(reason);
        List<Item> items = pending == null ? List.of() : pending.stream()
                .map(p -> new Item(
                        p.assetFileId(),
                        p.storageNodeId(),
                        p.remotePath(),
                        safeReason,
                        BookOriginalPublication.FailedCleanupItem.KIND_TRANSIENT,
                        false))
                .toList();
        return new Review(inputHash, false, DECISION_PENDING, null, items);
    }

    /** 读取本任务已保存的 KEEP_OLD 决策（输入指纹匹配且覆盖全部待清理旧原件时才生效）。 */
    public Optional<Review> approvedKeepOld(
            UUID taskId,
            String inputHash,
            List<BookOriginalPublication.PendingPreviousOriginal> pending) {
        if (taskId == null || pending == null || pending.isEmpty()) return Optional.empty();
        var task = tasks.findById(taskId).orElse(null);
        if (task == null || task.getOrganizationOutcome() == null) return Optional.empty();
        Object raw = task.getOrganizationOutcome().get(OUTCOME_KEY);
        if (raw == null) return Optional.empty();
        Review stored = json.convertValue(raw, Review.class);
        if (stored == null || !DECISION_KEEP_OLD.equals(stored.decision()) || !stored.keepOldAvailable()) {
            return Optional.empty();
        }
        if (stored.inputHash() != null && inputHash != null && !stored.inputHash().equals(inputHash)) {
            return Optional.empty();
        }
        if (stored.items() == null || stored.items().isEmpty()) return Optional.empty();
        Set<UUID> approvedIds = new HashSet<>();
        for (Item item : stored.items()) {
            if (item.assetFileId() != null && item.keepOldRecommended()) {
                approvedIds.add(item.assetFileId());
            }
        }
        for (var p : pending) {
            if (!approvedIds.contains(p.assetFileId())) {
                return Optional.empty();
            }
        }
        return Optional.of(stored);
    }

    /** 仅对当前任务记录一次「保留旧件并完成」，供紧随其后的任务收口续跑读取。 */
    @Transactional
    public DecisionSaved confirmKeepOld(UUID taskId) {
        var locator = tasks.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new IllegalStateException("任务不存在"));
        if (locator.getJobId() == null || locator.getRunId() == null) {
            throw new IllegalStateException("旧任务不支持保留旧件并完成");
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
            throw new IllegalStateException("运行正在取消或已取消，不能提交该确认");
        }
        if (!"FAILED".equals(task.getStatus()) || task.getOrganizationOutcome() == null) {
            throw new IllegalStateException("当前任务不在旧原件清理失败状态");
        }
        var outcome = new LinkedHashMap<>(task.getOrganizationOutcome());
        if (!(outcome.get("archiveStages") instanceof Map<?, ?> stages)
                || !stageHasStatus(stages, "originalTransfer", "COMPLETED")
                || !stageHasStatus(stages, "localIndex", "COMPLETED")
                || !stageHasStatus(stages, "workMetadata", "COMPLETED")
                || !stageHasStatus(stages, "oldOriginalCleanup", "FAILED")) {
            throw new IllegalStateException("仅当新成品、本地索引与作品资料均已完成且旧原件清理失败时，才能确认保留旧件并完成");
        }
        Object raw = outcome.get(OUTCOME_KEY);
        if (raw == null) {
            throw new IllegalStateException("当前失败属于临时故障，恢复后请直接重试清理");
        }
        Review previous = json.convertValue(raw, Review.class);
        if (previous == null || !previous.keepOldAvailable() || previous.items() == null || previous.items().isEmpty()) {
            throw new IllegalStateException("当前旧原件清理失败可通过重试恢复，不支持直接跳过清理");
        }
        if (DECISION_KEEP_OLD.equals(previous.decision())) {
            return new DecisionSaved(taskId, run.getId(), previous.items().size());
        }
        Review decided = new Review(
                previous.inputHash(),
                true,
                DECISION_KEEP_OLD,
                Instant.now().toString(),
                previous.items());
        outcome.put(OUTCOME_KEY, json.convertValue(decided, Map.class));
        task.setOrganizationOutcome(outcome);
        tasks.saveAndFlush(task);
        if (events != null) events.changed(task);
        return new DecisionSaved(taskId, run.getId(), decided.items().size());
    }

    private static boolean stageHasStatus(Map<?, ?> stages, String key, String expectedStatus) {
        return stages.get(key) instanceof Map<?, ?> stage && expectedStatus.equals(stage.get("status"));
    }
}
