package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookInputReuseService;
import com.unifiedmedia.cms.library.service.LibraryPublicationIndexer;
import com.unifiedmedia.cms.library.service.PortableOutputService;
import com.unifiedmedia.cms.library.text.AutomaticTextComparison;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.ArtifactSourceRegistry;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.ManualLocks;
import com.unifiedmedia.cms.pipeline.core.OutcomeFinding;
import com.unifiedmedia.cms.pipeline.core.SourceFileAction;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.executor.TargetConflictPendingException;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository;
import com.unifiedmedia.cms.service.AssetDecisionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 图书单文件写入段编排（从 {@link BookTaskExecution} 拆出）：
 * 负责封面与附件发布、原件延迟归档与目标冲突检查、本地索引登记、
 * 作品资料/便携清单写回、MOVE 来源结算、正文对比与终态告警汇总。
 */
@Component
public class BookTaskWriteStage {

    private final BookTaskExecutionStore state;
    private final BookTaskPublicationWorkflow publication;
    private final BookOriginalPublication originals;
    private final PortableOutputService portable;
    private final LibraryPublicationIndexer libraryIndex;
    private final TemporaryFileService temporary;
    private final PipelineMetadataDecisionRepository metadata;
    private final AssetDecisionService images;
    private final BookInputReuseService reuse;
    private final AutomaticTextComparison textComparison;
    private final BookOldOriginalCleanupReview oldOriginalCleanupReview;
    private final BookArchiveCorrection correction;
    private final com.unifiedmedia.cms.content.ManagedResourceCleanup cleanup;

    @Autowired
    public BookTaskWriteStage(
            BookTaskExecutionStore state,
            BookTaskPublicationWorkflow publication,
            BookOriginalPublication originals,
            PortableOutputService portable,
            LibraryPublicationIndexer libraryIndex,
            TemporaryFileService temporary,
            PipelineMetadataDecisionRepository metadata,
            AssetDecisionService images,
            BookInputReuseService reuse,
            @Autowired(required = false) AutomaticTextComparison textComparison,
            @Autowired(required = false) BookOldOriginalCleanupReview oldOriginalCleanupReview,
            BookArchiveCorrection correction,
            com.unifiedmedia.cms.content.ManagedResourceCleanup cleanup) {
        this.state = state;
        this.publication = publication;
        this.originals = originals;
        this.portable = portable;
        this.libraryIndex = libraryIndex;
        this.temporary = temporary;
        this.metadata = metadata;
        this.images = images;
        this.reuse = reuse;
        this.textComparison = textComparison;
        this.oldOriginalCleanupReview = oldOriginalCleanupReview;
        this.correction = correction;
        this.cleanup = cleanup;
    }

    public BookTaskWriteStage(
            BookTaskExecutionStore state,
            BookTaskPublicationWorkflow publication,
            BookOriginalPublication originals,
            PortableOutputService portable,
            LibraryPublicationIndexer libraryIndex,
            TemporaryFileService temporary,
            PipelineMetadataDecisionRepository metadata,
            AssetDecisionService images,
            BookInputReuseService reuse,
            AutomaticTextComparison textComparison) {
        this(state, publication, originals, portable, libraryIndex, temporary, metadata, images, reuse, textComparison, null, null, null);
    }

    public record Context(
            BookTaskExecutionStore.Lease lease,
            BookRunConfiguration.Plan plan,
            BookTaskContentWorkflow.Plan filePlan,
            BookTaskContentWorkflow.Saved saved,
            VfsFile capturedFile,
            ConfirmedFragments.Part fragment,
            ArtifactSourceRegistry artifacts,
            Runnable guard) {}

    public record Outcome(String status, boolean terminal) {}

