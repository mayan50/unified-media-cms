package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationBatch;
import com.unifiedmedia.cms.pipeline.executor.PublicationOwner;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.OutputPathContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** The original organizer publishes raw input through its existing verified COPY/MOVE executor. */
@Service
@RequiredArgsConstructor
public class BookOriginalPublication {
    private final BookFileSaveStage files;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporary;
    private final com.unifiedmedia.cms.content.BookContentService content;
    private final PublicationPathRenderer paths;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final BookTargetConflictReview conflictReview;
    private final com.unifiedmedia.cms.repository.AssetFileRepository assetFiles;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;

    public record PendingPreviousOriginal(
            UUID assetFileId,
            UUID storageNodeId,
            String remotePath,
            String expectedContentHash,
            Long expectedFileSize) {
        public PendingPreviousOriginal(UUID assetFileId, UUID storageNodeId, String remotePath) {
            this(assetFileId, storageNodeId, remotePath, null, null);
        }

        public PendingPreviousOriginal {
            Objects.requireNonNull(assetFileId);
            Objects.requireNonNull(storageNodeId);
            Objects.requireNonNull(remotePath);
        }
    }

    public record FailedCleanupItem(
            UUID assetFileId,
            UUID storageNodeId,
            String remotePath,
            String reason,
            String kind,
            boolean keepOldRecommended) {
        public static final String KIND_OBJECT_CHANGED = "OBJECT_CHANGED";
        public static final String KIND_UNSUPPORTED_SAFE_DELETE = "UNSUPPORTED_SAFE_DELETE";
        public static final String KIND_REGISTRATION_CHANGED = "REGISTRATION_CHANGED";
        public static final String KIND_SHARED_REFERENCE = "SHARED_REFERENCE";
        public static final String KIND_TRANSIENT = "TRANSIENT";

        public FailedCleanupItem {
            Objects.requireNonNull(assetFileId);
            Objects.requireNonNull(storageNodeId);
            Objects.requireNonNull(remotePath);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(kind);
        }
    }

    private static final class CleanupFailureException extends IllegalStateException {
        private final String kind;
        private final boolean keepOldRecommended;

        private CleanupFailureException(String kind, boolean keepOldRecommended, String message) {
            super(message);
            this.kind = kind;
            this.keepOldRecommended = keepOldRecommended;
        }

        private CleanupFailureException(String kind, boolean keepOldRecommended, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
            this.keepOldRecommended = keepOldRecommended;
        }
    }

    public static class OldOriginalCleanupException extends IllegalStateException {
        private final List<FailedCleanupItem> items;

        public OldOriginalCleanupException(String message) {
            this(message, List.of());
        }

        public OldOriginalCleanupException(String message, List<FailedCleanupItem> items) {
            super(message);
            this.items = items == null ? List.of() : List.copyOf(items);
        }

        public List<FailedCleanupItem> items() {
            return items;
        }

        /** 仅当所有剩余失败项均属于原样重试无法解决的场景（如对象已变化、存储缺少安全删除能力、登记漂移、共享引用）时，才开放「保留旧件并完成」。 */
        public boolean keepOldAvailable() {
            return !items.isEmpty() && items.stream().allMatch(FailedCleanupItem::keepOldRecommended);
        }
    }

    public record PublishOutcome(
            VfsSaveExecutor.ExecuteResult result,
            List<UUID> pendingSourceMoves,
            List<PendingPreviousOriginal> pendingPreviousOriginals) {
        public PublishOutcome(VfsSaveExecutor.ExecuteResult result, List<UUID> pendingSourceMoves) {
            this(result, pendingSourceMoves, List.of());
        }

        public PublishOutcome {
            Objects.requireNonNull(result);
            pendingSourceMoves = pendingSourceMoves == null ? List.of() : List.copyOf(pendingSourceMoves);
            pendingPreviousOriginals = pendingPreviousOriginals == null ? List.of() : List.copyOf(pendingPreviousOriginals);
        }
    }

