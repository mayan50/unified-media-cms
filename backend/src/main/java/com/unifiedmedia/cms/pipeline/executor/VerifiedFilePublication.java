package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.strategies.HttpTransferStrategy;
import com.unifiedmedia.cms.pipeline.executor.strategies.VfsFileUtils;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.file.*;
import java.util.UUID;

/**
 * Verified publication; updates require exact generated-file ownership and durable
 * recovery evidence. DB rollback never restores bytes; failed updates must be rebuilt.
 * Preparation owns only temporary copies, not input files. No source deletion is authorized here.
 */
@Service
@RequiredArgsConstructor
public class VerifiedFilePublication {
    private final VfsUriResolverImpl resolver;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final RemoteArtifactDownloader downloader;
    private final TrashFileRepository trash;
    private final AssetRepository assets;
    private final AssetFileRepository files;
    private final AssetAttachmentRepository attachments;
    private final PlatformTransactionManager transactions;
    private final JdbcTemplate jdbc;
    private final PublicationTargetLock targetLock;
    private final com.unifiedmedia.cms.content.BookVersionAttachmentService versionImages;
    private final com.unifiedmedia.cms.content.BookCoverReuse coverReuse;

    public static class ExistingTargetProtectedException extends IllegalStateException {
        public ExistingTargetProtectedException() {
            super("输出位置已有不同或无法确认归属的文件，已保留现有文件");
        }
    }

    public static boolean handles(VfsSaveCommand command) {
        if ((command.targetEntity() != TargetEntityType.ASSET_FILE && command.targetEntity() != TargetEntityType.ASSET_ATTACHMENT)
                || SourceMovePublication.handles(command)) return false;
        return command.scheme() != SourceScheme.VFS || command.targetRole() != AssetRole.ORIGINAL_SOURCE
                || command.sourceFileAction() == SourceFileAction.COPY;
    }

    public VfsFile publishFile(VfsSaveCommand command, StorageNode target, String address,
                        PublicationOwner context, PublicationRecordWriter handler) {
        return publishFile(command,target,address,context,handler,()->{});
    }

    /** DB-only lock preparation, before the owner lock, for commands which also
     * update task/version ownership. Never run network or file operations here. */
    public VfsFile publishFile(VfsSaveCommand command, StorageNode target, String address,
                        PublicationOwner context, PublicationRecordWriter handler, Runnable beforeOwnerLock) {
        if (!handles(command)) throw new IllegalStateException("文件发布动作不适用");
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("文件发布需要独立提交边界");
        if (Boolean.TRUE.equals(target.getIsReadonly()) || Boolean.TRUE.equals(target.getIsMaintaining()))
            throw new IllegalStateException("发布目标只读或正在维护");
        Path bytes = null;
        try {
            var generated=context.generatedCover();
            boolean manualStyle=generated!=null && generated.manualStyleChange()
                    && generated.matchesOwner(context.assetId(),context.versionId()) && generated.replacesAttachmentId()!=null
                    && command.scheme()==SourceScheme.SANDBOX && command.targetRole()==com.unifiedmedia.cms.pipeline.core.AssetRole.COVER;
            if(command.targetEntity()==TargetEntityType.ASSET_ATTACHMENT && context.versionId()!=null
                    && !context.isManualAttachmentPath(command.targetRelativePath()) && !manualStyle)
                new TransactionTemplate(transactions).executeWithoutResult(s->versionImages.assertAutomaticAllowed(
                        assets.lockContentOwner(context.assetId()).orElseThrow(()->new IllegalStateException("作品不存在")),
                        context.versionId(),command.targetRole().name()));
            bytes = prepareStaged(command);
            String hash = DigestUtil.computeContentHash(bytes);
            if(manualStyle && !hash.equals(generated.contentHash())) throw new IllegalStateException("生成封面发布证据不一致");
            if (hash == null) throw new IllegalStateException("发布内容身份不可验证");
            long size = Files.size(bytes);
            String destination = StoragePaths.resource(target, command.scheme() == SourceScheme.HTTP
                    ? HttpTransferStrategy.preparedTargetPath(command, address, bytes) : address);
            Path input = bytes;
            var published=new java.util.concurrent.atomic.AtomicReference<VfsFile>();
            Runnable publish=()->targetLock.run(target,destination,()->published.set(
                    publishLocked(command,target,destination,context,handler,input,hash,size,beforeOwnerLock)));
            if(command.targetEntity()==TargetEntityType.ASSET_ATTACHMENT && command.targetRole()==AssetRole.COVER
                    && generated==null && handler.supportsCoverReuse()) {
                targetLock.runCoverContent(context.assetId(),hash,()->{
                    if(!coverReuse.apply(context.assetId(),hash,size,beforeOwnerLock,existing->{
                        var node=existing.getStorageNode();
                        var reused=VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                                .remotePath(existing.getRelativePath()).fileName(existing.getFileName()).mimeType(existing.getMimeType())
                                .size(existing.getFileSize()).contentHash(existing.getContentHash()).build();
                        handler.savePublication(command,reused,context);published.set(reused);
                    }))publish.run();
                });
            } else publish.run();
            return published.get();
        } catch (RuntimeException failure) { throw failure; }
        catch (Exception failure) { throw new IllegalStateException("文件发布未完成"); }
        finally {
            if (bytes != null && command.scheme() == SourceScheme.HTTP) downloader.deleteTempFile(bytes);
            else if (bytes != null && command.scheme() == SourceScheme.VFS) temporary.releaseFile(bytes);
            // SANDBOX is owned by the task and may feed multiple outputs/resume; do not delete it here.
        }
    }

    /** 源读取阶段（2026-11-23 修复轮）：失败的阶段与脱敏原因一起递交任务页面。 */
    private Path prepareStaged(VfsSaveCommand command) {
        try { return prepare(command); }
        catch (RuntimeException failure) {
            if(stageExempt(failure)) throw failure;
            throw PublicationStageException.of(PublicationStageException.Stage.SOURCE_READ, failure);
        }
    }