    /** 复用捷径的库登记、资料同步与正文对比收口。 */
    public Outcome finishReused(BookTaskExecutionStore.Lease lease, VfsFile capturedFile,
                                UUID reusedVersionId, BookRunConfiguration.Plan plan) {
        state.reused(lease, capturedFile);
        var group = libraryIndex.registerVersion(reusedVersionId, plan.publication());
        boolean librarySyncOk = group.isEmpty() || libraryIndex.sync(group.get(), reusedVersionId);
        boolean comparisonOk = true;
        if (group.isPresent() && plan.analysis().compareTexts() && textComparison != null) {
            comparisonOk = textComparison.analyze(group.get());
        }
        boolean synced = librarySyncOk && comparisonOk;
        if (plan.analysis().recognizeFragments() || plan.analysis().compareTexts()) {
            state.analysis(lease, Map.of(
                    "fragments", "REUSED_UNCHANGED",
                    "comparison", !plan.analysis().compareTexts() ? "DISABLED"
                            : group.isEmpty() ? "NO_LIBRARY_SCOPE"
                            : comparisonOk ? "COMPLETE" : "REVIEW_REQUIRED"));
        }
        var findings = new ArrayList<OutcomeFinding>();
        if (!librarySyncOk) {
            findings.add(OutcomeFinding.warn(OutcomeFinding.Category.ARCHIVE, "LIBRARY_SYNC_PENDING", "ARCHIVE", "作品库资料同步待补充"));
        }
        if (!comparisonOk) {
            findings.add(OutcomeFinding.warn(OutcomeFinding.Category.ARCHIVE, "TEXT_COMPARISON_REVIEW", "ARCHIVE", "正文比较待复核"));
        }
        state.findings(lease, findings);
        String terminal = OutcomeFinding.hasWarning(findings) ? "WARN" : "SUCCESS";
        state.finish(lease, terminal, synced ? null : "库资料同步或正文比较未完成，可在处理记录中查看并重试");
        return new Outcome(terminal, true);
    }

