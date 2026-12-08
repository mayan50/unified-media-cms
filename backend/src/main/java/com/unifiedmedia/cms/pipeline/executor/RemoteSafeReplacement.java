package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy;
import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Predicate;

/**
 * 远端存储覆盖协作器（COPY 与 MOVE 共用，针对已授权丢弃的同名旧目标，不产生 {@code .umc-backup-*}）：
 * <ol>
 *   <li>严格按「目标父目录 + 最终文件名」匹配并接续未完成替换意图，防止同书多目录整理串用中断记录；</li>
 *   <li>先上传并核验暂存新对象（{@code .umc-replace-...}）并持久记录对象定位器，此时不触碰旧目标；</li>
 *   <li>删除旧目标前实时复核目标对象（覆盖人工确认与自动策略）：对准最初通过策略判断的那一个对象，
 *       若暂存上传期间目标已被换掉或被其他作品引用，则按策略重新判断或转为待确认，绝不用旧判断直接删除新出现的文件；</li>
 *   <li>删除旧目标后将新对象改名为最终文件名，并严格核验「最终文件名确实指向本次新对象且内容一致」才允许落库登记；
 *       若改名未生效或最终名查不到，则保持待重试且零登记，下次重试接续同一新对象，零重传、只登记一次。</li>
 * </ol>
 */
final class RemoteSafeReplacement {

    static final String REPLACE_TARGET_PREFIX = "REPLACE:";

    record ReplaceResult(UUID intentId, String canonicalDestination) {}

    /** 最初通过策略判断的目标对象特征（用于暂存上传完成后删除前的二次复核）。 */
    record ExpectedTarget(String canonicalDestination, long size, Instant lastModified) {
        static ExpectedTarget of(String canonicalDestination, Optional<StorageAdapter.ExistingTargetInfo> infoOpt) {
            String identity = infoOpt.map(StorageAdapter.ExistingTargetInfo::objectIdentity)
                    .filter(s -> !s.isBlank())
                    .orElse(canonicalDestination);
            long sz = infoOpt.map(StorageAdapter.ExistingTargetInfo::size).orElse(-1L);
            Instant mod = infoOpt.map(StorageAdapter.ExistingTargetInfo::lastModified).orElse(null);
            return new ExpectedTarget(identity, sz, mod);
        }
    }

    private RemoteSafeReplacement() {}

