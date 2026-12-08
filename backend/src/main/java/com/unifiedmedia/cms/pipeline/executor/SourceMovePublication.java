package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import com.unifiedmedia.cms.pipeline.executor.strategies.VfsFileUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.util.UUID;

/** Original-file MOVE: never delete/rename a source before the destination record commits. */
@Service @RequiredArgsConstructor
public class SourceMovePublication {
    private final VfsUriResolverImpl resolver;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final TrashFileRepository trash;
    private final AssetRepository assets;
    private final AssetFileRepository files;
    private final ManagedResourceCleanup cleanup;
    private final PlatformTransactionManager transactions;
    private final JdbcTemplate jdbc;
    private final PublicationTargetLock targetLock;

    public static boolean handles(VfsSaveCommand command) {
        return command.targetRole()==AssetRole.ORIGINAL_SOURCE && command.sourceFileAction()==SourceFileAction.MOVE;
    }

    public static class SourceCleanupPendingException extends IllegalStateException {
        public SourceCleanupPendingException() { super("目标已保存，来源清理未完成；请检查权限或共享引用后重试"); }
    }

    public record MoveResult(UUID pendingCleanupIntent, String destination) {}

    public void publishFile(VfsSaveCommand cmd,StorageNode target,String address,PublicationOwner context,PublicationRecordWriter handler) {
        publishFileAndReturnPath(cmd, target, address, context, handler);
    }

    public String publishFileAndReturnPath(VfsSaveCommand cmd,StorageNode target,String address,PublicationOwner context,PublicationRecordWriter handler) {
        MoveResult moved = publishFileDeferredResult(cmd, target, address, context, handler);
        if (moved.pendingCleanupIntent() != null) completeSourceCleanup(moved.pendingCleanupIntent());
        return moved.destination();
    }

    /**
     * 移动第一阶段：仅执行目标复制、哈希回读核验与资产文件登记，并落账待清理意图；
     * 不在此处删除来源，由调用方在本地索引登记与作品资料写回完成后再调用 {@link #completeSourceCleanup(UUID)}。
     */
    public UUID publishFileDeferred(VfsSaveCommand cmd,StorageNode target,String address,PublicationOwner context,PublicationRecordWriter handler) {
        return publishFileDeferredResult(cmd, target, address, context, handler).pendingCleanupIntent();
    }