    public VfsSaveExecutor.ExecuteResult publish(UUID taskId, VfsFile source, BookContentSaveStage.Result saved,
            BookTaskPublicationWorkflow.Plan plan, Runnable guard) {
        var outcome = publishDeferred(taskId, source, saved, plan, guard);
        if (!outcome.result().hasFailures()) {
            if (!outcome.pendingPreviousOriginals().isEmpty()) {
                completePreviousOriginalCleanup(saved.assetId(), outcome.pendingPreviousOriginals());
            }
            if (!outcome.pendingSourceMoves().isEmpty()) {
                completePendingMoves(outcome.pendingSourceMoves());
            }
        }
        return outcome.result();
    }

    /** 归档原书并核验，但不立即删除 MOVE 来源或 LATEST 旧原件；待本地索引登记与作品资料写回完成后再结算清理。 */
    public PublishOutcome publishDeferred(UUID taskId, VfsFile source, BookContentSaveStage.Result saved,
            BookTaskPublicationWorkflow.Plan plan, Runnable guard) {
        if(plan.sourceAction()==SourceFileAction.NONE)return new PublishOutcome(new VfsSaveExecutor.ExecuteResult(List.of(),List.of()), List.of(), List.of());
        guard.run();
        var node=nodes.findById(source.getStorageNodeId()).orElseThrow();
        var sourceAdapter=adapters.getAdapter(node.getProviderType());
        var current=sourceAdapter.downloadToSandbox(node,source,"organizer-source-check");
        try {
            if(!source.getContentHash().equals(DigestUtil.computeContentHash(current)))
                throw new IllegalStateException("原书在读取后已变化，保留来源，未执行复制或移动");
        } finally { if(!sourceAdapter.isLocalZeroCopy())temporary.releaseFile(current); }
        var asset=saved.registered().asset();var detail=saved.registered().detail();
        String relative=originalRelativePath(source,saved,plan);
        var command=VfsSaveCommand.fromUri(source.getProviderType().toLowerCase(Locale.ROOT)+"://"+source.getStorageNodeId()+"/"+source.getRemotePath(),
                MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,TargetEntityType.ASSET_FILE,source.getFileName(),plan.sourceAction()).withTargetRelativePath(relative);
        TargetConflictPolicy policy = plan.conflictPolicy() == null ? TargetConflictPolicy.ASK : plan.conflictPolicy();
        var savedDecision = conflictReview == null ? null : conflictReview.savedDecision(taskId, source.getContentHash());
        TargetConflictChoice savedChoice = savedDecision == null ? null : TargetConflictChoice.parse(savedDecision.decision());
        java.time.Instant sourceModifiedAt = source.getLastModifiedTime() != null && source.getLastModifiedTime() > 0
                ? java.time.Instant.ofEpochMilli(source.getLastModifiedTime())
                : null;
        if (sourceModifiedAt == null && sourceAdapter.isLocalZeroCopy()) {
            try {
                sourceModifiedAt = java.nio.file.Files.getLastModifiedTime(java.nio.file.Path.of(source.getRemotePath())).toInstant();
            } catch (Exception ignored) { /* 本地来源时间读取失败时留空，由 NEWER 退回 ASK */ }
        }
        var owner = new PublicationOwner(saved.assetId(),saved.versionId(),null,null,Set.of())
                .withConflict(policy, savedChoice, savedDecision)
                .withSourceModifiedAt(sourceModifiedAt);
        var deferred=files.executeDeferred(List.of(command),new PublicationBatch(taskId,owner,
                asset,detail,plan.outputStorageNode().toString(),plan.outputDirectory(),(level,message)->{},guard));
        var result=deferred.result();
        List<PendingPreviousOriginal> pendingPreviousOriginals = new ArrayList<>();
        if(!result.hasFailures()) {
            Set<String> publishedLocations = new HashSet<>();
            for(var published:result.savedFiles()) {
                if(published.role()==AssetRole.ORIGINAL_SOURCE) {
                    content.useArchivedOriginal(saved.assetId(),saved.versionId(),published.storageNodeId(),published.path());
                    publishedLocations.add(locationKey(published.storageNodeId(), published.path()));
                }
            }
            if (policy == TargetConflictPolicy.LATEST
                    && savedChoice != TargetConflictChoice.KEEP_BOTH
                    && savedChoice != TargetConflictChoice.SKIP
                    && !publishedLocations.isEmpty()
                    && assetFiles != null) {
                // 仅收集属于同一作品且位于其他位置的旧原件，延后到本地索引登记和作品资料写回都完成后再执行清理（COPY/MOVE 共用）。
                for (var existing : assetFiles.findByAssetId(saved.assetId())) {
                    if (!"VALID".equals(existing.getPublicationState())
                            || existing.getMediaDetails() == null
                            || !AssetRole.ORIGINAL_SOURCE.name().equals(existing.getMediaDetails().get("assetRole"))) {
                        continue;
                    }
                    if (existing.getStorageNodeId() == null || existing.getRemotePath() == null) continue;
                    if (publishedLocations.contains(locationKey(existing.getStorageNodeId(), existing.getRemotePath()))) {
                        continue;
                    }
                    pendingPreviousOriginals.add(new PendingPreviousOriginal(
                            existing.getId(), existing.getStorageNodeId(), existing.getRemotePath(),
                            existing.getContentHash(), existing.getFileSize()));
                }
            }
        }
        return new PublishOutcome(result, deferred.pendingSourceMoves(), pendingPreviousOriginals);
    }