    static ReplaceResult replaceRemote(
            StorageAdapter adapter,
            StorageNode target,
            String plannedDestination,
            String displayName,
            Path input,
            String hash,
            long size,
            ExpectedTarget initialTarget,
            PublicationOwner context,
            VfsSaveCommand command,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            TrashFileRepository trash,
            Predicate<String> contentVerifier,
            BiFunction<String, UUID, String> stagedUploader) {

        UUID intentId = null;
        String stagedRemote = null;

        // ── 0. 按目标目录 + 最终文件名查找并接续上次中断的替换意图（零重传，绝不跨目录接错） ──
        var liveInitial = adapter.inspectExistingTarget(target, plannedDestination, input);
        String initialFinal = liveInitial.map(StorageAdapter.ExistingTargetInfo::objectIdentity)
                .filter(s -> !s.isBlank())
                .orElseGet(() -> adapter.canonicalPath(target, plannedDestination));

        var priorRows = queryOpenIntents(jdbc, context, command, target.getId(), hash);
        for (var row : priorRows) {
            if (!(row.get("id") instanceof UUID rowId)) continue;
            String recordedPath = asString(row.get("file_path"));
            boolean confirmed = Boolean.TRUE.equals(row.get("publication_locator_confirmed"));
            String recordedPlanned = stripReplacePrefix(asString(row.get("move_target_path")));

            if (!matchesTargetDirectoryAndName(adapter, target, plannedDestination, displayName, recordedPlanned, recordedPath, confirmed)) {
                continue;
            }

            if (confirmed && recordedPath != null && adapter.exists(target, recordedPath) && contentVerifier.test(recordedPath)) {
                if (recordedPath.equals(initialFinal) && liveInitial.isPresent()) {
                    // 上次改名已在服务端生效且最终名已核验指向本对象
                    return new ReplaceResult(rowId, recordedPath);
                }
                intentId = rowId;
                stagedRemote = recordedPath;
                break;
            }
            if (!confirmed) {
                String stagingPlanned = VerifiedFilePublication.stagingReplacementDestination(plannedDestination, rowId);
                var recovered = adapter.reconcileInterruptedUpload(
                        target, stagingPlanned, input, rowId.toString(), null,
                        locator -> rememberLocator(jdbc, rowId, locator));
                if (recovered.isPresent() && !recovered.get().isBlank() && contentVerifier.test(recovered.get())) {
                    intentId = rowId;
                    stagedRemote = recovered.get();
                    break;
                }
            }
        }

        // ── 1. 若无已核验的暂存新对象，先上传暂存并核验、记录定位器（此时旧目标完全未动） ──
        if (stagedRemote == null) {
            UUID createdId = beginReplaceIntent(transactions, trash, target, plannedDestination, context, command, hash, size);
            intentId = createdId;
            String stagingPlanned = VerifiedFilePublication.stagingReplacementDestination(plannedDestination, createdId);
            jdbc.update("UPDATE trash_files SET file_path=? WHERE id=? AND status='STAGED'", stagingPlanned, createdId);
            try {
                stagedRemote = stagedUploader.apply(stagingPlanned, createdId);
                if (!contentVerifier.test(stagedRemote)) {
                    markPending(transactions, jdbc, createdId);
                    throw PublicationStageException.readbackMismatch("覆盖暂存内容与本次输入不一致，已保留原目标文件");
                }
            } catch (RuntimeException failure) {
                markPending(transactions, jdbc, createdId);
                throw failure;
            }
        }

        // ── 2. 切换前实时复核目标对象（人工确认与自动策略均覆盖），对准最初通过判断的那一个对象再删 ──
        var liveInfo = adapter.inspectExistingTarget(target, plannedDestination, input);
        String currentFinal = liveInfo.map(StorageAdapter.ExistingTargetInfo::objectIdentity)
                .filter(s -> !s.isBlank())
                .orElseGet(() -> adapter.canonicalPath(target, plannedDestination));
        boolean finalPresent = liveInfo.isPresent() || (currentFinal != null && !currentFinal.isBlank() && adapter.exists(target, currentFinal));

        if (finalPresent && stagedRemote.equals(currentFinal)
                && verifyPromotedFinal(adapter, target, plannedDestination, input, stagedRemote, contentVerifier) != null) {
            return new ReplaceResult(intentId, currentFinal);
        }

        if (finalPresent) {
            // 并发保护：核对数据库归属与共享引用；若被其他作品或附件引用则绝不可删除。
            // LATEST 仅允许覆盖当前作品独占的旧原件（且下面仍会核对目标未在暂存期间被替换）。
            TargetOwnership liveOwnership = inspectTargetOwnership(jdbc, target.getId(), currentFinal, context, command.targetRole());
            boolean blockedByDb = liveOwnership.isSharedOrOther()
                    || (liveOwnership.isOwnedPreviousOriginal() && context.conflictPolicy() != TargetConflictPolicy.LATEST);
            if (blockedByDb) {
                markPending(transactions, jdbc, intentId);
                throw new VerifiedFilePublication.ExistingTargetProtectedException();
            }
            if (context.conflictChoice() != null && context.conflictSnapshot() != null) {
                if (VerifiedFilePublication.targetChangedSinceSnapshot(context.conflictSnapshot(), currentFinal, liveInfo)) {
                    markPending(transactions, jdbc, intentId);
                    throw pendingConflict(target, plannedDestination, currentFinal, displayName, hash, size, context.sourceModifiedAt(), liveInfo);
                }
            } else if (targetChangedFromInitial(initialTarget, currentFinal, liveInfo)) {
                // 自动策略在暂存上传期间遇到目标变化：绝不用旧判断直接删除新出现的文件！
                // 保留已核验暂存对象（PENDING），按当前策略对新目标重新判断：
                // - LARGER/NEWER 若新目标不再满足覆盖条件（更大/更新）→ 明确 SKIP；
                // - LATEST/OVERWRITE 及其余变化（目标已变为未知/新出现文件）→ 转为 ASK 等待用户针对新对象确认。
                markPending(transactions, jdbc, intentId);
                TargetConflictPolicy policy = context.conflictPolicy();
                if (policy == TargetConflictPolicy.LARGER) {
                    if (liveInfo.isPresent() && liveInfo.get().size() >= 0 && size <= liveInfo.get().size()) {
                        throw new TargetConflictSkippedException(currentFinal);
                    }
                } else if (policy == TargetConflictPolicy.NEWER) {
                    Instant inputMod = context.sourceModifiedAt();
                    if (liveInfo.isPresent() && liveInfo.get().lastModified() != null && inputMod != null
                            && !inputMod.isAfter(liveInfo.get().lastModified())) {
                        throw new TargetConflictSkippedException(currentFinal);
                    }
                }
                throw pendingConflict(target, plannedDestination, currentFinal, displayName, hash, size, context.sourceModifiedAt(), liveInfo);
            }
            try {
                adapter.delete(target, currentFinal);
            } catch (RuntimeException deleteFailure) {
                markPending(transactions, jdbc, intentId);
                throw deleteFailure;
            }
        }

        // ── 3. 将已核验的新对象改名为最终文件名（改名报错时先探测是否响应丢失已落地；否则留待重试接续） ──
        String finalDest = null;
        try {
            adapter.rename(target, stagedRemote, displayName);
        } catch (RuntimeException renameFailure) {
            String probed = verifyPromotedFinal(adapter, target, plannedDestination, input, stagedRemote, contentVerifier);
            if (probed != null) {
                finalDest = probed;
            } else {
                markPending(transactions, jdbc, intentId);
                throw renameFailure;
            }
        }

        // ── 4. 严格核验最终文件名确实指向本次新对象且内容一致；查不到绝不回退暂存路径，保持待重试且零登记 ──
        if (finalDest == null) {
            finalDest = verifyPromotedFinal(adapter, target, plannedDestination, input, stagedRemote, contentVerifier);
        }
        if (finalDest == null) {
            markPending(transactions, jdbc, intentId);
            throw PublicationStageException.readbackMismatch("覆盖改名后未能核验到最终文件名，已保留暂存对象待重试");
        }

        rememberLocator(jdbc, intentId, finalDest);
        return new ReplaceResult(intentId, finalDest);
    }