    public MoveResult publishFileDeferredResult(VfsSaveCommand cmd,StorageNode target,String address,PublicationOwner context,PublicationRecordWriter handler) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("移动发布需要独立提交边界，不能在未提交事务中删除来源");
        var pending = new java.util.concurrent.atomic.AtomicReference<MoveResult>();
        targetLock.run(target,address,()->pending.set(publishLocked(cmd,target,address,context,handler)));
        return pending.get();
    }

    /** 移动第二阶段：在目标核验、本地索引与作品资料写回均已确认后，才将 STAGED 转为 PENDING 并逐件结算来源移除。 */
    public void completeSourceCleanup(UUID deletionIntentId) {
        if (deletionIntentId == null) return;
        try {
            new TransactionTemplate(transactions).executeWithoutResult(s ->
                    jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND source='SOURCE_MOVE' AND status='STAGED'",
                            deletionIntentId));
            if (!cleanup.reclaim(deletionIntentId)) throw new SourceCleanupPendingException();
        } catch (SourceCleanupPendingException pending) {
            throw pending;
        } catch (Exception failure) {
            throw new SourceCleanupPendingException();
        }
    }

    private MoveResult publishLocked(VfsSaveCommand cmd,StorageNode target,String address,PublicationOwner context,PublicationRecordWriter handler) {
        if (!handles(cmd) || cmd.scheme()!=SourceScheme.VFS || cmd.targetEntity()!=TargetEntityType.ASSET_FILE)
            throw new IllegalStateException("移动来源必须使用明确的存储文件及文件关联");
        if (Boolean.TRUE.equals(target.getIsReadonly()) || Boolean.TRUE.equals(target.getIsMaintaining()))
            throw new IllegalStateException("移动目标只读或正在维护");
        var source=resolver.resolve(cmd.source());
        if (source==null) throw new IllegalStateException("移动来源无法解析");
        var sourceNode=nodes.findById(source.getStorageNodeId()).orElseThrow(()->new IllegalStateException("移动来源连接不存在"));
        if (Boolean.TRUE.equals(sourceNode.getIsReadonly()) || Boolean.TRUE.equals(sourceNode.getIsMaintaining()))
            throw new IllegalStateException("移动来源只读或正在维护");
        var sourceAdapter=adapters.getAdapter(sourceNode.getProviderType());
        var targetAdapter=adapters.getAdapter(target.getProviderType());
        String plannedDestination=StoragePaths.resource(target,address);
        String destination=targetAdapter.canonicalPath(target,plannedDestination);
        String displayName=VfsFileUtils.extractFileName(address);
        boolean same=adapters.sameResource(sourceNode,source.getRemotePath(),target,destination);
        if (!same && !"LOCAL".equals(sourceNode.getProviderType()) && !"LOCAL".equals(target.getProviderType())
                && source.getRemotePath().equals(destination))
            throw new IllegalStateException("同地址跨远端连接移动无法安全确认资源身份，保留来源");
        Path borrowed=sourceAdapter.downloadToSandbox(sourceNode,source,UUID.randomUUID().toString());
        UUID staged=null;
        UUID replacingOwnedOriginal=null;
        try {
            String hash=DigestUtil.computeContentHash(borrowed);
            if (hash==null) throw new IllegalStateException("移动来源身份不可验证");
            long size=Files.size(borrowed);
            if (!same) {
                java.util.Optional<StorageAdapter.ExistingTargetInfo> preCheckedTarget = java.util.Optional.empty();
                if ((context.conflictChoice() != null || context.conflictPolicy() != null) && !targetAdapter.isLocalZeroCopy()) {
                    preCheckedTarget = targetAdapter.inspectExistingTarget(target, plannedDestination, borrowed);
                    if (preCheckedTarget.isPresent()
                            && preCheckedTarget.get().objectIdentity() != null
                            && !preCheckedTarget.get().objectIdentity().isBlank()) {
                        destination = preCheckedTarget.get().objectIdentity();
                    }
                }
                if (preCheckedTarget.isPresent() || targetAdapter.exists(target, destination)) {
                    // Retry can reuse its already committed destination, not an unknown user's file.
                    Long owned=jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'='ORIGINAL_SOURCE'",
                            Long.class,context.assetId(),target.getId(),destination,hash);
                    boolean alreadyOwned = owned != null && owned > 0 && verifyRemoteContent(targetAdapter, target, destination, borrowed, hash);
                    if (!alreadyOwned) {
                        if (context.conflictPolicy() != null) {
                            var infoOpt = preCheckedTarget.isPresent()
                                    ? preCheckedTarget
                                    : targetAdapter.inspectExistingTarget(target, plannedDestination, borrowed);
                            if (infoOpt.isPresent()
                                    && infoOpt.get().objectIdentity() != null
                                    && !infoOpt.get().objectIdentity().isBlank()) {
                                destination = infoOpt.get().objectIdentity();
                            }
                            Long liveOwned = jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'='ORIGINAL_SOURCE'",
                                    Long.class, context.assetId(), target.getId(), destination, hash);
                            boolean liveAlreadyOwned = liveOwned != null && liveOwned > 0
                                    && verifyRemoteContent(targetAdapter, target, destination, borrowed, hash);
                            if (!liveAlreadyOwned) {
                                var ownership = RemoteSafeReplacement.inspectTargetOwnership(
                                        jdbc, target.getId(), destination, context, cmd.targetRole());
                                boolean canHandleConflict = ownership.isUnregistered()
                                        || (ownership.isOwnedPreviousOriginal() && context.conflictPolicy() == TargetConflictPolicy.LATEST);
                                if (!canHandleConflict) {
                                    throw new IllegalStateException("移动目标已存在且不能安全复用，保留来源和目标");
                                }
                                Boolean contentMatches = infoOpt.map(StorageAdapter.ExistingTargetInfo::contentMatches).orElse(null);
                                java.time.Instant incomingMod = resolveSourceModifiedAt(context, source, sourceAdapter);
                                if (context.conflictChoice() != null
                                        && VerifiedFilePublication.targetChangedSinceSnapshot(context.conflictSnapshot(), destination, infoOpt)) {
                                    throw new TargetConflictPendingException(new TargetConflictPendingException.ConflictSnapshot(
                                            target.getId(), plannedDestination, destination, displayName, hash, size,
                                            incomingMod == null ? null : incomingMod.toString(),
                                            infoOpt.map(StorageAdapter.ExistingTargetInfo::size).orElse(-1L),
                                            infoOpt.map(StorageAdapter.ExistingTargetInfo::lastModified).map(java.time.Instant::toString).orElse(null),
                                            contentMatches, "PENDING"));
                                }
                                if (Boolean.TRUE.equals(contentMatches) && context.conflictChoice() == null) {
                                    // 内容低成本确认一致：直接复用目标并随后进入来源清理结算。
                                } else {
                                    boolean latestAuthorizedOverwrite = context.conflictPolicy() == TargetConflictPolicy.LATEST
                                            && ownership.isOwnedPreviousOriginal()
                                            && RemoteSafeReplacement.ownedOriginalMatchesLiveTarget(targetAdapter, target, destination, ownership, infoOpt);
                                    var action = resolveMoveConflictAction(
                                            context.conflictPolicy(), context.conflictChoice(), size, incomingMod, infoOpt, latestAuthorizedOverwrite);
                                    switch (action) {
                                        case REUSE_EXISTING -> {
                                            if (!Boolean.TRUE.equals(contentMatches) && !verifyRemoteContent(targetAdapter, target, destination, borrowed, hash)) {
                                                throw new IllegalStateException("目标现有文件内容与本次输入不一致，不能按当前文件指纹复用，保留来源与目标");
                                            }
                                        }
                                        case SKIP -> throw new TargetConflictSkippedException(destination);
                                        case ASK -> {
                                            throw new TargetConflictPendingException(new TargetConflictPendingException.ConflictSnapshot(
                                                    target.getId(), plannedDestination, destination, displayName, hash, size,
                                                    incomingMod == null ? null : incomingMod.toString(),
                                                    infoOpt.map(StorageAdapter.ExistingTargetInfo::size).orElse(-1L),
                                                    infoOpt.map(StorageAdapter.ExistingTargetInfo::lastModified).map(java.time.Instant::toString).orElse(null),
                                                    contentMatches, "PENDING"));
                                        }
                                        case OVERWRITE -> {
                                            // 安全覆盖：与 COPY 共用 RemoteSafeReplacement，先写核验暂存再校验切换；任何失败保留旧目标与源文件。
                                            if (targetAdapter.isLocalZeroCopy()) {
                                                if (ownership.isOwnedPreviousOriginal()) {
                                                    replacingOwnedOriginal = ownership.ownedOriginalId();
                                                    staged = createOwnedOriginalStageIntent(target, plannedDestination, size, hash, context, cmd);
                                                } else {
                                                    staged = createStageIntent(target, plannedDestination, size, hash, context, cmd);
                                                }
                                                destination = targetAdapter.publishFromSandbox(target, borrowed, plannedDestination);
                                                jdbc.update("UPDATE trash_files SET file_path=?, publication_locator_confirmed=true WHERE id=? AND status='STAGED'", destination, staged);
                                                if (!verifyRemoteContent(targetAdapter, target, destination, borrowed, hash))
                                                    throw new IllegalStateException("移动覆盖目标校验失败，保留来源");
                                            } else {
                                                var replaced = RemoteSafeReplacement.replaceRemote(
                                                        targetAdapter, target, plannedDestination, displayName, borrowed, hash, size,
                                                        RemoteSafeReplacement.ExpectedTarget.of(destination, infoOpt),
                                                        context, cmd, jdbc, transactions, trash,
                                                        addr -> verifyRemoteContent(targetAdapter, target, addr, borrowed, hash),
                                                        (stagingPlanned, intentId) -> targetAdapter.publishWithAttemptToken(
                                                                target, borrowed, stagingPlanned, intentId.toString(),
                                                                locator -> jdbc.update("UPDATE trash_files SET file_path=?, publication_locator_confirmed=true WHERE id=? AND status IN ('STAGED','PENDING')", locator, intentId)));
                                                if (ownership.isOwnedPreviousOriginal()) {
                                                    replacingOwnedOriginal = ownership.ownedOriginalId();
                                                }
                                                staged = replaced.intentId();
                                                destination = replaced.canonicalDestination();
                                            }
                                        }
                                        case KEEP_BOTH -> {
                                            String existingSibling = findExistingOwnedMoveSibling(targetAdapter, target, plannedDestination, context, hash);
                                            if (existingSibling != null) {
                                                destination = existingSibling;
                                                displayName = VfsFileUtils.extractFileName(existingSibling);
                                            } else {
                                                String uniquePlanned = VerifiedFilePublication.uniqueSiblingDestination(targetAdapter, target, plannedDestination);
                                                displayName = VfsFileUtils.extractFileName(uniquePlanned);
                                                staged = createStageIntent(target, uniquePlanned, size, hash);
                                                destination = targetAdapter.publishFromSandbox(target, borrowed, uniquePlanned);
                                                jdbc.update("UPDATE trash_files SET file_path=? WHERE id=? AND status='STAGED'", destination, staged);
                                                if (!hash.equals(hashAt(target, destination)))
                                                    throw new IllegalStateException("移动另存目标校验失败，保留来源");
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            throw new IllegalStateException("移动目标已存在且不能安全复用，保留来源和目标");
                        }
                    }
                } else {
                    var swapped = !targetAdapter.isLocalZeroCopy()
                            ? RemoteSafeReplacement.tryCompleteInterruptedSwap(
                                    targetAdapter, target, plannedDestination, displayName, borrowed, hash,
                                    context, cmd, jdbc, transactions,
                                    addr -> verifyRemoteContent(targetAdapter, target, addr, borrowed, hash))
                            : null;
                    if (swapped != null) {
                        staged = swapped.intentId();
                        destination = swapped.canonicalDestination();
                    } else {
                        String requested=destination;
                        staged=createStageIntent(target,requested,size,hash,context,cmd);
                        destination=targetAdapter.publishFromSandbox(target,borrowed,destination);
                        jdbc.update("UPDATE trash_files SET file_path=?, publication_locator_confirmed=true WHERE id=? AND status='STAGED'",destination,staged);
                        if (!verifyRemoteContent(targetAdapter, target, destination, borrowed, hash)) throw new IllegalStateException("移动目标校验失败，保留来源");
                    }
                }
            }
            var result=VfsFile.builder().storageNodeId(target.getId()).providerType(target.getProviderType())
                    .remotePath(destination).localPath("LOCAL".equals(target.getProviderType())?destination:null)
                    .fileName(displayName).mimeType(source.getMimeType()).format(source.getFormat())
                    .size(size).contentHash(hash).build();
            UUID stagingIntent=staged;
            UUID replacedOwnedId = replacingOwnedOriginal;
            final String savedDestination=destination;
            UUID deletion=new TransactionTemplate(transactions).execute(status->{
                assets.lockContentOwner(context.assetId()).orElseThrow(()->new IllegalStateException("作品不存在"));
                boolean updatedOwnedOriginal = false;
                if (replacedOwnedId != null) {
                    int updated = jdbc.update(
                            "UPDATE asset_files SET storage_node_id=?, remote_path=?, file_name=?, file_size=?, content_hash=?, publication_state='VALID' "
                                    + "WHERE id=? AND asset_id=? AND media_details->>'assetRole'='ORIGINAL_SOURCE'",
                            target.getId(), savedDestination, result.getFileName(), size, hash, replacedOwnedId, context.assetId());
                    if (updated == 1) {
                        jdbc.update("UPDATE collection_files SET content_sha256=? WHERE asset_file_id=?", hash, replacedOwnedId);
                        updatedOwnedOriginal = true;
                    }
                }
                // Relocate this work's original-file association, never another work's reference.
                if (!updatedOwnedOriginal) {
                    jdbc.update("""
                        UPDATE asset_files SET storage_node_id=?,remote_path=?,file_name=?,file_size=?
                        WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=?
                          AND media_details->>'assetRole'='ORIGINAL_SOURCE'
                        """,target.getId(),savedDestination,result.getFileName(),size,context.assetId(),sourceNode.getId(),source.getRemotePath(),hash);
                    Long already=jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'='ORIGINAL_SOURCE'",
                            Long.class,context.assetId(),target.getId(),savedDestination,hash);
                    if (already==null || already==0) handler.savePublication(cmd,result,context);
                }
                files.flush(); // Observe record/constraint failures before committing any source cleanup intent.
                jdbc.update("""
                    UPDATE asset_files SET media_details=COALESCE(media_details,'{}'::jsonb) ||
                        jsonb_build_object('requestedSourceFileAction','MOVE','actualSourceFileAction',CAST(? AS text),'sourceCleanupState',CAST(? AS text))
                    WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=?
                      AND media_details->>'assetRole'='ORIGINAL_SOURCE'
                    """,same?"REUSE":"COPY",same?"NOT_NEEDED":"PENDING",context.assetId(),target.getId(),savedDestination,hash);
                if (stagingIntent!=null) jdbc.update("UPDATE trash_files SET status='RETAINED', publication_locator_confirmed=true WHERE id=? AND status IN ('STAGED','PENDING')",stagingIntent);
                if (same) return null;
                // 重试复用已有的 STAGED 延迟清理记录，不重复落账；STAGED 不会被后台清理提前消费，
                // 仅在目标原件、本地索引和作品资料全部确认后由 completeSourceCleanup 转为 PENDING 再执行删除。
                var existingIntents = jdbc.queryForList("""
                        SELECT id FROM trash_files
                        WHERE source='SOURCE_MOVE' AND status='STAGED'
                          AND storage_node_id=? AND file_path=? AND expected_content_hash=?
                          AND move_target_node_id=? AND move_target_path=?
                        ORDER BY created_at DESC LIMIT 1
                        """, UUID.class, sourceNode.getId(), source.getRemotePath(), hash, target.getId(), savedDestination);
                if (!existingIntents.isEmpty()) return existingIntents.get(0);
                var intent=trash.saveAndFlush(TrashFile.builder().storageNode(sourceNode)
                        .source("SOURCE_MOVE").status("STAGED").filePath(source.getRemotePath()).fileSize(size)
                        .expectedContentHash(hash).moveTargetNodeId(target.getId()).moveTargetPath(savedDestination).build());
                return intent.getId();
            });
            return new MoveResult(deletion, savedDestination);
        } catch (TargetConflictPendingException | TargetConflictSkippedException | SourceCleanupPendingException passthrough) {
            throw passthrough;
        }
        catch (RuntimeException failure) { releaseFailedStage(staged);throw failure; }
        catch (Exception failure) { releaseFailedStage(staged);throw new IllegalStateException("移动目标保存未完成，来源保留"); }
        finally { temporary.releaseFile(borrowed); }
    }

    private enum MoveConflictAction { REUSE_EXISTING, OVERWRITE, KEEP_BOTH, SKIP, ASK }

    private static MoveConflictAction resolveMoveConflictAction(
            TargetConflictPolicy policy, TargetConflictChoice userChoice, long incomingSize, java.time.Instant incomingModifiedAt,
            java.util.Optional<StorageAdapter.ExistingTargetInfo> infoOpt, boolean latestAuthorizedOverwrite) {
        if (userChoice != null) {
            return switch (userChoice) {
                case REUSE_EXISTING -> MoveConflictAction.REUSE_EXISTING;
                case OVERWRITE -> MoveConflictAction.OVERWRITE;
                case KEEP_BOTH -> MoveConflictAction.KEEP_BOTH;
                case SKIP -> MoveConflictAction.SKIP;
            };
        }
        return switch (policy) {
            case ASK -> MoveConflictAction.ASK;
            case SKIP -> MoveConflictAction.SKIP;
            case OVERWRITE -> MoveConflictAction.OVERWRITE;
            case LATEST -> latestAuthorizedOverwrite ? MoveConflictAction.OVERWRITE : MoveConflictAction.ASK;
            case LARGER -> {
                if (infoOpt.isEmpty() || infoOpt.get().size() < 0) yield MoveConflictAction.ASK;
                yield incomingSize > infoOpt.get().size() ? MoveConflictAction.OVERWRITE : MoveConflictAction.SKIP;
            }
            case NEWER -> {
                if (infoOpt.isEmpty() || infoOpt.get().lastModified() == null || incomingModifiedAt == null) yield MoveConflictAction.ASK;
                yield incomingModifiedAt.isAfter(infoOpt.get().lastModified()) ? MoveConflictAction.OVERWRITE : MoveConflictAction.SKIP;
            }
        };
    }

    /** 仅使用来源文件的真实修改时间（优先 context.sourceModifiedAt → source.lastModifiedTime → 本地源路径），绝不用沙箱临时副本时间。 */
    private static java.time.Instant resolveSourceModifiedAt(PublicationOwner context, VfsFile source, StorageAdapter sourceAdapter) {
        if (context != null && context.sourceModifiedAt() != null) return context.sourceModifiedAt();
        if (source != null && source.getLastModifiedTime() != null && source.getLastModifiedTime() > 0) {
            return java.time.Instant.ofEpochMilli(source.getLastModifiedTime());
        }
        if (source != null && sourceAdapter != null && sourceAdapter.isLocalZeroCopy() && source.getRemotePath() != null) {
            return safeLastModified(Path.of(source.getRemotePath()));
        }
        return null;
    }

    private static java.time.Instant safeLastModified(Path path) {
        try { return path != null && Files.isRegularFile(path) ? Files.getLastModifiedTime(path).toInstant() : null; }
        catch (Exception ignored) { return null; }
    }

    private UUID createStageIntent(StorageNode target, String requestedPath, long size, String hash) {
        return createStageIntent(target, requestedPath, size, hash, null, null);
    }

    private UUID createOwnedOriginalStageIntent(StorageNode target, String requestedPath, long size, String hash,
                                                PublicationOwner context, VfsSaveCommand cmd) {
        return new TransactionTemplate(transactions).execute(s -> {
            assets.lockContentOwner(context.assetId()).orElseThrow(() -> new IllegalStateException("作品不存在"));
            var ownership = RemoteSafeReplacement.inspectTargetOwnership(
                    jdbc, target.getId(), requestedPath, context, cmd.targetRole());
            if (!ownership.isOwnedPreviousOriginal()) {
                throw new IllegalStateException("移动目标已存在且不能安全复用，保留来源和目标");
            }
            return trash.saveAndFlush(TrashFile.builder()
                    .storageNode(target).source(ManagedResourceCleanup.ARTIFACT).status("STAGED")
                    .filePath(requestedPath).moveTargetPath(requestedPath).fileSize(size).expectedContentHash(hash)
                    .publicationOwnerAssetId(context.assetId())
                    .publicationOwnerVersionId(context.versionId())
                    .publicationRole(cmd.targetRole().name())
                    .build()).getId();
        });
    }

    private UUID createStageIntent(StorageNode target, String requestedPath, long size, String hash,
                                   PublicationOwner context, VfsSaveCommand cmd) {
        return new TransactionTemplate(transactions).execute(s -> trash.saveAndFlush(TrashFile.builder()
                .storageNode(target).source(ManagedResourceCleanup.ARTIFACT).status("STAGED")
                .filePath(requestedPath).moveTargetPath(requestedPath).fileSize(size).expectedContentHash(hash)
                .publicationOwnerAssetId(context == null ? null : context.assetId())
                .publicationOwnerVersionId(context == null ? null : context.versionId())
                .publicationRole(cmd == null || cmd.targetRole() == null ? null : cmd.targetRole().name())
                .build()).getId());
    }

    private boolean verifyRemoteContent(StorageAdapter targetAdapter, StorageNode target, String address, Path input, String expectedHash) {
        var verified = targetAdapter.verifyContent(target, address, input);
        if (verified.isPresent()) return verified.get();
        return expectedHash.equals(hashAt(target, address));
    }

    private boolean isReferencedByOtherInDb(UUID nodeId, String address) {
        Long referenced = jdbc.queryForObject(
                "SELECT (SELECT count(*) FROM asset_files WHERE remote_path=? AND storage_node_id=?) "
                        + "+ (SELECT count(*) FROM asset_attachments WHERE relative_path=? AND storage_node_id=?)",
                Long.class, address, nodeId, address, nodeId);
        return referenced != null && referenced > 0;
    }

    private String findExistingOwnedMoveSibling(
            StorageAdapter targetAdapter, StorageNode target, String plannedDestination,
            PublicationOwner context, String hash) {
        int slash = plannedDestination.lastIndexOf('/');
        String dir = slash >= 0 ? plannedDestination.substring(0, slash + 1) : "";
        String name = slash >= 0 ? plannedDestination.substring(slash + 1) : plannedDestination;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i <= 99; i++) {
            String candidate = dir + stem + " (" + i + ")" + ext;
            String canonical = targetAdapter.canonicalPath(target, candidate);
            if (!targetAdapter.exists(target, canonical)) continue;
            Long owned = jdbc.queryForObject(
                    "SELECT count(*) FROM asset_files WHERE asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'='ORIGINAL_SOURCE'",
                    Long.class, context.assetId(), target.getId(), canonical, hash);
            if (owned != null && owned > 0 && hash.equals(hashAt(target, canonical))) {
                return canonical;
            }
        }
        return null;
    }

    private void releaseFailedStage(UUID staged) {
        if (staged==null) return;
        try { new TransactionTemplate(transactions).executeWithoutResult(s->
                jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'",staged)); }
        catch (RuntimeException unavailable) {
            // Durable STAGED locator already exists; startup recovery will retry if DB is offline now.
        }
    }

    private String hashAt(StorageNode node,String path) {
        Path borrowed=null;
        try {
            borrowed=adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,VfsFile.builder()
                    .storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(path).build(),UUID.randomUUID().toString());
            return DigestUtil.computeContentHash(borrowed);
        } finally { if (borrowed!=null) temporary.releaseFile(borrowed); }
    }

}