    private Path prepare(VfsSaveCommand command) {
        return switch (command.scheme()) {
            case SANDBOX -> Path.of(command.source());
            case HTTP -> downloader.download(command.source()).tempFile();
            case VFS -> {
                VfsFile source = resolver.resolve(command.source());
                if (source == null) throw new IllegalStateException("发布来源无法解析");
                StorageNode node = nodes.findById(source.getStorageNodeId())
                        .orElseThrow(() -> new IllegalStateException("发布来源连接不存在"));
                yield adapters.getAdapter(node.getProviderType()).downloadToSandbox(node, source, UUID.randomUUID().toString());
            }
        };
    }

    private VfsFile publishLocked(VfsSaveCommand command, StorageNode target, String destination,
            PublicationOwner context, PublicationRecordWriter handler, Path input, String hash, long size,Runnable beforeOwnerLock) {
        StorageAdapter adapter = adapters.getAdapter(target.getProviderType());
        String displayName=VfsFileUtils.extractFileName(destination);
        String plannedDestination=destination;
        UUID staged = null;
        UUID replacing = null;
        UUID replacingOwnedOriginal = null;
        UUID reconciledLostReceipt = null;
        PublicationStageException.Stage stage = PublicationStageException.Stage.CHECK_DIRECTORY;
        try {
            // 远端开启冲突策略或人工确认后先实时探查计划路径，避免云盘目录缓存遮蔽新出现文件或「同名但已替换为另一对象 ID」的外部变化
            java.util.Optional<StorageAdapter.ExistingTargetInfo> preCheckedTarget = java.util.Optional.empty();
            if ((context.conflictChoice() != null || context.conflictPolicy() != null) && !adapter.isLocalZeroCopy()) {
                preCheckedTarget = adapter.inspectExistingTarget(target, plannedDestination, input);
                if (preCheckedTarget.isPresent()
                        && preCheckedTarget.get().objectIdentity() != null
                        && !preCheckedTarget.get().objectIdentity().isBlank()) {
                    destination = preCheckedTarget.get().objectIdentity();
                } else {
                    destination = adapter.canonicalPath(target, destination);
                }
            } else {
                destination = adapter.canonicalPath(target, destination);
            }
            if (preCheckedTarget.isPresent() || adapter.exists(target, destination)) {
                stage=PublicationStageException.Stage.READBACK_VERIFY;
                boolean alreadyOwned = owned(context,target.getId(),destination,hash,command)
                        || sameOriginalSource(command,target,destination)
                        || (interruptedPublicationEvidence(context,target.getId(),destination,command,hash)
                            && missingTargetOwner(context,target,destination,command,hash)==null);
                if (alreadyOwned) {
                    String actual=existingHash(target,destination,input,hash);
                    if (!hash.equals(actual)) {
                        AssetFile prior=replacementOwner(context,target,destination,command,actual);
                        replacing=prior.getId();
                        staged=beginPublication(command,target,destination,plannedDestination,context,hash,size,replacing,actual);
                        stage=uploadStageFor(command);
                        UUID intent = staged;
                        destination=adapter.publishWithLocator(target,input,destination,locator->rememberPublishedLocator(intent,locator));
                        stage=PublicationStageException.Stage.READBACK_VERIFY;
                        if (!contentMatches(target,destination,input,hash))
                            throw PublicationStageException.readbackMismatch("更新目标内容与本次输入不一致（内容冲突，需人工确认）");
                    }
                } else if (context.conflictPolicy() != null) {
                    // 纯 SPI 低成本核对（零全量下载）：先拿实时目标定位器，再核对数据库归属与共享引用。
                    var infoOpt = preCheckedTarget.isPresent()
                            ? preCheckedTarget
                            : adapter.inspectExistingTarget(target, plannedDestination, input);
                    if (infoOpt.isPresent()
                            && infoOpt.get().objectIdentity() != null
                            && !infoOpt.get().objectIdentity().isBlank()) {
                        destination = infoOpt.get().objectIdentity();
                    }
                    // 若远端实时定位器已映射到本作品同内容已登记对象，直接幂等复用（零重传、零重复登记）
                    if (owned(context, target.getId(), destination, hash, command)
                            && contentMatches(target, destination, input, hash)) {
                        // already owned with verified matching content
                    } else {
                        var ownership = RemoteSafeReplacement.inspectTargetOwnership(
                                jdbc, target.getId(), destination, context, command.targetRole());
                        boolean canHandleConflict = ownership.isUnregistered()
                                || (ownership.isOwnedPreviousOriginal() && context.conflictPolicy() == TargetConflictPolicy.LATEST);
                        if (!canHandleConflict) {
                            boolean convertibleRole = command.targetEntity() == TargetEntityType.ASSET_FILE
                                    && (command.targetRole() == AssetRole.EPUB_CONVERTED
                                    || command.targetRole() == AssetRole.CONVERTED_DOCUMENT);
                            if (!convertibleRole) {
                                throw new ExistingTargetProtectedException();
                            }
                            String actual = existingHash(target, destination, input, hash);
                            AssetFile prior = replacementOwner(context, target, destination, command, actual);
                            replacing = prior.getId();
                            staged = beginPublication(command, target, destination, plannedDestination, context, hash, size, replacing, actual);
                            stage = uploadStageFor(command);
                            if (!hash.equals(actual)) {
                                UUID intent = staged;
                                destination = adapter.publishWithLocator(target, input, destination, locator -> rememberPublishedLocator(intent, locator));
                            }
                            stage = PublicationStageException.Stage.READBACK_VERIFY;
                            if (!contentMatches(target, destination, input, hash))
                                throw PublicationStageException.readbackMismatch("更新目标内容与本次输入不一致（内容冲突，需人工确认）");
                        } else {
                            Boolean contentMatches = infoOpt.map(StorageAdapter.ExistingTargetInfo::contentMatches).orElse(null);
                            boolean targetChanged = context.conflictChoice() != null
                                    && targetChangedSinceSnapshot(context.conflictSnapshot(), destination, infoOpt);
                            java.time.Instant incomingMod = resolveIncomingModifiedAt(context, input, command);
                            if (targetChanged) {
                                throw new TargetConflictPendingException(new TargetConflictPendingException.ConflictSnapshot(
                                        target.getId(), plannedDestination, destination, displayName, hash, size,
                                        incomingMod == null ? null : incomingMod.toString(),
                                        infoOpt.map(StorageAdapter.ExistingTargetInfo::size).orElse(-1L),
                                        infoOpt.map(StorageAdapter.ExistingTargetInfo::lastModified).map(java.time.Instant::toString).orElse(null),
                                        contentMatches, "PENDING"));
                            }
                            if (Boolean.TRUE.equals(contentMatches) && context.conflictChoice() == null) {
                                // 选项 B：提供方已低成本确认一字不差，直接复用目标现有文件并登记，零重传、零打扰。
                            } else {
                                boolean latestAuthorizedOverwrite = context.conflictPolicy() == TargetConflictPolicy.LATEST
                                        && ownership.isOwnedPreviousOriginal()
                                        && RemoteSafeReplacement.ownedOriginalMatchesLiveTarget(adapter, target, destination, ownership, infoOpt);
                                var action = resolveConflictAction(
                                        context.conflictPolicy(), context.conflictChoice(), size, incomingMod, infoOpt, latestAuthorizedOverwrite);
                                switch (action) {
                                    case REUSE_EXISTING -> {
                                        // 复用须以内容核验为准，绝不把新输入的指纹/大小登记到内容不同或未核验的旧文件上。
                                        if (!Boolean.TRUE.equals(contentMatches) && !contentMatches(target, destination, input, hash)) {
                                            throw PublicationStageException.readbackMismatch(
                                                    "目标现有文件内容与本次输入不一致，不能按当前文件指纹复用，请选择覆盖、另存或跳过");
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
                                        // 覆盖：本地走同目录原子替换；远端先上传核验暂存并记录定位，再删已授权旧目标并改名，不生成 .umc-backup-*。
                                        stage = uploadStageFor(command);
                                        if (adapter.isLocalZeroCopy()) {
                                            if (ownership.isOwnedPreviousOriginal()) {
                                                replacingOwnedOriginal = ownership.ownedOriginalId();
                                                staged = beginOwnedOriginalReplacement(command, target, plannedDestination, context, hash, size);
                                            } else {
                                                staged = beginPublication(command, target, plannedDestination, plannedDestination, context, hash, size, null, null);
                                            }
                                            UUID intent = staged;
                                            destination = adapter.publishWithLocator(target, input, plannedDestination,
                                                    locator -> rememberPublishedLocator(intent, locator));
                                            stage = PublicationStageException.Stage.READBACK_VERIFY;
                                            if (!contentMatches(target, destination, input, hash))
                                                throw PublicationStageException.readbackMismatch("覆盖目标内容与本次输入不一致（内容冲突，需人工确认）");
                                        } else {
                                            var replaced = RemoteSafeReplacement.replaceRemote(
                                                    adapter, target, plannedDestination, displayName, input, hash, size,
                                                    RemoteSafeReplacement.ExpectedTarget.of(destination, infoOpt),
                                                    context, command, jdbc, transactions, trash,
                                                    addr -> contentMatches(target, addr, input, hash),
                                                    (stagingPlanned, intentId) -> adapter.publishWithAttemptToken(
                                                            target, input, stagingPlanned, intentId.toString(),
                                                            locator -> rememberPublishedLocator(intentId, locator)));
                                            if (ownership.isOwnedPreviousOriginal()) {
                                                replacingOwnedOriginal = ownership.ownedOriginalId();
                                            }
                                            reconciledLostReceipt = replaced.intentId();
                                            destination = replaced.canonicalDestination();
                                            stage = PublicationStageException.Stage.READBACK_VERIFY;
                                        }
                                    }
                                    case KEEP_BOTH -> {
                                        String existingSibling = findExistingOwnedSibling(adapter, target, plannedDestination, context, command, input, hash);
                                        if (existingSibling != null) {
                                            destination = existingSibling;
                                            displayName = VfsFileUtils.extractFileName(existingSibling);
                                        } else {
                                            String uniquePlanned = uniqueSiblingDestination(adapter, target, plannedDestination);
                                            displayName = VfsFileUtils.extractFileName(uniquePlanned);
                                            staged = beginPublication(command, target, uniquePlanned, uniquePlanned, context, hash, size, null, null);
                                            stage = uploadStageFor(command);
                                            UUID intent = staged;
                                            destination = adapter.publishWithAttemptToken(target, input, uniquePlanned, intent.toString(),
                                                    locator -> rememberPublishedLocator(intent, locator));
                                            stage = PublicationStageException.Stage.READBACK_VERIFY;
                                            if (!contentMatches(target, destination, input, hash))
                                                throw PublicationStageException.readbackMismatch("另存目标内容与本次输入不一致（内容冲突，需人工确认）");
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    String actual=existingHash(target,destination,input,hash);
                    AssetFile prior=replacementOwner(context,target,destination,command,actual);
                    replacing=prior.getId();
                    staged=beginPublication(command,target,destination,plannedDestination,context,hash,size,replacing,actual);
                    stage=uploadStageFor(command);
                    if (!hash.equals(actual)) {
                        UUID intent = staged;
                        destination=adapter.publishWithLocator(target,input,destination,locator->rememberPublishedLocator(intent,locator));
                    }
                    stage=PublicationStageException.Stage.READBACK_VERIFY;
                    if (!contentMatches(target,destination,input,hash))
                        throw PublicationStageException.readbackMismatch("更新目标内容与本次输入不一致（内容冲突，需人工确认）");
                }
            } else {
                // A missing physical object does not erase another record's ownership.
                // Validate existing associations before the first upload, not after it.
                replacing=missingTargetOwner(context,target,destination,command,hash);
                var swapped = replacing == null && !adapter.isLocalZeroCopy()
                        ? RemoteSafeReplacement.tryCompleteInterruptedSwap(
                                adapter, target, plannedDestination, displayName, input, hash,
                                context, command, jdbc, transactions,
                                addr -> contentMatches(target, addr, input, hash))
                        : null;
                if (swapped != null) {
                    reconciledLostReceipt = swapped.intentId();
                    destination = swapped.canonicalDestination();
                    stage = PublicationStageException.Stage.READBACK_VERIFY;
                } else {
                    // 优先按上次未确认发布意图的专属令牌因果对账：仅当远端存在携带该令牌且内容一致的
                    // 暂存对象时才定型并补登记，绝不凭时间窗口认领他人写入的同名同内容文件。
                    var reconciled = replacing == null
                            ? reconcileInterruptedAttempt(adapter, target, plannedDestination, destination, displayName, context, command, input, hash)
                            : null;
                    if (reconciled != null) {
                        reconciledLostReceipt = reconciled.intentId();
                        destination = reconciled.canonicalDestination();
                        stage = PublicationStageException.Stage.READBACK_VERIFY;
                        if (!contentMatches(target, destination, input, hash))
                            throw PublicationStageException.readbackMismatch("对账目标内容与本次输入不一致（内容冲突，需人工确认）");
                    } else {
                        staged=beginPublication(command,target,destination,plannedDestination,context,hash,size,replacing,null);
                        stage=uploadStageFor(command);
                        UUID intent = staged;
                        destination=adapter.publishWithAttemptToken(target,input,destination,intent.toString(),locator->rememberPublishedLocator(intent,locator));
                        stage=PublicationStageException.Stage.READBACK_VERIFY;
                        if (!contentMatches(target,destination,input,hash))
                            throw PublicationStageException.readbackMismatch("发布目标内容与本次输入不一致（内容冲突，需人工确认）");
                    }
                }
            }
            stage=PublicationStageException.Stage.REGISTRATION;
            UUID intent = staged;
            UUID priorId=replacing;
            UUID replacedOwnedId = replacingOwnedOriginal;
            UUID recoveredLostId=reconciledLostReceipt;
            MediaFormat format=MediaFormat.fromExtension(command.scheme()==SourceScheme.HTTP ? displayName : command.originalFileName());
            VfsFile result = VfsFileUtils.buildResult(target, destination, displayName,
                    format.getMimeType(), format, size);
            result.setContentHash(hash);
            String savedDestination=destination;
            new TransactionTemplate(transactions).executeWithoutResult(s -> {
                beforeOwnerLock.run();
                assets.lockContentOwner(context.assetId()).orElseThrow(() -> new IllegalStateException("作品不存在"));
                if(priorId!=null)jdbc.update("UPDATE asset_files SET remote_path=? WHERE id=? AND publication_state='UPDATING'",savedDestination,priorId);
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
                // Exact replay reuses its association, including DEMOTE attachments; it must not
                // create duplicate rows or undo a subsequent manual primary selection.
                // A conversion can consume new inputs yet produce identical bytes. Its existing
                // file row still needs the new input fingerprint so downloads become available.
                boolean refreshConversionInputs=context.conversionInputHash()!=null
                        && command.targetEntity()==TargetEntityType.ASSET_FILE
                        && (command.targetRole()==AssetRole.EPUB_CONVERTED || command.targetRole()==AssetRole.CONVERTED_DOCUMENT);
                if (!updatedOwnedOriginal && (refreshConversionInputs || !owned(context, target.getId(), savedDestination, hash, command)))
                    handler.savePublication(command, result, context);
                files.flush();
                attachments.flush();
                // 登记成功即退休本批证据行：本次 STAGED 与中断遗留的同键 STAGED/PENDING 一并转 RETAINED，
                // 避免后续重试重复消费同一份中断证据。
                // 本次意图行按 id 退休：其 owner 列可能已被同事务内的归属转移（beforeOwnerLock，
                // 见 TaskImageStagingService.transfer）改写，按 id 才能稳定覆盖两种状态。
                if (intent != null) jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE id=? AND status='STAGED'", intent);
                if (recoveredLostId != null) jdbc.update(
                        "UPDATE trash_files SET file_path=?, publication_locator_confirmed=true, status='RETAINED' WHERE id=? AND status IN ('STAGED','PENDING')",
                        savedDestination, recoveredLostId);
                // 中断遗留的同键 STAGED/PENDING 证据一并退休（本次意图行已按 id 转为 RETAINED，
                // 不在条件范围内），避免后续重试重复消费同一份中断证据。
                jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE publication_owner_asset_id=? AND publication_owner_version_id IS NOT DISTINCT FROM ? AND publication_role=? AND storage_node_id=? AND file_path=? AND expected_content_hash=? AND source=? AND publication_locator_confirmed AND status IN ('STAGED','PENDING')",
                        context.assetId(),context.versionId(),command.targetRole().name(),target.getId(),savedDestination,hash,ManagedResourceCleanup.ARTIFACT);
            });
            return result;
        } catch (RuntimeException failure) {
            if (staged != null) {
                UUID intent = staged;
                UUID priorId=replacing;
                try { new TransactionTemplate(transactions).executeWithoutResult(s -> {
                    jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'", intent);
                    if (priorId!=null) jdbc.update("UPDATE asset_files SET publication_state='UPDATE_FAILED' WHERE id=?",priorId);
                }); }
                catch (RuntimeException unavailable) { /* durable STAGED locator survives for startup recovery */ }
            }
            if (stageExempt(failure)) throw failure;
            // 登记事务里的 IllegalStateException（归属/版本冲突等）与数据库异常已有精确语义
            // 和透传合同（调用方按类型裁决），原样透传；只给真正意外的失败补「登记失败」阶段。
            if (stage==PublicationStageException.Stage.REGISTRATION
                    && (failure instanceof IllegalStateException
                        || failure instanceof org.springframework.dao.DataAccessException)) throw failure;
            PublicationStageException.Stage effectiveStage = resolveFailureStage(stage, failure);
            throw PublicationStageException.of(effectiveStage,failure);
        }
    }

    private void rememberPublishedLocator(UUID intent,String destination) {
        int updated=jdbc.update("UPDATE trash_files SET file_path=?, publication_locator_confirmed=true WHERE id=? AND status IN ('STAGED','PENDING')",destination,intent);
        if(updated!=1)throw new IllegalStateException("发布对象地址未能记录");
    }

    /** 语义明确（归属保护/冲突待确认/跳过/容量/取消/自动封面锁定/已阶段化）的异常按原样透传，绝不二次包装。 */
    private static boolean stageExempt(RuntimeException failure) {
        return failure instanceof ExistingTargetProtectedException
                || failure instanceof TargetConflictPendingException
                || failure instanceof TargetConflictSkippedException
                || failure instanceof com.unifiedmedia.cms.pipeline.run.PipelineCancellationException
                || failure instanceof java.util.concurrent.CancellationException
                || failure instanceof PublicationStageException
                || failure instanceof com.unifiedmedia.cms.exception.InsufficientStorageException
                || failure instanceof com.unifiedmedia.cms.content.BookVersionAttachmentService.AutomaticImageLockedException;
    }

    private enum ConflictAction { REUSE_EXISTING, OVERWRITE, KEEP_BOTH, SKIP, ASK }

    private static ConflictAction resolveConflictAction(
            TargetConflictPolicy policy, TargetConflictChoice userChoice, long incomingSize, java.time.Instant incomingModifiedAt,
            java.util.Optional<StorageAdapter.ExistingTargetInfo> infoOpt, boolean latestAuthorizedOverwrite) {
        if (userChoice != null) {
            return switch (userChoice) {
                case REUSE_EXISTING -> ConflictAction.REUSE_EXISTING;
                case OVERWRITE -> ConflictAction.OVERWRITE;
                case KEEP_BOTH -> ConflictAction.KEEP_BOTH;
                case SKIP -> ConflictAction.SKIP;
            };
        }
        return switch (policy) {
            case ASK -> ConflictAction.ASK;
            case SKIP -> ConflictAction.SKIP;
            case OVERWRITE -> ConflictAction.OVERWRITE;
            case LATEST -> latestAuthorizedOverwrite ? ConflictAction.OVERWRITE : ConflictAction.ASK;
            case LARGER -> {
                if (infoOpt.isEmpty() || infoOpt.get().size() < 0) yield ConflictAction.ASK;
                yield incomingSize > infoOpt.get().size() ? ConflictAction.OVERWRITE : ConflictAction.SKIP;
            }
            case NEWER -> {
                if (infoOpt.isEmpty() || infoOpt.get().lastModified() == null || incomingModifiedAt == null) yield ConflictAction.ASK;
                yield incomingModifiedAt.isAfter(infoOpt.get().lastModified()) ? ConflictAction.OVERWRITE : ConflictAction.SKIP;
            }
        };
    }

    /**
     * 来源文件真实修改时间：优先使用来源存储上报的 {@code sourceModifiedAt}；
     * 若未显式传入且来源是本地零拷贝文件才读取文件修改时间，绝不用下载到沙箱的临时副本创建时间充当来源修改时间。
     */
    private java.time.Instant resolveIncomingModifiedAt(PublicationOwner context, Path input, VfsSaveCommand command) {
        if (context != null && context.sourceModifiedAt() != null) {
            return context.sourceModifiedAt();
        }
        if (command != null && command.scheme() == SourceScheme.VFS && resolver != null) {
            try {
                VfsFile source = resolver.resolve(command.source());
                if (source != null) {
                    if (source.getLastModifiedTime() != null && source.getLastModifiedTime() > 0) {
                        return java.time.Instant.ofEpochMilli(source.getLastModifiedTime());
                    }
                    if ("LOCAL".equalsIgnoreCase(source.getProviderType()) && source.getRemotePath() != null) {
                        return safeLastModified(Path.of(source.getRemotePath()));
                    }
                }
            } catch (RuntimeException ignored) { /* 来源时间拿不到时返回 null，由 NEWER 走 ASK */ }
        }
        return null;
    }

    private static java.time.Instant safeLastModified(Path path) {
        try { return path != null && Files.isRegularFile(path) ? Files.getLastModifiedTime(path).toInstant() : null; }
        catch (Exception ignored) { return null; }
    }

    private boolean isReferencedByOtherInDb(UUID nodeId, String address) {
        Long referenced = jdbc.queryForObject(
                "SELECT (SELECT count(*) FROM asset_files WHERE remote_path=? AND storage_node_id=?) "
                        + "+ (SELECT count(*) FROM asset_attachments WHERE relative_path=? AND storage_node_id=?)",
                Long.class, address, nodeId, address, nodeId);
        return referenced != null && referenced > 0;
    }

    static boolean targetChangedSinceSnapshot(
            TargetConflictPendingException.ConflictSnapshot snapshot,
            String currentCanonicalDestination,
            java.util.Optional<StorageAdapter.ExistingTargetInfo> infoOpt) {
        if (snapshot == null) return false;
        String liveIdentity = infoOpt.map(StorageAdapter.ExistingTargetInfo::objectIdentity)
                .filter(s -> !s.isBlank())
                .orElse(currentCanonicalDestination);
        if (snapshot.canonicalDestination() != null && !snapshot.canonicalDestination().isBlank()) {
            if (liveIdentity == null || liveIdentity.isBlank()
                    || !snapshot.canonicalDestination().equals(liveIdentity)) {
                return true;
            }
        }
        if (snapshot.existingSize() >= 0) {
            if (infoOpt.isEmpty() || infoOpt.get().size() != snapshot.existingSize()) return true;
        }
        if (snapshot.existingModifiedAt() != null && !snapshot.existingModifiedAt().isBlank()) {
            if (infoOpt.isEmpty() || infoOpt.get().lastModified() == null) return true;
            if (!snapshot.existingModifiedAt().equals(infoOpt.get().lastModified().toString())) return true;
        }
        return false;
    }

    static String stagingReplacementDestination(String plannedDestination, UUID intentId) {
        int slash = plannedDestination.lastIndexOf('/');
        String dir = slash >= 0 ? plannedDestination.substring(0, slash + 1) : "";
        String name = slash >= 0 ? plannedDestination.substring(slash + 1) : plannedDestination;
        String suffix = intentId == null ? UUID.randomUUID().toString().substring(0, 8) : intentId.toString().substring(0, 8);
        return dir + ".umc-replace-" + suffix + "-" + name;
    }

    private String findExistingOwnedSibling(
            StorageAdapter adapter, StorageNode target, String plannedDestination,
            PublicationOwner context, VfsSaveCommand command, Path input, String hash) {
        int slash = plannedDestination.lastIndexOf('/');
        String dir = slash >= 0 ? plannedDestination.substring(0, slash + 1) : "";
        String name = slash >= 0 ? plannedDestination.substring(slash + 1) : plannedDestination;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i <= 99; i++) {
            String candidate = dir + stem + " (" + i + ")" + ext;
            String canonical = adapter.canonicalPath(target, candidate);
            if (!adapter.exists(target, canonical)) continue;
            if ((owned(context, target.getId(), canonical, hash, command)
                    || interruptedPublicationEvidence(context, target.getId(), canonical, command, hash))
                    && contentMatches(target, canonical, input, hash)) {
                return canonical;
            }
        }
        return null;
    }

    static String uniqueSiblingDestination(StorageAdapter adapter, StorageNode target, String plannedDestination) {
        int slash = plannedDestination.lastIndexOf('/');
        String dir = slash >= 0 ? plannedDestination.substring(0, slash + 1) : "";
        String name = slash >= 0 ? plannedDestination.substring(slash + 1) : plannedDestination;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i <= 99; i++) {
            String candidate = dir + stem + " (" + i + ")" + ext;
            String canonical = adapter.canonicalPath(target, candidate);
            if (!adapter.exists(target, canonical)) return candidate;
        }
        throw new ExistingTargetProtectedException();
    }

    /**
     * 中断发布的落地证据（2026-11-23 修复轮）：同一作品/版本/角色/节点/地址/输入指纹的
     * 发布返回的对象地址已持久化，且该意图仍未完成登记。计划路径或已退休记录不构成对象归属。
     */
    private static PublicationStageException.Stage uploadStageFor(VfsSaveCommand command) {
        if (command.targetRole() == AssetRole.ORIGINAL_SOURCE) return PublicationStageException.Stage.UPLOAD_ORIGINAL;
        if (command.targetRole() == AssetRole.COVER) return PublicationStageException.Stage.PUBLISH_COVER;
        return PublicationStageException.Stage.TARGET_UPLOAD;
    }

    private static PublicationStageException.Stage resolveFailureStage(
            PublicationStageException.Stage current, RuntimeException failure) {
        if (failure instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException provider) {
            return switch (provider.operation()) {
                case CHECK_DIRECTORY -> PublicationStageException.Stage.CHECK_DIRECTORY;
                case CREATE_DIRECTORY -> PublicationStageException.Stage.CREATE_DIRECTORY;
                case VERIFY_TARGET -> PublicationStageException.Stage.READBACK_VERIFY;
                case UPLOAD, NONE -> current;
            };
        }
        return current;
    }

    private record ReconciledAttempt(UUID intentId, String canonicalDestination) {}

    /**
     * 中断发布后的跨重试因果对账：
     * 1. 优先按已落库的对象 ID（publication_locator_confirmed=true）找回同一对象（覆盖“ID 已保存但改名失败”）；
     * 2. 未落库对象 ID 时，再按本次发布意图的专属 attemptToken 找回暂存对象，找回后先落库对象 ID 再改名；
     * 3. 绝不凭时间窗口认领他人写入的同名同内容文件。
     */
    private ReconciledAttempt reconcileInterruptedAttempt(
            StorageAdapter adapter, StorageNode target, String plannedDestination, String canonicalDestination,
            String displayName, PublicationOwner context, VfsSaveCommand command, Path input, String hash) {
        var rows = jdbc.queryForList(
                "SELECT id, file_path, publication_locator_confirmed, move_target_path FROM trash_files WHERE publication_owner_asset_id=? "
                        + "AND publication_owner_version_id IS NOT DISTINCT FROM ? AND publication_role=? "
                        + "AND storage_node_id=? AND expected_content_hash=? AND source=? "
                        + "AND status IN ('STAGED','PENDING') ORDER BY publication_locator_confirmed DESC, created_at DESC",
                context.assetId(), context.versionId(), command.targetRole().name(),
                target.getId(), hash, ManagedResourceCleanup.ARTIFACT);
        for (var row : rows) {
            Object rawId = row.get("id");
            if (!(rawId instanceof UUID intentId)) continue;
            String recordedPath = row.get("file_path") == null ? null : row.get("file_path").toString();
            if (recordedPath == null || recordedPath.isBlank()) continue;
            boolean confirmed = Boolean.TRUE.equals(row.get("publication_locator_confirmed"));
            String recordedPlanned = RemoteSafeReplacement.stripReplacePrefix(
                    row.get("move_target_path") == null ? null : row.get("move_target_path").toString());
            if (!RemoteSafeReplacement.matchesTargetDirectoryAndName(
                    adapter, target, plannedDestination, displayName, recordedPlanned, recordedPath, confirmed)) {
                continue;
            }
            if (!confirmed) {
                boolean pathMatches = recordedPath.equals(plannedDestination) || recordedPath.equals(canonicalDestination);
                if (!pathMatches) {
                    try {
                        pathMatches = canonicalDestination.equals(adapter.canonicalPath(target, recordedPath));
                    } catch (RuntimeException ignored) {
                        pathMatches = false;
                    }
                }
                if (!pathMatches) continue;
            }
            String confirmedLocator = confirmed ? recordedPath : null;
            java.util.function.Consumer<String> onIdentified = confirmed
                    ? null
                    : locator -> rememberPublishedLocator(intentId, locator);
            var recoveredPath = adapter.reconcileInterruptedUpload(
                    target, plannedDestination, input, intentId.toString(), confirmedLocator, onIdentified);
            if (recoveredPath.isPresent() && !recoveredPath.get().isBlank()) {
                return new ReconciledAttempt(intentId, recoveredPath.get());
            }
        }
        return null;
    }

    private boolean interruptedPublicationEvidence(PublicationOwner context,UUID node,String address,VfsSaveCommand command,String hash) {
        Long recovered=jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND publication_owner_version_id IS NOT DISTINCT FROM ? AND publication_role=? AND storage_node_id=? AND file_path=? AND expected_content_hash=? AND source=? AND publication_locator_confirmed AND status IN ('STAGED','PENDING')",
                Long.class,context.assetId(),context.versionId(),command.targetRole().name(),node,address,hash,ManagedResourceCleanup.ARTIFACT);
        return recovered!=null && recovered>0;
    }

    /**
     * 目标现存内容的核对：提供方能实时核对「同一份输入」时优先用凭据（该确切对象的
     * 实时摘要与大小，见 StorageAdapter#verifyContent 的合同），一致即等价于目标上就
     * 是这份输入；凭据核对不一致或提供方无法核对时，保留全量回读拿真实摘要，既有
     * 判定语义不变。
     */
    private String existingHash(StorageNode target,String address,Path input,String hash) {
        var adapter=adapters.getAdapter(target.getProviderType());
        var verified=adapter.verifyContent(target,address,input);
        if(verified.orElse(false))return hash;
        String actual=hashAt(target,address);
        if(verified.isPresent()&&hash.equals(actual))
            throw PublicationStageException.readbackMismatch("存储校验与回读结果不一致，请核对目标文件");
        return actual;
    }

    /** 发布校验：提供方实时凭据优先；无凭据时全量回读。绝不因提供方无法核对而放松校验。 */
    private boolean contentMatches(StorageNode target,String address,Path input,String hash) {
        var verified=adapters.getAdapter(target.getProviderType()).verifyContent(target,address,input);
        if (verified.isPresent()) return verified.get();
        return hash.equals(hashAt(target,address));
    }

    private UUID beginOwnedOriginalReplacement(VfsSaveCommand command, StorageNode target, String destination,
            PublicationOwner context, String hash, long size) {
        return new TransactionTemplate(transactions).execute(s -> {
            assets.lockContentOwner(context.assetId()).orElseThrow(() -> new IllegalStateException("作品不存在"));
            var ownership = RemoteSafeReplacement.inspectTargetOwnership(
                    jdbc, target.getId(), destination, context, command.targetRole());
            if (!ownership.isOwnedPreviousOriginal()) {
                throw new ExistingTargetProtectedException();
            }
            return trash.saveAndFlush(TrashFile.builder().storageNode(target)
                    .source(ManagedResourceCleanup.ARTIFACT).status("STAGED").filePath(destination)
                    .moveTargetPath(destination)
                    .fileSize(size).expectedContentHash(hash).publicationOwnerAssetId(context.assetId())
                    .publicationOwnerVersionId(context.versionId()).publicationRole(command.targetRole().name()).build()).getId();
        });
    }

    private UUID beginPublication(VfsSaveCommand command,StorageNode target,String destination,
            String plannedDestination,PublicationOwner context,String hash,long size,UUID prior,String previousHash) {
        return new TransactionTemplate(transactions).execute(s -> {
            assets.lockContentOwner(context.assetId()).orElseThrow(()->new IllegalStateException("作品不存在"));
            if (prior!=null) {
                // Recheck after taking the owner lock: the earlier read was only preparation.
                AssetFile current=previousHash==null ? associationOwner(context,target,destination,command)
                        : replacementOwner(context,target,destination,command,previousHash);
                if (!prior.equals(current.getId()) || jdbc.update("UPDATE asset_files SET publication_state='UPDATING' WHERE id=? AND asset_id=?",prior,context.assetId())!=1)
                    throw new ExistingTargetProtectedException();
            } else missingTargetOwner(context,target,destination,command,hash);
            return trash.saveAndFlush(TrashFile.builder().storageNode(target)
                    .source(ManagedResourceCleanup.ARTIFACT).status("STAGED").filePath(destination)
                    .moveTargetPath(plannedDestination)
                    .fileSize(size).expectedContentHash(hash).publicationOwnerAssetId(context.assetId())
                    .publicationOwnerVersionId(context.versionId()).publicationRole(command.targetRole().name()).build()).getId();
        });
    }

    private AssetFile replacementOwner(PublicationOwner context,StorageNode node,String address,VfsSaveCommand command,String actual) {
        AssetFile prior=associationOwner(context,node,address,command);
        // A retry can accept bytes from its own interrupted operation, never an
        // arbitrary changed file merely because the address is still in our DB.
        Long recovered=jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND publication_owner_version_id IS NOT DISTINCT FROM ? AND publication_role=? AND storage_node_id=? AND file_path=? AND expected_content_hash=? AND source=? AND publication_locator_confirmed AND status IN ('STAGED','PENDING','RETAINED')",
                Long.class,context.assetId(),context.versionId(),command.targetRole().name(),node.getId(),address,actual,ManagedResourceCleanup.ARTIFACT);
        if (actual==null || (!actual.equals(prior.getContentHash()) && (recovered==null || recovered==0))) throw new ExistingTargetProtectedException();
        return prior;
    }

    private AssetFile associationOwner(PublicationOwner context,StorageNode node,String address,VfsSaveCommand command) {
        if (command.targetEntity()!=TargetEntityType.ASSET_FILE || (command.targetRole()!=AssetRole.EPUB_CONVERTED
                && command.targetRole()!=AssetRole.CONVERTED_DOCUMENT)) throw new ExistingTargetProtectedException();
        var rows=files.findAllByRemotePathAndStorageNodeId(address,node.getId());
        if (rows.size()!=1) throw new ExistingTargetProtectedException();
        var prior=rows.get(0);
        if (!context.assetId().equals(prior.getAssetId()) || !java.util.Objects.equals(context.versionId(),prior.getContentVersionId())
                || !java.util.Objects.equals(prior.getPublicationPurpose(),context.versionId()==null ? null : "CONVERSION")
                || prior.getMediaDetails()==null || !command.targetRole().name().equals(prior.getMediaDetails().get("assetRole")))
            throw new ExistingTargetProtectedException();
        Long others=jdbc.queryForObject("SELECT (SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path=? AND id<>?) + (SELECT count(*) FROM asset_attachments WHERE storage_node_id=? AND relative_path=?)",
                Long.class,node.getId(),address,prior.getId(),node.getId(),address);
        if (others==null || others!=0) throw new ExistingTargetProtectedException();
        return prior;
    }

    private UUID missingTargetOwner(PublicationOwner context,StorageNode node,String address,VfsSaveCommand command,String hash) {
        Long referenced=jdbc.queryForObject("SELECT (SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path=?) + (SELECT count(*) FROM asset_attachments WHERE storage_node_id=? AND relative_path=?)",
                Long.class,node.getId(),address,node.getId(),address);
        if (referenced!=null && referenced==0) return null;
        if (command.targetEntity()==TargetEntityType.ASSET_FILE && (command.targetRole()==AssetRole.EPUB_CONVERTED
                || command.targetRole()==AssetRole.CONVERTED_DOCUMENT))
            return associationOwner(context,node,address,command).getId();
        if (owned(context,node.getId(),address,hash,command) && referenced!=null && referenced==1) return null;
        throw new ExistingTargetProtectedException();
    }

    private boolean owned(PublicationOwner context, UUID node, String address, String hash, VfsSaveCommand command) {
        if (command.targetEntity() == TargetEntityType.ASSET_FILE && command.targetRole() == AssetRole.ORIGINAL_SOURCE) {
            Long count = jdbc.queryForObject(
                    "SELECT count(*) FROM asset_files WHERE publication_state='VALID' AND asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'=? AND publication_purpose IS NULL AND (content_version_id IS NULL OR content_version_id=?)",
                    Long.class, context.assetId(), node, address, hash, command.targetRole().name(), context.versionId());
            return count != null && count == 1;
        }
        boolean conversion=command.targetRole()==AssetRole.EPUB_CONVERTED || command.targetRole()==AssetRole.CONVERTED_DOCUMENT;
        UUID version=conversion ? context.versionId() : null;
        Long count = command.targetEntity() == TargetEntityType.ASSET_FILE
                ? jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE publication_state='VALID' AND asset_id=? AND storage_node_id=? AND remote_path=? AND content_hash=? AND media_details->>'assetRole'=? AND content_version_id IS NOT DISTINCT FROM ? AND publication_purpose IS NOT DISTINCT FROM ?",
                    Long.class, context.assetId(), node, address, hash, command.targetRole().name(), version, version==null ? null : "CONVERSION")
                : jdbc.queryForObject("SELECT count(*) FROM asset_attachments a WHERE asset_id=? AND storage_node_id=? AND relative_path=? AND content_hash=? AND attachment_role=? AND (?::uuid IS NULL OR EXISTS(SELECT 1 FROM version_attachments va WHERE va.attachment_id=a.id AND va.version_id=?))",
                    Long.class, context.assetId(), node, address, hash, command.targetRole().name(),context.versionId(),context.versionId());
        return count != null && count == 1;
    }

    private boolean sameOriginalSource(VfsSaveCommand command,StorageNode target,String destination) {
        if (command.scheme()!=SourceScheme.VFS || command.targetRole()!=AssetRole.ORIGINAL_SOURCE) return false;
        VfsFile source=resolver.resolve(command.source());
        if (source==null) return false;
        StorageNode node=nodes.findById(source.getStorageNodeId()).orElseThrow(()->new IllegalStateException("来源连接不存在"));
        return adapters.sameResource(node,source.getRemotePath(),target,destination);
    }

    private String hashAt(StorageNode node, String address) {
        Path copy = null;
        try {
            copy = adapters.getAdapter(node.getProviderType()).downloadToSandbox(node, VfsFile.builder()
                    .storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(address)
                    .build(), UUID.randomUUID().toString());
            return DigestUtil.computeContentHash(copy);
        } finally { if (copy != null) temporary.releaseFile(copy); }
    }
}