    public Outcome execute(Context ctx) throws Exception {
        var plan = ctx.plan();
        var saved = ctx.saved();
        var lease = ctx.lease();
        ctx.guard().run();
        var previous = correction == null ? null : correction.forRun(lease.runId());
        if (previous != null) originals.requireDifferentCorrectionTarget(ctx.capturedFile(), saved.content(), plan.publication());

        var choices = new LinkedHashMap<String, ManualLocks.Lock>();
        images.resolvedLocksForTask(lease.taskId()).forEach((slot, lock) -> choices.put(slot, lock.dismissed()
                ? new ManualLocks.DismissLock(slot) : new ManualLocks.CandidateLock(slot, lock.selectedCandidateIds())));
        boolean waived = metadata.findByTaskId(lease.taskId())
                .map(row -> Set.of("WAIVED", "RESOLVED").contains(row.getStatus())).orElse(false);
        var imageFailure = new AtomicBoolean();
        var published = publication.execute(saved, plan.publication(), choices, ctx.artifacts(),
                (BookReaderPlugin.Workspace) name -> temporary.createWorkspaceFile(lease.taskId(), name),
                (level, message) -> {}, ctx.guard(),
                waived ? List.of() : ctx.filePlan().requiredFields(), plan.continueOnFailure(), receipt -> {
                    state.image(lease, receipt);
                    if ("FAILED".equals(receipt.status())) imageFailure.set(true);
                });

        if (published instanceof BookPublicationStage.AwaitingSelection pending) {
            state.awaitCover(lease, pending.batch());
            return new Outcome("PENDING_ARBITRATION", false);
        }
        if (published instanceof BookPublicationStage.AwaitingMetadata pending) {
            if (!state.awaitMissing(lease, pending.missing()))
                throw new IllegalStateException("资料确认状态已变化，请继续本次任务以读取已保存的选择");
            return new Outcome("PENDING_ARBITRATION", false);
        }
        if (published instanceof BookPublicationStage.Rejected)
            throw new IllegalStateException("没有可采用的整理附件，请检查封面选择");

        var executed = (BookPublicationStage.Executed) published;
        List<UUID> pendingSourceMoves = List.of();
        List<BookOriginalPublication.PendingPreviousOriginal> pendingPreviousOriginals = List.of();
        String archivedTargetPath = plan.publication().outputDirectory();
        boolean originalSkipped = false;
        VfsSaveExecutor.PublishedCommand publishedArchive = null;
        if (!executed.execution().hasFailures() && plan.publication().sourceAction() != SourceFileAction.NONE) {
            BookOriginalPublication.PublishOutcome originalOutcome;
            try {
                originalOutcome = originals.publishDeferred(lease.taskId(), ctx.capturedFile(), saved.content(), plan.publication(), ctx.guard());
            } catch (TargetConflictPendingException pendingConflict) {
                ctx.guard().run();
                state.awaitTargetConflict(lease, pendingConflict.snapshot());
                return new Outcome("PENDING_ARBITRATION", false);
            }
            var original = originalOutcome.result();
            pendingSourceMoves = originalOutcome.pendingSourceMoves();
            // 多分卷/分段作品各卷原件共存于同一 assetId，仅单卷作品按 LATEST 清理其他位置的旧原件
            pendingPreviousOriginals = ctx.fragment() == null ? originalOutcome.pendingPreviousOriginals() : List.of();
            var allFiles = new ArrayList<>(executed.execution().savedFiles());
            allFiles.addAll(original.savedFiles());
            var allSkipped = new ArrayList<>(executed.execution().skippedFiles());
            allSkipped.addAll(original.skippedFiles());
            executed = new BookPublicationStage.Executed(executed.planning(),
                    new VfsSaveExecutor.ExecuteResult(allFiles, original.failures(), allSkipped));
            for (var savedFile : original.savedFiles()) {
                if (savedFile.role() == AssetRole.ORIGINAL_SOURCE) {
                    archivedTargetPath = savedFile.path();
                    publishedArchive = savedFile;
                    break;
                }
            }
            var skippedOriginal = original.skippedFiles().stream()
                    .filter(s -> s.role() == AssetRole.ORIGINAL_SOURCE)
                    .findFirst().orElse(null);
            if (!original.hasFailures() && skippedOriginal != null
                    && original.savedFiles().stream().noneMatch(f -> f.role() == AssetRole.ORIGINAL_SOURCE)) {
                originalSkipped = true;
                pendingSourceMoves = List.of(); // 跳过时绝不执行 MOVE 来源清理
                pendingPreviousOriginals = List.of(); // 跳过时绝不清理旧原件
                String skipTarget = skippedOriginal.path() != null && !skippedOriginal.path().isBlank()
                        ? skippedOriginal.path() : archivedTargetPath;
                state.archiveStage(lease, "originalTransfer", "SKIPPED",
                        plan.publication().outputStorageNode(), skipTarget,
                        skippedOriginal.reason() != null ? skippedOriginal.reason() : "目标位置已存在同名文件，原件已跳过",
                        null, null);
            } else {
                var failedFirst = original.failures().isEmpty() ? null : original.failures().get(0);
                state.archiveStage(lease, "originalTransfer", original.hasFailures() ? "FAILED" : "COMPLETED",
                        plan.publication().outputStorageNode(), archivedTargetPath,
                        original.hasFailures() ? original.failureSummary() : null,
                        failedFirst == null ? null : failedFirst.stage(),
                        failedFirst == null ? null : failedFirst.stageLabel());
            }
        }

        state.publication(lease, executed);
        ctx.guard().run();
        if (executed.execution().hasFailures()) {
            String summary = executed.execution().failureSummary();
            boolean targetProtected = summary != null && summary.contains("输出位置已有不同或无法确认归属的文件");
            String suffix = targetProtected
                    ? "；来源已保留，直接重试不会覆盖现有文件，请先核实并移走目标位置的同名文件后再重试"
                    : "；来源已保留，重试将先核验已完成的部分";
            var failures = executed.execution().failures();
            String stage = failures.stream().allMatch(failure -> failure.role() == AssetRole.ORIGINAL_SOURCE)
                    ? "原件传输失败"
                    : failures.stream().allMatch(failure -> failure.role() == AssetRole.COVER) ? "封面发布失败" : "文件发布失败";
            throw new IllegalStateException(stage + "：" + summary + suffix);
        }

        boolean libraryWarning = false;
        boolean keptOldOriginalWarning = false;
        Optional<UUID> libraryGroup = Optional.empty();
        if (originalSkipped) {
            // 原件已跳过：绝不凭空产生目标文件登记、不写作品伴生、不执行 MOVE 来源清理
            state.archiveStage(lease, "localIndex", "SKIPPED", plan.publication().outputStorageNode(), archivedTargetPath, "原件已跳过，未新增目标登记");
            state.archiveStage(lease, "workMetadata", "SKIPPED", plan.publication().outputStorageNode(), archivedTargetPath, "原件已跳过，未写回作品资料");
        } else {
            try {
                libraryGroup = ctx.fragment() == null
                        ? libraryIndex.register(saved.content().assetId(), saved.content().versionId(), plan.publication())
                        : libraryIndex.register(saved.content().assetId(), saved.content().versionId(), plan.publication(), ctx.fragment());
                state.archiveStage(lease, "localIndex", "COMPLETED", plan.publication().outputStorageNode(), archivedTargetPath, null);
            } catch (Exception indexFailure) {
                state.archiveStage(lease, "localIndex", "FAILED", plan.publication().outputStorageNode(), archivedTargetPath,
                        indexFailure.getMessage(), "WRITE_METADATA", "写回资料");
                throw new IllegalStateException("本地索引登记失败：" + Objects.toString(indexFailure.getMessage(), indexFailure.getClass().getSimpleName())
                        + "；已传输的目标与原来源均保留，重试将先核验已完成的部分", indexFailure);
            }

            try {
                if (libraryGroup.isPresent()) {
                    java.nio.file.Path stagedCover = null;
                    if (executed.planning() != null && executed.execution().savedFiles().stream()
                            .anyMatch(file -> file.role() == AssetRole.COVER)) {
                        for (var entry : executed.planning().plan().entries()) {
                            if (entry.role().toPersistedRole().orElse(null) == AssetRole.COVER
                                    && ctx.artifacts().contains(entry.candidateId())
                                    && ctx.artifacts().resolve(entry.candidateId()) instanceof ArtifactSourceRegistry.SandboxSource source) {
                                stagedCover = source.sandboxFile().toPath();
                                break;
                            }
                        }
                    }
                    boolean synced = libraryIndex.sync(libraryGroup.get(), saved.content().versionId(), stagedCover);
                    if (!synced) {
                        state.archiveStage(lease, "workMetadata", "FAILED",
                                plan.publication().outputStorageNode(), archivedTargetPath, "作品资料写回未确认", "WRITE_METADATA", "写回资料");
                        throw new IllegalStateException("作品资料写入失败：作品资料写回未确认；原件、本地登记与来源均保留，修复后重试将先核验已完成的部分");
                    }
                    state.archiveStage(lease, "workMetadata", "COMPLETED", plan.publication().outputStorageNode(), archivedTargetPath, null);
                } else {
                    if (ctx.fragment() == null) portable.write(saved.content().assetId(), saved.content().versionId(), plan.publication());
                    else portable.write(saved.content().assetId(), saved.content().versionId(), plan.publication(), ctx.fragment());
                    state.archiveStage(lease, "workMetadata", "COMPLETED", plan.publication().outputStorageNode(), archivedTargetPath, null);
                }
            } catch (IllegalStateException sidecarFailure) {
                if (sidecarFailure.getMessage() != null && sidecarFailure.getMessage().startsWith("作品资料写入失败：")) {
                    throw sidecarFailure;
                }
                state.archiveStage(lease, "workMetadata", "FAILED", plan.publication().outputStorageNode(), archivedTargetPath,
                        sidecarFailure.getMessage(), "WRITE_METADATA", "写回资料");
                throw new IllegalStateException("作品资料写入失败：" + Objects.toString(sidecarFailure.getMessage(), sidecarFailure.getClass().getSimpleName())
                        + "；原件、本地登记与来源均保留，重试将先核验已完成的部分", sidecarFailure);
            } catch (Exception sidecarFailure) {
                state.archiveStage(lease, "workMetadata", "FAILED", plan.publication().outputStorageNode(), archivedTargetPath,
                        sidecarFailure.getMessage(), "WRITE_METADATA", "写回资料");
                throw new IllegalStateException("作品资料写入失败：" + Objects.toString(sidecarFailure.getMessage(), sidecarFailure.getClass().getSimpleName())
                        + "；原件、本地登记与来源均保留，重试将先核验已完成的部分", sidecarFailure);
            }

            if (!pendingPreviousOriginals.isEmpty()) {
                var approvedKeepOld = oldOriginalCleanupReview == null
                        ? Optional.<BookOldOriginalCleanupReview.Review>empty()
                        : oldOriginalCleanupReview.approvedKeepOld(
                                lease.taskId(), ctx.capturedFile().getContentHash(), pendingPreviousOriginals);
                if (approvedKeepOld.isPresent()) {
                    String retainedSummary = approvedKeepOld.get().items().stream()
                            .map(item -> item.remotePath() + "（" + item.reason() + "）")
                            .collect(java.util.stream.Collectors.joining("；"));
                    state.archiveStage(lease, "oldOriginalCleanup", "KEPT_OLD",
                            plan.publication().outputStorageNode(), archivedTargetPath,
                            "已按本次确认保留旧原件与原有登记：" + retainedSummary);
                    keptOldOriginalWarning = true;
                } else {
                    try {
                        originals.completePreviousOriginalCleanup(saved.content().assetId(), pendingPreviousOriginals);
                        state.archiveStage(lease, "oldOriginalCleanup", "COMPLETED", plan.publication().outputStorageNode(), archivedTargetPath, null);
                    } catch (BookOriginalPublication.OldOriginalCleanupException cleanupFailure) {
                        state.recordOldOriginalCleanupReview(lease,
                                BookOldOriginalCleanupReview.pending(ctx.capturedFile().getContentHash(), cleanupFailure));
                        state.archiveStage(lease, "oldOriginalCleanup", "FAILED",
                                plan.publication().outputStorageNode(), archivedTargetPath,
                                cleanupFailure.getMessage(), "CLEANUP", "清理旧原件");
                        throw cleanupFailure;
                    } catch (Exception cleanupFailure) {
                        state.recordOldOriginalCleanupReview(lease,
                                BookOldOriginalCleanupReview.transientFailure(
                                        ctx.capturedFile().getContentHash(), pendingPreviousOriginals, cleanupFailure.getMessage()));
                        state.archiveStage(lease, "oldOriginalCleanup", "FAILED",
                                plan.publication().outputStorageNode(), archivedTargetPath,
                                cleanupFailure.getMessage(), "CLEANUP", "清理旧原件");
                        throw cleanupFailure;
                    }
                }
            }

            if (!pendingSourceMoves.isEmpty()) {
                try {
                    originals.completePendingMoves(pendingSourceMoves);
                    state.archiveStage(lease, "sourceCleanup", "COMPLETED", plan.publication().outputStorageNode(), archivedTargetPath, null);
                } catch (Exception cleanupFailure) {
                    state.archiveStage(lease, "sourceCleanup", "PENDING", plan.publication().outputStorageNode(), archivedTargetPath, cleanupFailure.getMessage());
                    throw cleanupFailure;
                }
            }
        }

        if (libraryGroup.isPresent() && plan.analysis().compareTexts() && textComparison != null) {
            libraryWarning |= !textComparison.analyze(libraryGroup.get());
        }
        if (plan.analysis().recognizeFragments() || plan.analysis().compareTexts()) {
            state.analysis(lease, Map.of(
                    "fragments", ctx.fragment() != null ? "CONFIRMED_GROUP" : plan.analysis().recognizeFragments() ? "NO_CONFIRMED_SET" : "DISABLED",
                    "comparison", !plan.analysis().compareTexts() ? "DISABLED" : libraryGroup.isEmpty() ? "NO_LIBRARY_SCOPE" : libraryWarning ? "REVIEW_REQUIRED" : "COMPLETE"));
        }

        String correctionPending = null;
        if (previous != null) {
            ctx.guard().run();
            String status;
            if (originalSkipped) {
                status = "SKIPPED";
                correctionPending = "新归档已跳过，旧成果已保留";
            } else if (libraryGroup.isEmpty() || publishedArchive == null) {
                status = "PENDING";
                correctionPending = "新归档尚未登记到资源库，旧成果已保留";
            } else {
                boolean queued = false;
                try {
                    correction.retire(previous, saved.content().assetId(), saved.content().versionId(), publishedArchive);
                    queued = true;
                    boolean reclaimed = cleanup.reclaim(previous.publicationId());
                    status = reclaimed ? "COMPLETED" : "PENDING";
                    if ("PENDING".equals(status)) correctionPending = "新成果已登记，旧文件仍有引用或清理正在进行";
                } catch (RuntimeException failure) {
                    status = "PENDING";
                    correctionPending = queued ? "新成果已登记，旧文件已进入清理队列，暂未完成核对"
                            : "新成果已登记，暂时无法核对旧成果，已保留旧文件";
                }
            }
            state.archiveStage(lease, "archiveCorrection", status, previous.nodeId(), previous.path(), correctionPending);
        }

        boolean resourceRepair = reuse.finishRecovery(lease.taskId());
        var findings = BookOutcomeFindings.evaluate(new BookOutcomeFindings.Input(
                saved.observations(),
                saved.covers(),
                imageFailure.get(),
                correctionPending,
                keptOldOriginalWarning,
                false,
                libraryWarning,
                resourceRepair));
        state.findings(lease, findings);
        boolean warning = OutcomeFinding.hasWarning(findings);
        String terminal = warning ? "WARN" : "SUCCESS";
        String terminalMessage = correctionPending != null ? correctionPending : keptOldOriginalWarning
                ? "新成品、本地登记与作品资料已完成；按本次确认保留了旧原件与原有登记"
                : resourceRepair ? "已有正文和资料保留；部分资源待补救，请查看资源检查"
                : libraryWarning ? "正文已整理，资料同步或正文比较待补充，请在处理记录中查看并重试" : null;
        state.finish(lease, terminal, terminalMessage);
        return new Outcome(terminal, true);
    }
}