    void requireDifferentCorrectionTarget(VfsFile source, BookContentSaveStage.Result saved,
                                          BookTaskPublicationWorkflow.Plan plan) {
        var sourceNode = nodes.findById(source.getStorageNodeId()).orElseThrow();
        var targetNode = nodes.findById(plan.outputStorageNode()).orElseThrow();
        var target = com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(targetNode, plan.outputDirectory(),
                originalRelativePath(source,saved,plan));
        if (adapters.sameResource(sourceNode, source.getRemotePath(), targetNode, target)) {
            throw new IllegalStateException("纠正后的输出仍指向旧文件，请核对目标库和存储路径规则");
        }
    }

    private String originalRelativePath(VfsFile source, BookContentSaveStage.Result saved, BookTaskPublicationWorkflow.Plan plan) {
        var asset=saved.registered().asset();var detail=saved.registered().detail();
        var context=OutputPathContext.variables(OutputPathContext.asset(asset,detail,saved.assetId()),source.getFileName(),
                OutputPathContext.book(detail),Map.of("volume","","chapter","","organization","","group",""));
        return paths.render(plan.pathRule()==null?"{{asset.title}}/{{material.fileName}}":plan.pathRule(),context);
    }

    /**
     * 结算 LATEST 旧原件清理（仅在目标核验、本地索引与作品资料写回均完成后调用，COPY 与 MOVE 共用）：
     * - 删前复核登记本身未漂移（作品、角色、状态、节点、路径、指纹），以及无其他作品/附件/派生共享引用；
     * - 严格区分「确认不存在」与「权限/连接/读取异常」：无法确认存在性时绝不移除登记；
     * - 文件存在时，删前优先核对稳定对象标识或可靠内容指纹（本地叠加 sourceRevision/deleteSource 防并发换包），
     *   对象变化或身份无法确认时保留物理文件与登记并记录具体原因；
     * - 仅当确认物理删除成功或确认文件已不存在时，在事务内复核登记未变后再清理同作品 collection_files 链接与 asset_files 登记。
     */
    public void completePreviousOriginalCleanup(UUID assetId, List<PendingPreviousOriginal> pendingPreviousOriginals) {
        if (assetId == null || pendingPreviousOriginals == null || pendingPreviousOriginals.isEmpty()) return;
        List<String> failures = new ArrayList<>();
        List<FailedCleanupItem> failedItems = new ArrayList<>();
        for (var pending : pendingPreviousOriginals) {
            var oldOpt = assetFiles.findById(pending.assetFileId());
            if (oldOpt.isEmpty()) continue;
            var oldFile = oldOpt.get();
            if (!registrationMatchesSnapshot(assetId, pending, oldFile)) {
                String reason = "旧原件登记在清理前已变化，已保留文件与登记";
                failures.add(pending.remotePath() + "：" + reason);
                failedItems.add(new FailedCleanupItem(
                        pending.assetFileId(), pending.storageNodeId(), pending.remotePath(),
                        reason, FailedCleanupItem.KIND_REGISTRATION_CHANGED, true));
                continue;
            }
            String remotePath = oldFile.getRemotePath();
            UUID nodeId = oldFile.getStorageNodeId();
            var oldNodeOpt = nodes.findById(nodeId);
            if (oldNodeOpt.isEmpty()) {
                String reason = "所属存储节点不存在，无法确认清理，已保留登记";
                failures.add(remotePath + "：" + reason);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        reason, FailedCleanupItem.KIND_TRANSIENT, false));
                continue;
            }
            var oldNode = oldNodeOpt.get();
            if (isSharedWithOtherRecord(assetId, oldFile.getId(), nodeId, remotePath, oldNode)) {
                String reason = "仍被其他作品、附件或派生记录引用，已保留原文件与登记";
                failures.add(remotePath + "：" + reason);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        reason, FailedCleanupItem.KIND_SHARED_REFERENCE, true));
                continue;
            }
            if (Boolean.TRUE.equals(oldNode.getIsReadonly()) || Boolean.TRUE.equals(oldNode.getIsMaintaining())) {
                String reason = "所属存储节点只读或维护中，无法执行清理，已保留登记";
                failures.add(remotePath + "：" + reason);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        reason, FailedCleanupItem.KIND_TRANSIENT, false));
                continue;
            }
            try {
                var oldAdapter = adapters.getAdapter(oldNode.getProviderType());
                verifyIdentityAndDeleteOldOriginal(oldAdapter, oldNode, oldFile);
            } catch (CleanupFailureException failure) {
                String detail = failure.getMessage() != null && !failure.getMessage().isBlank()
                        ? failure.getMessage() : failure.getClass().getSimpleName();
                failures.add(remotePath + "：" + detail);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        detail, failure.kind, failure.keepOldRecommended));
                continue;
            } catch (RuntimeException failure) {
                String detail = failure.getMessage() != null && !failure.getMessage().isBlank()
                        ? failure.getMessage() : failure.getClass().getSimpleName();
                String kind = classifyRuntimeFailureKind(detail);
                boolean keepOldRecommended = !FailedCleanupItem.KIND_TRANSIENT.equals(kind);
                failures.add(remotePath + "：" + detail);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        detail, kind, keepOldRecommended));
                continue;
            }
            String expectedHash = oldFile.getContentHash();
            boolean removed = Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(status -> {
                Long stillMatches = jdbc.queryForObject(
                        "SELECT count(*) FROM asset_files WHERE id = ? AND asset_id = ? AND storage_node_id = ? "
                                + "AND remote_path = ? AND content_hash IS NOT DISTINCT FROM ? AND publication_state = 'VALID'",
                        Long.class, oldFile.getId(), assetId, nodeId, remotePath, expectedHash);
                if (stillMatches == null || stillMatches != 1L) return false;
                jdbc.update(
                        "DELETE FROM collection_files cf USING collection_groups cg "
                                + "WHERE cf.group_id = cg.id AND cf.asset_file_id = ? AND cg.asset_id = ?",
                        oldFile.getId(), assetId);
                return jdbc.update("DELETE FROM asset_files WHERE id = ? AND asset_id = ?", oldFile.getId(), assetId) == 1;
            }));
            if (!removed) {
                String reason = "旧原件登记在清理结算期间已变化，未移除登记";
                failures.add(remotePath + "：" + reason);
                failedItems.add(new FailedCleanupItem(
                        oldFile.getId(), nodeId, remotePath,
                        reason, FailedCleanupItem.KIND_REGISTRATION_CHANGED, true));
            }
        }
        if (!failures.isEmpty()) {
            boolean keepOldAvailable = !failedItems.isEmpty() && failedItems.stream().allMatch(FailedCleanupItem::keepOldRecommended);
            String hint = keepOldAvailable
                    ? "；新原件、本地登记与作品资料已保留，可在任务详情确认「保留旧件并完成」"
                    : "；新原件、本地登记与作品资料已保留，修复后重试将核验已完成步骤并继续清理";
            throw new OldOriginalCleanupException("旧原件清理失败：" + String.join("；", failures) + hint, failedItems);
        }
    }

    private static String classifyRuntimeFailureKind(String detail) {
        if (detail == null || detail.isBlank()) return FailedCleanupItem.KIND_TRANSIENT;
        if (detail.contains("未提供可靠文件版本标识") || detail.contains("不支持将删除绑定到已核验对象版本")) {
            return FailedCleanupItem.KIND_UNSUPPORTED_SAFE_DELETE;
        }
        if (detail.contains("文件已变化") || detail.contains("内容指纹与登记不一致") || detail.contains("大小与登记不一致")
                || detail.contains("对象标识已变化") || detail.contains("核验期间已变化") || detail.contains("不再是普通文件")) {
            return FailedCleanupItem.KIND_OBJECT_CHANGED;
        }
        return FailedCleanupItem.KIND_TRANSIENT;
    }

    private static boolean registrationMatchesSnapshot(
            UUID assetId, PendingPreviousOriginal pending, com.unifiedmedia.cms.entity.AssetFile current) {
        if (!assetId.equals(current.getAssetId())) return false;
        if (!"VALID".equals(current.getPublicationState())) return false;
        if (current.getMediaDetails() == null
                || !AssetRole.ORIGINAL_SOURCE.name().equals(current.getMediaDetails().get("assetRole"))) {
            return false;
        }
        if (!Objects.equals(pending.storageNodeId(), current.getStorageNodeId())) return false;
        if (!Objects.equals(pending.remotePath(), current.getRemotePath())) return false;
        if (pending.expectedContentHash() != null
                && !Objects.equals(pending.expectedContentHash(), current.getContentHash())) {
            return false;
        }
        return true;
    }

    /**
     * 核验旧原件存在性与对象身份后执行物理删除：
     * - 仅当存储明确报告文件不存在（NoSuchFileException / NOT_FOUND / exists=false）时直接返回（允许后续清登记）；
     * - 权限、连接、读取等不确定错误一律抛错，保留登记供重试；
     * - 文件存在时，核对可靠指纹或稳定对象标识，不一致或无法确认身份时一律抛错，保留物理文件与登记。
     */
    private void verifyIdentityAndDeleteOldOriginal(
            StorageAdapter oldAdapter,
            com.unifiedmedia.cms.entity.StorageNode oldNode,
            com.unifiedmedia.cms.entity.AssetFile oldFile) {
        String remotePath = oldFile.getRemotePath();
        String expectedHash = oldFile.getContentHash();
        boolean hasReliableHash = expectedHash != null && expectedHash.matches("[0-9a-f]{64}");

        if (oldAdapter.isLocalZeroCopy()) {
            verifyAndDeleteLocalOldOriginal(oldAdapter, oldNode, oldFile, remotePath, expectedHash, hasReliableHash);
            return;
        }
        verifyAndDeleteRemoteOldOriginal(oldAdapter, oldNode, oldFile, remotePath, expectedHash, hasReliableHash);
    }

    private void verifyAndDeleteLocalOldOriginal(
            StorageAdapter oldAdapter,
            com.unifiedmedia.cms.entity.StorageNode oldNode,
            com.unifiedmedia.cms.entity.AssetFile oldFile,
            String remotePath,
            String expectedHash,
            boolean hasReliableHash) {
        com.unifiedmedia.cms.pipeline.storage.StoragePaths.requireFile(oldNode, remotePath);
        java.nio.file.Path localPath = com.unifiedmedia.cms.pipeline.storage.StoragePaths.local(remotePath);
        java.nio.file.attribute.BasicFileAttributes attrs;
        try {
            attrs = java.nio.file.Files.readAttributes(
                    localPath, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException confirmedAbsent) {
            return; // 操作系统明确确认 ENOENT：允许清理旧登记
        } catch (java.nio.file.AccessDeniedException denied) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_TRANSIENT, false, "旧原件路径不可访问，请检查目录权限后重试", denied);
        } catch (java.io.IOException ioFailure) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_TRANSIENT, false, "无法确认旧原件存在状态，请检查磁盘与挂载后重试", ioFailure);
        }

        if (!attrs.isRegularFile()) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "旧原件路径已不再是普通文件，已保留现状与登记");
        }
        if (!hasReliableHash) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "旧原件登记缺少可靠内容指纹，无法确认对象身份，已保留文件与登记");
        }
        if (oldFile.getFileSize() != null && oldFile.getFileSize() >= 0 && attrs.size() != oldFile.getFileSize()) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "旧原件当前大小与登记不一致，路径已指向另一份文件，已保留文件与登记");
        }

        StorageAdapter.SourceRevision revision = null;
        if (oldAdapter.supportsSourceMutation()) {
            revision = oldAdapter.sourceRevision(oldNode, remotePath);
        }

        String actualHash;
        try {
            actualHash = DigestUtil.computeContentHash(localPath);
        } catch (RuntimeException readFailure) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_TRANSIENT, false, "旧原件不可读取，无法核验内容指纹，已保留文件与登记", readFailure);
        }
        if (actualHash == null || !expectedHash.equals(actualHash)) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "旧原件当前内容指纹与登记不一致，路径已指向另一份文件，已保留文件与登记");
        }

        if (revision != null && oldAdapter.supportsSourceMutation()) {
            oldAdapter.deleteSource(oldNode, remotePath, revision);
        } else {
            oldAdapter.delete(oldNode, remotePath);
        }
    }

    private void verifyAndDeleteRemoteOldOriginal(
            StorageAdapter oldAdapter,
            com.unifiedmedia.cms.entity.StorageNode oldNode,
            com.unifiedmedia.cms.entity.AssetFile oldFile,
            String remotePath,
            String expectedHash,
            boolean hasReliableHash) {
        var infoOpt = oldAdapter.inspectExistingTarget(oldNode, remotePath, null);
        if (infoOpt.isEmpty()) {
            // 对不支持 inspectExistingTarget 或按路径查不到的远端，再用 exists 复核：
            // 仅当 adapter 明确返回 false（404/NOT_FOUND）时才视为确认不存在；连接/鉴权/限流异常会直接抛出保留登记。
            if (!oldAdapter.exists(oldNode, remotePath)) {
                return;
            }
        }

        if (!hasReliableHash) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "远端旧原件登记缺少可靠内容指纹，无法确认对象身份，已保留文件与登记");
        }

        if (infoOpt.isPresent()) {
            var live = infoOpt.get();
            String liveId = live.objectIdentity();
            if (liveId != null && !liveId.isBlank()) {
                String canonicalExpected = oldAdapter.canonicalPath(oldNode, remotePath);
                if (!liveId.equals(remotePath) && !liveId.equals(canonicalExpected)) {
                    throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "远端旧原件对象标识已变化，路径已指向另一对象，已保留文件与登记");
                }
            }
            if (oldFile.getFileSize() != null && oldFile.getFileSize() >= 0
                    && live.size() >= 0 && live.size() != oldFile.getFileSize()) {
                throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "远端旧原件大小与登记不一致，对象可能已变化，已保留文件与登记");
            }
            // 1) 云盘稳定数字对象定位器（如 115 的 /20/<fileId>）：
            //    对象 ID 与实时大小一致即可确认仍是当初那份对象；支持条件删除时仍叠加 sourceRevision + deleteSource 绑定对象版本再删。
            boolean verifiedByStableObjectId = oldAdapter.isCloudStorage()
                    && liveId != null && liveId.equals(remotePath)
                    && isStableNumericObjectLocator(remotePath)
                    && oldFile.getFileSize() != null && oldFile.getFileSize() >= 0
                    && live.size() == oldFile.getFileSize();
            if (verifiedByStableObjectId) {
                if (oldAdapter.supportsSourceMutation()) {
                    StorageAdapter.SourceRevision rev = oldAdapter.sourceRevision(oldNode, remotePath);
                    oldAdapter.deleteSource(oldNode, remotePath, rev);
                } else {
                    oldAdapter.delete(oldNode, remotePath);
                }
                return;
            }
        }

        // 2) 非稳定对象 ID 的按路径远端（如 WebDAV / S3 / 其他插件）：
        //    必须复用条件删除（supportsSourceMutation：如 WebDAV 强 ETag + If-Match deleteSource）把删除绑定到已核验对象版本；
        //    无法将删除绑定到已核验对象时，绝不退回无条件普通删除，必须保留文件与登记。
        if (!oldAdapter.supportsSourceMutation()) {
            throw new CleanupFailureException(
                    FailedCleanupItem.KIND_UNSUPPORTED_SAFE_DELETE,
                    true,
                    "该远端存储不支持将删除绑定到已核验对象版本（缺少条件删除或稳定对象标识），已保留旧原件与登记");
        }

        // 2a) 先锁定当前对象版本标识（如 WebDAV PROPFIND 强 ETag；若服务未提供可靠版本标识则直接抛错保留文件与登记）
        StorageAdapter.SourceRevision revisionBefore = oldAdapter.sourceRevision(oldNode, remotePath);

        // 2b) 回读并核对内容指纹，确认该版本对象的内容确与登记指纹一致
        java.nio.file.Path downloaded = null;
        try {
            downloaded = oldAdapter.downloadToSandbox(
                    oldNode,
                    VfsFile.builder()
                            .storageNodeId(oldNode.getId())
                            .providerType(oldNode.getProviderType())
                            .remotePath(remotePath)
                            .fileName(oldFile.getFileName() == null ? "old-original-check" : oldFile.getFileName())
                            .build(),
                    "latest-old-original-verify-" + UUID.randomUUID());
            String actualHash = DigestUtil.computeContentHash(downloaded);
            if (actualHash == null || !expectedHash.equals(actualHash)) {
                throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "远端旧原件内容指纹与登记不一致，路径已指向另一份文件，已保留文件与登记");
            }
        } finally {
            if (downloaded != null) {
                temporary.releaseFile(downloaded);
            }
        }

        // 2c) 回读后复核版本未变，再调用带版本条件的 deleteSource（如 WebDAV DELETE + If-Match），
        //     即使回读后、删除前目标被换成另一份文件，也会因版本不匹配被拒绝，保留新文件与登记。
        StorageAdapter.SourceRevision revisionAfter = oldAdapter.sourceRevision(oldNode, remotePath);
        if (!revisionBefore.equals(revisionAfter)) {
            throw new CleanupFailureException(FailedCleanupItem.KIND_OBJECT_CHANGED, true, "远端旧原件在核验期间已变化，已保留文件与登记");
        }
        try {
            oldAdapter.deleteSource(oldNode, remotePath, revisionBefore);
        } catch (RuntimeException deleteFailure) {
            try {
                StorageAdapter.SourceRevision liveAfterDelete = oldAdapter.sourceRevision(oldNode, remotePath);
                if (!revisionBefore.equals(liveAfterDelete)) {
                    throw new CleanupFailureException(
                            FailedCleanupItem.KIND_OBJECT_CHANGED,
                            true,
                            "远端旧原件在删除前已变化（版本标识不匹配），已保留当前文件与登记",
                            deleteFailure);
                }
            } catch (CleanupFailureException confirmedChanged) {
                throw confirmedChanged;
            } catch (RuntimeException ignoredReprobe) {
                // 无法探测时按原异常分类，不误判为对象已变化
            }
            throw deleteFailure;
        }
    }

    private static boolean isStableNumericObjectLocator(String locator) {
        if (locator == null || locator.isBlank()) return false;
        int slash = locator.lastIndexOf('/');
        String leaf = slash >= 0 ? locator.substring(slash + 1) : locator;
        return leaf.matches("[1-9][0-9]{0,24}");
    }

    private boolean isSharedWithOtherRecord(
            UUID assetId, UUID oldFileId, UUID nodeId, String remotePath, com.unifiedmedia.cms.entity.StorageNode oldNode) {
        if (jdbc == null || nodeId == null || remotePath == null || remotePath.isBlank()) return false;
        boolean local = oldNode != null && "LOCAL".equalsIgnoreCase(oldNode.getProviderType());

        Long attachments = jdbc.queryForObject(
                "SELECT count(*) FROM asset_attachments a JOIN storage_nodes n ON n.id = a.storage_node_id "
                        + "WHERE a.relative_path = ? AND (a.storage_node_id = ? OR (? AND n.provider_type = 'LOCAL'))",
                Long.class, remotePath, nodeId, local);
        if (attachments != null && attachments > 0) return true;

        Long otherFiles = jdbc.queryForObject(
                "SELECT count(*) FROM asset_files f JOIN storage_nodes n ON n.id = f.storage_node_id "
                        + "WHERE f.remote_path = ? AND (f.storage_node_id = ? OR (? AND n.provider_type = 'LOCAL')) AND f.id <> ? "
                        + "AND (f.asset_id <> ? OR NOT (f.media_details->>'assetRole' = 'BOOK_DOCUMENT' AND f.media_details->>'readingSource' = 'ORIGINAL_SOURCE'))",
                Long.class, remotePath, nodeId, local, oldFileId, assetId);
        if (otherFiles != null && otherFiles > 0) return true;

        Long coverBackgrounds = jdbc.queryForObject(
                "SELECT count(*) FROM cover_background_resources b JOIN storage_nodes n ON n.id = b.storage_node_id "
                        + "WHERE b.resource_address = ? AND (b.storage_node_id = ? OR (? AND n.provider_type = 'LOCAL'))",
                Long.class, remotePath, nodeId, local);
        if (coverBackgrounds != null && coverBackgrounds > 0) return true;

        Long crossWorkLinks = jdbc.queryForObject(
                "SELECT count(*) FROM collection_files cf JOIN collection_groups cg ON cg.id = cf.group_id "
                        + "WHERE cf.asset_file_id = ? AND cg.asset_id <> ?",
                Long.class, oldFileId, assetId);
        return crossWorkLinks != null && crossWorkLinks > 0;
    }

    private static String locationKey(UUID nodeId, String path) {
        return nodeId + "\0" + path;
    }

    /** 逐件结算 MOVE 来源清理（仅在目标核验、本地索引与作品资料写入均完成后调用）。 */
    public void completePendingMoves(List<UUID> pendingSourceMoves) {
        files.completeSourceCleanup(pendingSourceMoves);
    }
}