    /**
     * 当旧目标已删除但新对象改名失败、响应丢失、改名未生效或进程中断时，
     * 重试入口发现最终路径暂时不存在，由此按「目标目录 + 最终文件名」严格接续同一已核验新对象完成改名（零重传）。
     */
    static ReplaceResult tryCompleteInterruptedSwap(
            StorageAdapter adapter,
            StorageNode target,
            String plannedDestination,
            String displayName,
            Path input,
            String hash,
            PublicationOwner context,
            VfsSaveCommand command,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            Predicate<String> contentVerifier) {
        var priorRows = queryOpenIntents(jdbc, context, command, target.getId(), hash);
        for (var row : priorRows) {
            if (!(row.get("id") instanceof UUID rowId)) continue;
            String rawPlanned = asString(row.get("move_target_path"));
            if (rawPlanned == null || !rawPlanned.startsWith(REPLACE_TARGET_PREFIX)) {
                continue;
            }
            String recordedPlanned = stripReplacePrefix(rawPlanned);
            String recordedPath = asString(row.get("file_path"));
            boolean confirmed = Boolean.TRUE.equals(row.get("publication_locator_confirmed"));
            if (!matchesTargetDirectoryAndName(adapter, target, plannedDestination, displayName, recordedPlanned, recordedPath, confirmed)) {
                continue;
            }
            if (!confirmed || recordedPath == null || !adapter.exists(target, recordedPath) || !contentVerifier.test(recordedPath)) {
                continue;
            }
            // 若已在目标最终名（例如前次改名延迟可见或响应丢失），严格核验最终名后直接返回
            String alreadyPromoted = verifyPromotedFinal(adapter, target, plannedDestination, input, recordedPath, contentVerifier);
            if (alreadyPromoted != null) {
                rememberLocator(jdbc, rowId, alreadyPromoted);
                return new ReplaceResult(rowId, alreadyPromoted);
            }
            String finalDest = null;
            try {
                adapter.rename(target, recordedPath, displayName);
            } catch (RuntimeException renameFailure) {
                String probed = verifyPromotedFinal(adapter, target, plannedDestination, input, recordedPath, contentVerifier);
                if (probed == null) {
                    markPending(transactions, jdbc, rowId);
                    throw renameFailure;
                }
                finalDest = probed;
            }
            if (finalDest == null) {
                finalDest = verifyPromotedFinal(adapter, target, plannedDestination, input, recordedPath, contentVerifier);
            }
            if (finalDest == null) {
                markPending(transactions, jdbc, rowId);
                throw PublicationStageException.readbackMismatch("中断覆盖恢复后仍未能核验到最终文件名，保留暂存对象待重试");
            }
            rememberLocator(jdbc, rowId, finalDest);
            return new ReplaceResult(rowId, finalDest);
        }
        return null;
    }

    /** 对比上传前最初通过策略判断的目标与当前实时目标是否发生变化（对象 ID、大小、修改时间任一变化即为变更）。 */
    static boolean targetChangedFromInitial(
            ExpectedTarget initial,
            String currentCanonical,
            Optional<StorageAdapter.ExistingTargetInfo> liveInfo) {
        if (initial == null) return false;
        String liveIdentity = liveInfo.map(StorageAdapter.ExistingTargetInfo::objectIdentity)
                .filter(s -> !s.isBlank())
                .orElse(currentCanonical);
        if (initial.canonicalDestination() != null && !initial.canonicalDestination().isBlank()) {
            if (liveIdentity == null || liveIdentity.isBlank()
                    || !initial.canonicalDestination().equals(liveIdentity)) {
                return true;
            }
        }
        if (initial.size() >= 0) {
            if (liveInfo.isEmpty() || liveInfo.get().size() != initial.size()) return true;
        }
        if (initial.lastModified() != null) {
            if (liveInfo.isEmpty() || liveInfo.get().lastModified() == null
                    || !initial.lastModified().equals(liveInfo.get().lastModified())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 恢复绑定守卫：确认历史中断记录同时绑定到本次目标父目录和最终文件名，
     * 避免同一本书整理到同一网盘节点的两个目录时接错另一目录的中断对象。
     */
    static boolean matchesTargetDirectoryAndName(
            StorageAdapter adapter,
            StorageNode target,
            String plannedDestination,
            String displayName,
            String recordedPlanned,
            String recordedPath,
            boolean confirmed) {
        String targetDir = parentDirOf(plannedDestination);
        String canonicalTargetDir = canonicalDirOf(adapter, target, targetDir);

        if (recordedPlanned != null && !recordedPlanned.isBlank()) {
            String recordedLeaf = leafOf(recordedPlanned);
            if (!displayName.equals(recordedLeaf)) {
                return false;
            }
            String recordedDir = parentDirOf(recordedPlanned);
            if (!sameDirectory(adapter, target, targetDir, canonicalTargetDir, recordedDir)) {
                return false;
            }
        } else {
            if (recordedPath == null || recordedPath.isBlank()) return false;
            String recordedDir = parentDirOf(recordedPath);
            if (!sameDirectory(adapter, target, targetDir, canonicalTargetDir, recordedDir)) {
                return false;
            }
            if (!confirmed) {
                String recordedLeaf = leafOf(recordedPath);
                if (!displayName.equals(recordedLeaf)
                        && !(recordedLeaf.startsWith(".umc-") && recordedLeaf.endsWith("-" + displayName))) {
                    return false;
                }
            }
        }

        if (confirmed && recordedPath != null && !recordedPath.isBlank()) {
            String locatorDir = parentDirOf(recordedPath);
            if (!sameDirectory(adapter, target, targetDir, canonicalTargetDir, locatorDir)) {
                return false;
            }
        }
        return true;
    }

    static String stripReplacePrefix(String raw) {
        if (raw == null) return null;
        return raw.startsWith(REPLACE_TARGET_PREFIX) ? raw.substring(REPLACE_TARGET_PREFIX.length()) : raw;
    }

    /**
     * 严格核验最终文件名确实存在、指向本次新对象且内容一致。
     * <b>严禁在最终名查不到时回退返回 {@code stagedRemote}</b>：最终名未核验到必须返回 {@code null}，
     * 使调用方保持待重试且零登记。
     */
    private static String verifyPromotedFinal(
            StorageAdapter adapter, StorageNode target, String plannedDestination, Path input,
            String stagedRemote, Predicate<String> contentVerifier) {
        boolean stagedIsOpaqueId = stagedRemote != null && !stagedRemote.isBlank()
                && !leafOf(stagedRemote).startsWith(".umc-replace-");
        try {
            var liveInfo = adapter.inspectExistingTarget(target, plannedDestination, input);
            if (liveInfo.isPresent()) {
                String liveId = liveInfo.get().objectIdentity();
                String candidate = (liveId != null && !liveId.isBlank())
                        ? liveId
                        : adapter.canonicalPath(target, plannedDestination);
                if (candidate == null || candidate.isBlank() || leafOf(candidate).startsWith(".umc-replace-")) {
                    return null;
                }
                if (stagedIsOpaqueId && liveId != null && !liveId.isBlank() && !stagedRemote.equals(liveId)) {
                    return null;
                }
                return contentVerifier.test(candidate) ? candidate : null;
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        // 对于 inspectExistingTarget 默认返回 empty 的路径型适配器，检查最终名 canonicalPath 实际存在且非暂存名
        try {
            String canonical = adapter.canonicalPath(target, plannedDestination);
            if (canonical == null || canonical.isBlank() || leafOf(canonical).startsWith(".umc-replace-")) {
                return null;
            }
            if (!adapter.exists(target, canonical)) {
                return null;
            }
            if (stagedIsOpaqueId && !stagedRemote.equals(canonical)) {
                return null;
            }
            return contentVerifier.test(canonical) ? canonical : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static TargetConflictPendingException pendingConflict(
            StorageNode target, String plannedDestination, String currentFinal, String displayName,
            String hash, long size, Instant sourceModifiedAt, Optional<StorageAdapter.ExistingTargetInfo> liveInfo) {
        return new TargetConflictPendingException(new TargetConflictPendingException.ConflictSnapshot(
                target.getId(), plannedDestination, currentFinal, displayName, hash, size,
                sourceModifiedAt == null ? null : sourceModifiedAt.toString(),
                liveInfo.map(StorageAdapter.ExistingTargetInfo::size).orElse(-1L),
                liveInfo.map(StorageAdapter.ExistingTargetInfo::lastModified).map(Instant::toString).orElse(null),
                liveInfo.map(StorageAdapter.ExistingTargetInfo::contentMatches).orElse(null),
                "PENDING"));
    }

    enum TargetOwnershipKind { UNREGISTERED, OWNED_PREVIOUS_ORIGINAL, SHARED_OR_OTHER_WORK }

    record TargetOwnership(TargetOwnershipKind kind, UUID ownedOriginalId, String contentHash, Long fileSize) {
        static TargetOwnership unregistered() { return new TargetOwnership(TargetOwnershipKind.UNREGISTERED, null, null, null); }
        static TargetOwnership sharedOrOther() { return new TargetOwnership(TargetOwnershipKind.SHARED_OR_OTHER_WORK, null, null, null); }
        static TargetOwnership ownedPreviousOriginal(UUID id, String contentHash, Long fileSize) {
            return new TargetOwnership(TargetOwnershipKind.OWNED_PREVIOUS_ORIGINAL, id, contentHash, fileSize);
        }
        boolean isUnregistered() { return kind == TargetOwnershipKind.UNREGISTERED; }
        boolean isOwnedPreviousOriginal() { return kind == TargetOwnershipKind.OWNED_PREVIOUS_ORIGINAL; }
        boolean isSharedOrOther() { return kind == TargetOwnershipKind.SHARED_OR_OTHER_WORK; }
    }

    /**
     * 核对目标路径/对象在数据库中的归属与共享引用：
     * - 任何附件或其他作品引用，或非 ORIGINAL_SOURCE 角色/异常状态行 → SHARED_OR_OTHER_WORK（绝不可覆盖）；
     * - 仅由当前作品独占的一条 VALID ORIGINAL_SOURCE（允许伴随本作品自身指向该原件的 BOOK_DOCUMENT 阅读指针）
     *   且 collection_files 无跨作品引用 → OWNED_PREVIOUS_ORIGINAL；
     * - 数据库无任何登记 → UNREGISTERED（未知/陌生/用户自放文件，LATEST 不得盲目覆盖）。
     */
    static TargetOwnership inspectTargetOwnership(
            JdbcTemplate jdbc, UUID nodeId, String address, PublicationOwner context, AssetRole targetRole) {
        if (address == null || address.isBlank()) return TargetOwnership.unregistered();
        Long attachments = jdbc.queryForObject(
                "SELECT count(*) FROM asset_attachments WHERE storage_node_id=? AND relative_path=?",
                Long.class, nodeId, address);
        if (attachments != null && attachments > 0) return TargetOwnership.sharedOrOther();

        var rows = jdbc.queryForList(
                "SELECT id, asset_id, content_hash, file_size, publication_state, "
                        + "media_details->>'assetRole' AS asset_role, "
                        + "media_details->>'readingSource' AS reading_source "
                        + "FROM asset_files WHERE storage_node_id=? AND remote_path=?",
                nodeId, address);
        if (rows == null || rows.isEmpty()) return TargetOwnership.unregistered();
        if (context == null || context.assetId() == null || targetRole != AssetRole.ORIGINAL_SOURCE) {
            return TargetOwnership.sharedOrOther();
        }

        UUID ownedOriginalId = null;
        String ownedHash = null;
        Long ownedSize = null;
        int ownedCount = 0;
        for (var row : rows) {
            UUID rowAssetId = asUuid(row.get("asset_id"));
            if (!context.assetId().equals(rowAssetId)) return TargetOwnership.sharedOrOther();
            String role = asString(row.get("asset_role"));
            String state = asString(row.get("publication_state"));
            String readingSource = asString(row.get("reading_source"));
            if (AssetRole.ORIGINAL_SOURCE.name().equals(role) && "VALID".equals(state)) {
                ownedCount++;
                ownedOriginalId = asUuid(row.get("id"));
                ownedHash = asString(row.get("content_hash"));
                ownedSize = asLong(row.get("file_size"));
            } else if ("BOOK_DOCUMENT".equals(role) && AssetRole.ORIGINAL_SOURCE.name().equals(readingSource)) {
                // 本作品阅读指针随原件归档更新，不构成跨作品共享引用
            } else {
                return TargetOwnership.sharedOrOther();
            }
        }
        if (ownedCount != 1 || ownedOriginalId == null) return TargetOwnership.sharedOrOther();

        Long crossWorkLinks = jdbc.queryForObject(
                "SELECT count(*) FROM collection_files cf JOIN collection_groups cg ON cg.id=cf.group_id "
                        + "WHERE cf.asset_file_id=? AND cg.asset_id<>?",
                Long.class, ownedOriginalId, context.assetId());
        if (crossWorkLinks != null && crossWorkLinks > 0) return TargetOwnership.sharedOrOther();

        return TargetOwnership.ownedPreviousOriginal(ownedOriginalId, ownedHash, ownedSize);
    }

    /**
     * 核对当前实时目标对象是否仍与本作品登记的旧原件一致：
     * 远端对象 ID 在上层已对齐；此处再核对实时体积（本地零拷贝额外核对内容哈希），
     * 若目标在库外被修改或替换（哪怕同体积），返回 false 让 LATEST 退回 ASK 人工确认。
     */
    static boolean ownedOriginalMatchesLiveTarget(
            StorageAdapter adapter, StorageNode target, String destination,
            TargetOwnership ownership, Optional<StorageAdapter.ExistingTargetInfo> infoOpt) {
        if (ownership == null || !ownership.isOwnedPreviousOriginal()) return false;
        if (infoOpt == null || infoOpt.isEmpty()) return false;
        if (ownership.fileSize() != null && ownership.fileSize() >= 0) {
            long liveSize = infoOpt.get().size();
            if (liveSize < 0 || liveSize != ownership.fileSize()) return false;
        }
        if (adapter.isLocalZeroCopy() && ownership.contentHash() != null && !ownership.contentHash().isBlank()) {
            try {
                Path targetPath = Path.of(destination);
                if (!Files.isRegularFile(targetPath)) return false;
                String liveHash = DigestUtil.computeContentHash(targetPath);
                if (!ownership.contentHash().equals(liveHash)) return false;
            } catch (Exception ignored) {
                return false;
            }
        }
        return true;
    }

    private static UUID asUuid(Object value) {
        if (value instanceof UUID u) return u;
        if (value == null) return null;
        try { return UUID.fromString(value.toString()); } catch (IllegalArgumentException ignored) { return null; }
    }

    private static Long asLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value == null) return null;
        try { return Long.parseLong(value.toString()); } catch (NumberFormatException ignored) { return null; }
    }

    private static boolean isReferencedByOtherInDb(JdbcTemplate jdbc, UUID nodeId, String address) {
        if (address == null || address.isBlank()) return false;
        Long referenced = jdbc.queryForObject(
                "SELECT (SELECT count(*) FROM asset_files WHERE remote_path=? AND storage_node_id=?) "
                        + "+ (SELECT count(*) FROM asset_attachments WHERE relative_path=? AND storage_node_id=?)",
                Long.class, address, nodeId, address, nodeId);
        return referenced != null && referenced > 0;
    }

    private static boolean sameDirectory(
            StorageAdapter adapter, StorageNode target, String targetDir, String canonicalTargetDir, String candidateDir) {
        String normTarget = normalizeDir(targetDir);
        String normCandidate = normalizeDir(candidateDir);
        if (normTarget.equals(normCandidate)) return true;
        if (canonicalTargetDir != null && canonicalTargetDir.equals(normCandidate)) return true;
        String canonicalCandidate = canonicalDirOf(adapter, target, candidateDir);
        return canonicalTargetDir != null && canonicalTargetDir.equals(canonicalCandidate);
    }

    private static String canonicalDirOf(StorageAdapter adapter, StorageNode target, String dir) {
        String norm = normalizeDir(dir);
        if (norm.isEmpty()) return "";
        try {
            String resolved = adapter.canonicalPath(target, norm);
            return resolved == null ? norm : normalizeDir(resolved);
        } catch (RuntimeException ignored) {
            return norm;
        }
    }

    private static String parentDirOf(String path) {
        if (path == null || path.isBlank()) return "";
        String cleaned = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        int slash = cleaned.lastIndexOf('/');
        if (slash < 0) return "";
        return slash == 0 ? "/" : cleaned.substring(0, slash);
    }

    private static String leafOf(String path) {
        if (path == null || path.isBlank()) return "";
        String cleaned = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        int slash = cleaned.lastIndexOf('/');
        return slash >= 0 ? cleaned.substring(slash + 1) : cleaned;
    }

    private static String normalizeDir(String dir) {
        if (dir == null || dir.isBlank()) return "";
        String d = dir.replace('\\', '/');
        while (d.length() > 1 && d.endsWith("/")) d = d.substring(0, d.length() - 1);
        return d;
    }

    private static List<Map<String, Object>> queryOpenIntents(
            JdbcTemplate jdbc, PublicationOwner context, VfsSaveCommand command, UUID nodeId, String hash) {
        return jdbc.queryForList(
                "SELECT id, file_path, publication_locator_confirmed, move_target_path FROM trash_files "
                        + "WHERE publication_owner_asset_id=? AND publication_owner_version_id IS NOT DISTINCT FROM ? "
                        + "AND publication_role=? AND storage_node_id=? AND expected_content_hash=? AND source=? "
                        + "AND status IN ('STAGED','PENDING') ORDER BY publication_locator_confirmed DESC, created_at DESC",
                context.assetId(), context.versionId(), command.targetRole().name(),
                nodeId, hash, ManagedResourceCleanup.ARTIFACT);
    }

    private static UUID beginReplaceIntent(
            PlatformTransactionManager transactions, TrashFileRepository trash, StorageNode target,
            String plannedDestination, PublicationOwner context, VfsSaveCommand command, String hash, long size) {
        return new TransactionTemplate(transactions).execute(s -> trash.saveAndFlush(TrashFile.builder()
                .storageNode(target)
                .source(ManagedResourceCleanup.ARTIFACT)
                .status("STAGED")
                .filePath(plannedDestination)
                .moveTargetPath(REPLACE_TARGET_PREFIX + plannedDestination)
                .fileSize(size)
                .expectedContentHash(hash)
                .publicationOwnerAssetId(context.assetId())
                .publicationOwnerVersionId(context.versionId())
                .publicationRole(command.targetRole().name())
                .build()).getId());
    }

    private static void rememberLocator(JdbcTemplate jdbc, UUID intentId, String locator) {
        if (intentId == null || locator == null || locator.isBlank()) return;
        jdbc.update("UPDATE trash_files SET file_path=?, publication_locator_confirmed=true WHERE id=? AND status IN ('STAGED','PENDING')",
                locator, intentId);
    }

    private static void markPending(PlatformTransactionManager transactions, JdbcTemplate jdbc, UUID intentId) {
        if (intentId == null) return;
        try {
            new TransactionTemplate(transactions).executeWithoutResult(s ->
                    jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'", intentId));
        } catch (RuntimeException ignored) { /* durable STAGED row survives */ }
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static Instant safeLastModified(Path path) {
        try { return path != null && Files.isRegularFile(path) ? Files.getLastModifiedTime(path).toInstant() : null; }
        catch (Exception ignored) { return null; }
    }
}
