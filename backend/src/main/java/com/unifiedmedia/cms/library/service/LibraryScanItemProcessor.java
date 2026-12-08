package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic.DiscoveredFile;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 扫描逐项处理器（返工 R8）：每个文件一个独立事务，单项失败只落 FAILED 分项，
 * 不拖垮整批；重试按分项重放，检查点就是 library_scan_items 的权威状态。
 * 位置转移、hash 校验、来源清理、库内收藏关系全部在本类收敛。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryScanItemProcessor {

    public static final String PLAN_WORK_KEY = "plannedWorkKey";
    public static final String PLAN_GROUP_KEY = "plannedGroupKey";
    public static final String PLAN_WORK_NAME = "workDisplayName";
    public static final String PLAN_GROUP_NAME = "groupDisplayName";
    public static final String PLAN_MEDIA_TYPE = "mediaType";
    public static final String PLAN_ORG_MODE = "organizationMode";
    public static final String PLAN_IDENTITY_BASIS = "identityBasis";
    public static final String PLAN_CARRIER = "carrierFamily";
    public static final String PLAN_ENTRY_KEY = "entrySourceKey";
    public static final String PLAN_ENTRY_NAME = "entryDisplayName";
    public static final String PLAN_POSITION = "plannedPosition";
    public static final String PLAN_COVERAGE = "coverage";
    public static final String PLAN_TRAITS = "traits";
    public static final String PLAN_ABSOLUTE = "absolutePath";
    public static final String PLAN_FILE_NAME = "fileName";
    public static final String PLAN_SIZE = "fileSize";
    public static final String PLAN_NODE_NAME = "storageNodeName";

    // 二轮返工 A3：来源清理状态落账分项 outcome，归档成功但来源保留时必须显式可见。
    public static final String CLEANUP_NOT_REQUIRED = "NOT_REQUIRED";
    public static final String CLEANUP_DELETED = "DELETED";
    public static final String CLEANUP_SKIPPED_CHANGED = "SKIPPED_SOURCE_CHANGED";
    public static final String OUTCOME_SOURCE_CLEANUP = "sourceCleanup";
    public static final String OUTCOME_SOURCE_CLEANUP_REASON = "sourceCleanupReason";
    // 三轮返工 B2：目标归属落账——true 表示复用扫描前已存在且指纹匹配的既有目标（本次不复制、失败不清理）。
    public static final String OUTCOME_REUSED_TARGET = "reusedExistingTarget";
    // 四轮返工：来源与目标指向同一物理文件时原地登记，显式落账，MOVE 绝不清理这份唯一副本。
    public static final String OUTCOME_SAME_PHYSICAL_TARGET = "samePhysicalSourceTarget";

    private final StorageAdapterRegistry adapterRegistry;
    private final StorageNodeRepository storageNodes;
    private final com.unifiedmedia.cms.service.OutputPathRenderer pathRenderer;
    private final MediaLibraryRepository libraries;
    private final CollectionGroupRepository groups;
    private final CollectionEntryRepository entries;
    private final CollectionFileRepository collectionFiles;
    private final AssetRepository assets;
    private final AssetFileRepository assetFiles;
    private final LibraryScanItemRepository items;
    private final LibraryScanJobRepository jobs;

    /** 单项处理结果，供执行器做组级清单同步与汇总。 */
    public record ItemResult(UUID groupId, String groupKey, boolean groupCreated, boolean processed) {}

    @Transactional
    public ItemResult process(UUID jobId, UUID itemId) {
        LibraryScanJob job = jobs.findById(jobId)
                .orElseThrow(() -> new IllegalArgumentException("扫描作业不存在: " + jobId));
        LibraryScanItem item = items.findById(itemId)
                .orElseThrow(() -> new IllegalArgumentException("扫描分项不存在: " + itemId));
        if (!LibraryEnums.ScanItemState.PENDING.equals(item.getState())) {
            return new ItemResult(null, null, false, false);
        }
        Map<String, Object> plan = item.getOutcome();
        // A6 防御：发现/计划恢复点未补齐的分项不得进入执行（旧缺陷会在此 NPE 并反复空转）。
        if (plan == null || str(plan, PLAN_GROUP_KEY).isBlank()) {
            item.setAttempts(item.getAttempts() + 1);
            item.setState(LibraryEnums.ScanItemState.FAILED);
            item.setError(truncate("分项缺少执行计划，请重试以重新发现并补齐计划"));
            items.save(item);
            return new ItemResult(null, null, false, false);
        }
        String groupKey = str(plan, PLAN_GROUP_KEY);
        try {
            item.setAttempts(item.getAttempts() + 1);
            items.save(item);

            MediaLibrary library = libraries.findById(job.getLibraryId())
                    .orElseThrow(() -> new IllegalStateException("资源库不存在: " + job.getLibraryId()));
            StorageNode sourceNode = job.getSourceNodeId() == null ? null
                    : storageNodes.findById(job.getSourceNodeId()).orElseThrow();
            StorageNode targetNode = job.getTargetNodeId() == null ? sourceNode
                    : storageNodes.findById(job.getTargetNodeId()).orElseThrow();

            GroupUpsert groupUpsert = upsertGroup(job, plan);
            CollectionGroup group = groupUpsert.group();
            boolean groupCreated = groupUpsert.created();
            Asset asset = resolveAsset(library, plan, group);
            group.setAssetId(asset.getId());
            group = groups.save(group);

            DiscoveredFile file = new DiscoveredFile(item.getRelativePath(), str(plan, PLAN_ABSOLUTE),
                    str(plan, PLAN_FILE_NAME), longVal(plan, PLAN_SIZE),
                    item.getContentSha256(), str(plan, PLAN_NODE_NAME));
            PhysicalLocation location = transferOne(job, plan, file, sourceNode, targetNode);
            AssetFile assetFile = upsertLibraryAssetFile(library, asset, location, file, job.getIngestMode(),
                    targetNode == null ? sourceNode : targetNode, str(plan, PLAN_ENTRY_KEY));

            // R4：新条目优先采用启发式计划位置（同批分项按相对路径处理也能还原 1..10 卷序）；
            // 计划位置已被占用（重扫补卷等场景）才追加到已存顺序之后，绝不重排人工顺序。
            final UUID groupId = group.getId();
            List<CollectionEntry> existingEntries = entries.findByGroupIdOrderByPositionAsc(groupId);
            int plannedPosition = (int) longVal(plan, PLAN_POSITION);
            boolean positionTaken = existingEntries.stream()
                    .anyMatch(e -> e.getPosition() == plannedPosition);
            int entryPosition = positionTaken
                    ? existingEntries.stream().mapToInt(CollectionEntry::getPosition).max().orElse(-1) + 1
                    : plannedPosition;
            CollectionEntry entry = entries.findByGroupIdAndSourceKey(groupId, str(plan, PLAN_ENTRY_KEY))
                    .orElseGet(() -> entries.save(CollectionEntry.builder()
                            .groupId(groupId).sourceKey(str(plan, PLAN_ENTRY_KEY))
                            .displayName(str(plan, PLAN_ENTRY_NAME)).position(entryPosition)
                            .coverage(mapVal(plan, PLAN_COVERAGE).isEmpty() ? null : mapVal(plan, PLAN_COVERAGE))
                            .traits(new HashMap<>(mapVal(plan, PLAN_TRAITS)))
                            .lockedFields(new ArrayList<>()).build()));
            entry.setDisplayName(str(plan, PLAN_ENTRY_NAME));
            entries.save(entry);

            if (collectionFiles.findByAssetFileId(assetFile.getId()).isEmpty()) {
                collectionFiles.save(CollectionFile.builder()
                        .groupId(groupId).entryId(entry.getId()).assetFileId(assetFile.getId())
                        .fileRole(LibraryEnums.CollectionFileRole.FORMAL_MEDIA)
                        .position(entry.getPosition()).contentSha256(item.getContentSha256()).build());
            }

            item.setState(LibraryEnums.ScanItemState.PROCESSED);
            Map<String, Object> outcome = new HashMap<>(plan);
            outcome.put("groupKey", groupKey);
            outcome.put("assetFileId", assetFile.getId().toString());
            outcome.put("remotePath", location.remotePath());
            outcome.put("scopeMode", job.getScopeMode());
            // A3：归档与来源清理状态分别落账；来源保留时原因随分项可查，不得静默删除或静默保留。
            outcome.put(OUTCOME_SOURCE_CLEANUP, location.sourceCleanup());
            if (location.sourceCleanupReason() != null) {
                outcome.put(OUTCOME_SOURCE_CLEANUP_REASON, location.sourceCleanupReason());
            }
            // B2：复用既有目标同样落账，审计可区分“本次新建”与“扫描前已归档”。
            outcome.put(OUTCOME_REUSED_TARGET, location.reusedExistingTarget());
            // 四轮：同一物理文件原地登记单独落账，审计可确认本次没有任何来源删除动作。
            outcome.put(OUTCOME_SAME_PHYSICAL_TARGET, location.samePhysicalSourceTarget());
            // A6：执行恢复点标记，分项的完整生命周期 DISCOVERED→PLANNED→EXECUTED 可在 outcome 审计。
            outcome.put("stage", "EXECUTED");
            item.setOutcome(outcome);
            item.setError(null);
            items.save(item);
            return new ItemResult(group.getId(), groupKey, groupCreated, true);
        } catch (Exception failure) {
            item.setState(LibraryEnums.ScanItemState.FAILED);
            item.setError(truncate(failure.getMessage()));
            items.save(item);
            log.warn("[LibraryScan] 分项处理失败 job={} path={} reason={}",
                    jobId, item.getRelativePath(), failure.getMessage());
            return new ItemResult(null, groupKey, false, false);
        }
    }

    private record GroupUpsert(CollectionGroup group, boolean created) {}

    private GroupUpsert upsertGroup(LibraryScanJob job, Map<String, Object> plan) {
        String groupKey = str(plan, PLAN_GROUP_KEY);
        Optional<CollectionGroup> existing = groups.findByLibraryIdAndGroupKey(job.getLibraryId(), groupKey);
        boolean created = existing.isEmpty();
        CollectionGroup group = existing.orElseGet(() -> CollectionGroup.builder()
                .libraryId(job.getLibraryId()).workKey(str(plan, PLAN_WORK_KEY)).groupKey(groupKey)
                .title(str(plan, PLAN_WORK_NAME)).organizationMode(str(plan, PLAN_ORG_MODE))
                .syncState(LibraryEnums.SyncState.PENDING_SYNC).status(LibraryEnums.GroupStatus.ACTIVE)
                .versionTraits(new HashMap<>()).sourceSnapshot(new HashMap<>())
                .adoptedMetadata(new HashMap<>()).lockedFields(new ArrayList<>())
                .build());
        group.getSourceSnapshot().put("mediaType", str(plan, PLAN_MEDIA_TYPE));
        group.getSourceSnapshot().put("groupDisplayName", str(plan, PLAN_GROUP_NAME));
        group.getSourceSnapshot().put("sourceNodeId", job.getSourceNodeId() == null ? null : job.getSourceNodeId().toString());
        group.getSourceSnapshot().put("sourceRoot", job.getSourceRoot());
        group.getSourceSnapshot().put("lastJobId", job.getId().toString());
        group.getSourceSnapshot().put("scopeMode", job.getScopeMode());
        if (job.getSourceLibraryId() != null) {
            group.getSourceSnapshot().put("sourceLibraryId", job.getSourceLibraryId().toString());
        }
        group.getSourceSnapshot().put("identityBasis", str(plan, PLAN_IDENTITY_BASIS));
        group.getVersionTraits().put("carrierFamily", str(plan, PLAN_CARRIER));
        boolean partial = mapVal(plan, PLAN_TRAITS).containsKey("incomplete");
        if (partial) group.setStatus(LibraryEnums.GroupStatus.PARTIAL);
        return new GroupUpsert(groups.save(group), created);
    }

    private Asset resolveAsset(MediaLibrary library, Map<String, Object> plan, CollectionGroup group) {
        return groups.findFirstByLibraryIdAndWorkKeyOrderByCreatedAtAsc(library.getId(), str(plan, PLAN_WORK_KEY))
                .filter(g -> g.getAssetId() != null)
                .map(g -> assets.findById(g.getAssetId()).orElse(null))
                .filter(Objects::nonNull)
                .orElseGet(() -> assets.save(Asset.builder()
                        .title(str(plan, PLAN_WORK_NAME)).mediaType(str(plan, PLAN_MEDIA_TYPE)).build()));
    }

    private record PhysicalLocation(StorageNode node, String remotePath, long size, String sha256,
                                    String sourceCleanup, String sourceCleanupReason,
                                    boolean reusedExistingTarget, boolean samePhysicalSourceTarget) {}

    /**
     * 三轮返工 B2：目标候选必须标明归属。preExistingValidTarget=true 表示扫描前该路径已存在
     * 且指纹正好等于计划 hash——它是复用的既有归档目标，本次运行既不复制覆盖，也无权在失败时清理。
     */
    private record TargetCandidate(String absolutePath, boolean preExistingValidTarget) {}

    private PhysicalLocation transferOne(LibraryScanJob job, Map<String, Object> plan, DiscoveredFile file,
                                         StorageNode sourceNode, StorageNode targetNode) {
        StorageAdapter sourceAdapter = adapterRegistry.getAdapter(sourceNode.getProviderType());
        if (LibraryEnums.IngestMode.IN_PLACE.equals(job.getIngestMode())) {
            return new PhysicalLocation(sourceNode, file.absolutePath(), file.size(), file.sha256(),
                    CLEANUP_NOT_REQUIRED, null, false, false);
        }
        if (job.getTargetRoot() == null || job.getTargetRoot().isBlank()) {
            throw new IllegalStateException(job.getIngestMode() + " 入库缺少已登记的 TARGET 根目录快照");
        }
        String targetRelative = str(plan, PLAN_WORK_NAME) + "/" + str(plan, PLAN_GROUP_NAME)
                + "/" + file.fileName();
        if (job.getPathRules() != null) {
            String template=com.unifiedmedia.cms.service.StorageRoutingService.selectTemplate(
                    job.getPathRules(),job.getLibraryId(),str(plan,PLAN_MEDIA_TYPE));
            var metadata=new LinkedHashMap<String,Object>();
            metadata.put("title",str(plan,PLAN_WORK_NAME));metadata.put("mediaType",str(plan,PLAN_MEDIA_TYPE));
            metadata.put("series","");
            var group=groups.findByLibraryIdAndGroupKey(job.getLibraryId(),str(plan,PLAN_GROUP_KEY));
            group.ifPresent(g -> {if(g.getAdoptedMetadata()!=null)metadata.putAll(g.getAdoptedMetadata());});
            Map<String,Object> book=Map.of("publisher","","language","","series",metadata.getOrDefault("series",""),"seriesNumber","");
            var coverage=mapVal(plan,PLAN_COVERAGE);
            Map<String,Object> comic=Map.of("volume",coverage.getOrDefault("volume",""),"chapter",coverage.getOrDefault("chapter",""),
                    "organization",str(plan,PLAN_ORG_MODE),"group",str(plan,PLAN_GROUP_NAME));
            targetRelative=pathRenderer.render(template,com.unifiedmedia.cms.service.OutputPathContext.variables(
                    metadata,file.fileName(),book,comic));
        }
        TargetCandidate target = resolveTarget(targetNode,
                joinPath(job.getTargetRoot(), targetRelative), file.sha256());
        String targetAbs = target.absolutePath();
        // 四轮返工：来源与目标是同一物理文件（同路径、硬链接/符号链接别名或远端同一逻辑对象）时，
        // 唯一副本既已位于归档位置，只能原地登记；任何复制或来源清理都会让这份副本消失。
        boolean samePhysical = isSamePhysicalFile(sourceNode, targetNode,
                file.absolutePath(), targetAbs, sourceAdapter);
        boolean reuseExisting = target.preExistingValidTarget() || samePhysical;

        boolean move = LibraryEnums.IngestMode.MOVE.equals(job.getIngestMode());
        StorageAdapter.SourceRevision beforeCopy = null;
        if (move && !samePhysical) {
            if (!sourceAdapter.supportsSourceMutation()) {
                throw new IllegalStateException("来源存储不支持受版本保护的原件删除，MOVE 不能清理来源");
            }
            // 二轮返工 A3：删除身份必须在复制前固化，绑定的是“即将被归档读取的这一版来源”。
            // 复制后才取 revision 会把归档期间产生的新内容误判为已归档版本而删除。
            beforeCopy = sourceAdapter.sourceRevision(sourceNode, file.absolutePath());
        }

        if (!reuseExisting) {
            // 仅本次新建目标才执行复制；既有有效目标的字节就是计划版本，
            // 盲目重复制只会把它暴露在 REPLACE_EXISTING 覆盖窗口内。
            StorageAdapter targetAdapter = adapterRegistry.getAdapter(targetNode.getProviderType());
            if (sourceNode.getId().equals(targetNode.getId())) {
                sourceAdapter.copyTo(sourceNode, file.absolutePath(), targetAbs);
            } else {
                Path sandbox = sourceAdapter.downloadToSandbox(sourceNode,
                        VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(file.absolutePath())
                                .localPath(file.absolutePath()).fileName(file.fileName()).build(),
                        "library-scan-" + UUID.randomUUID());
                targetAdapter.publishFromSandbox(targetNode, sandbox, targetAbs);
            }
        } else if (samePhysical) {
            log.info("[LibraryScan] 来源与目标为同一物理文件，原地登记且不执行来源清理: source={} target={}",
                    file.absolutePath(), targetAbs);
        } else {
            log.info("[LibraryScan] 复用扫描前已存在且指纹匹配的归档目标，跳过复制: {}", targetAbs);
        }
        String landedHash = hashAt(targetNode, targetAbs);
        if (!file.sha256().equals(landedHash)) {
            if (reuseExisting) {
                // 既有目标在路径选定后被外部改动：它不属于本次运行，绝不能删除，
                // 拒绝登记并保留现场，来源清理同样不会发生（下方 MOVE 分支按 A3 口径处理）。
                throw new IllegalStateException("既有归档目标指纹已变化，拒绝登记且不清理非本次创建的文件: "
                        + targetAbs);
            }
            // 归档前/复制中来源已变：目标字节与计划 hash 不符，拒绝登记，来源原样保留、删除从未发生。
            // 本次刚写出的未登记目标副本（归属本运行、且指纹即刚读到的落地字节）尽力清理，
            // 避免在库目录留下无人认领的孤儿字节；清理失败不改变拒绝登记结论，仅记录告警交人工核对。
            StorageAdapter targetAdapter = adapterRegistry.getAdapter(targetNode.getProviderType());
            try {
                targetAdapter.delete(targetNode, targetAbs);
            } catch (Exception cleanupFailure) {
                log.warn("[LibraryScan] hash 不符的未登记目标副本清理失败，需人工核对: path={} reason={}",
                        targetAbs, cleanupFailure.getMessage());
            }
            throw new IllegalStateException("目标文件 hash 与来源不一致，已拒绝登记: " + targetAbs);
        }
        String sourceCleanup = CLEANUP_NOT_REQUIRED;
        String sourceCleanupReason = null;
        if (move && samePhysical) {
            // 同一物理文件不存在“另一份已归档副本”，MOVE 语义在此收敛为原地登记：
            // 不捕获删除身份、不调用任何 deleteSource，唯一副本原样保留并显式落账原因。
            sourceCleanup = CLEANUP_NOT_REQUIRED;
            sourceCleanupReason = "来源与目标为同一物理文件，已原地登记，MOVE 不执行来源清理以避免删除唯一副本";
            log.info("[LibraryScan] MOVE 原地登记（同一物理文件），跳过来源清理: path={}", file.absolutePath());
        } else if (move) {
            StorageAdapter.SourceRevision afterVerify;
            try {
                afterVerify = sourceAdapter.sourceRevision(sourceNode, file.absolutePath());
            } catch (Exception unconfirmable) {
                afterVerify = null;
            }
            // 三轮返工 B2：复用既有目标时本次没有发生复制，beforeCopy/afterVerify 固化的都是“当前来源”
            // 的身份，两者相等无法证明当前来源等于已归档版本（执行前被换掉也会相等）。已归档身份是计划
            // hash（目标刚按该 hash 验真），因此必须额外比对当前来源内容指纹：不一致或不可核对即说明来源
            // 承载着未归档的新内容，禁止清理。新建目标路径仍沿用 A3 的复制前 revision 保护，口径不变。
            boolean sourceChanged;
            if (reuseExisting) {
                String currentSourceHash = currentSourceContentHash(sourceNode, sourceAdapter, file);
                sourceChanged = currentSourceHash == null || !file.sha256().equals(currentSourceHash);
            } else {
                sourceChanged = afterVerify == null || !afterVerify.equals(beforeCopy);
            }
            if (sourceChanged) {
                // 归档的是旧版字节（或身份不可核对）：绝不能删除当前来源，显式上报并保留现场。
                sourceCleanup = CLEANUP_SKIPPED_CHANGED;
                sourceCleanupReason = reuseExisting
                        ? "目标已归档（复用扫描前既有目标，本次未复制），来源未清理：当前来源指纹与已归档版本不一致或身份不可确认，"
                            + "为避免删除未归档的新内容已保留来源文件，请核对后手动处理"
                        : "目标已归档，来源未清理：来源在归档期间发生变化或身份不可确认，"
                            + "为避免删除未归档的新内容已保留来源文件，请核对后手动处理";
                log.warn("[LibraryScan] MOVE 来源清理跳过（来源已变化）: path={} target={} reused={}",
                        file.absolutePath(), targetAbs, reuseExisting);
            } else {
                try {
                    // 传入复制前固化的身份；适配器内部再做一次同版核对，竞态窗口内被改也会拒绝删除。
                    sourceAdapter.deleteSource(sourceNode, file.absolutePath(), beforeCopy);
                    sourceCleanup = CLEANUP_DELETED;
                } catch (Exception deleteFailure) {
                    // 再读一次当前身份来区分性质，不靠错误文案判断：
                    //  - 身份已变/不可核对＝最后一刻来源被改：归档字节是旧版，保留来源并显式上报，整项不失败；
                    //  - 身份仍是复制前版本＝策略/权限/IO 拒绝（如只读节点）：MOVE 语义未完成，
                    //    维持失败可重试契约，由调用方落 FAILED，修复根因后只重放本分項。
                    StorageAdapter.SourceRevision atDeleteFailure;
                    try {
                        atDeleteFailure = sourceAdapter.sourceRevision(sourceNode, file.absolutePath());
                    } catch (Exception unconfirmable) {
                        atDeleteFailure = null;
                    }
                    if (atDeleteFailure == null || !atDeleteFailure.equals(beforeCopy)) {
                        sourceCleanup = CLEANUP_SKIPPED_CHANGED;
                        sourceCleanupReason = "目标已归档，来源未清理：来源删除被拒且当前身份与归档版本不一致或不可确认（"
                                + truncate(deleteFailure.getMessage()) + "），来源文件已保留，请核对后手动处理";
                        log.warn("[LibraryScan] MOVE 来源在删除窗口发生变化，保留来源: path={} reason={}",
                                file.absolutePath(), deleteFailure.getMessage());
                    } else {
                        throw new IllegalStateException(
                                "目标已归档但来源清理未完成，请核对后重试: " + deleteFailure.getMessage(),
                                deleteFailure);
                    }
                }
            }
        }
        return new PhysicalLocation(targetNode, targetAbs, file.size(), file.sha256(),
                sourceCleanup, sourceCleanupReason, reuseExisting, samePhysical);
    }

    private AssetFile upsertLibraryAssetFile(MediaLibrary library, Asset asset, PhysicalLocation location,
                                             DiscoveredFile member, String mode, StorageNode node, String entryKey) {
        Set<UUID> libraryAssetFileIds = new HashSet<>(collectionFiles.findAssetFileIdsByLibraryId(library.getId()));
        var existing = assetFiles.findAllByRemotePathAndStorageNodeId(location.remotePath(), node.getId());
        for (AssetFile candidate : existing) {
            // 返工 R3：只有本库已引用的物理行才能复用；别库的登记不阻止本库建档。
            if (location.sha256().equals(candidate.getContentHash())
                    && libraryAssetFileIds.contains(candidate.getId())) {
                return candidate;
            }
        }
        MediaFormat format = MediaFormat.fromExtension(member.fileName());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceRelativePath", member.relativePath());
        details.put("ingestMode", mode);
        details.put("storageName", node.getName());
        details.put("libraryEntry", entryKey);
        details.put("libraryId", library.getId().toString());
        return assetFiles.save(AssetFile.builder()
                .assetId(asset.getId()).storageNodeId(node.getId()).remotePath(location.remotePath())
                .fileName(member.fileName()).fileSize(location.size())
                .mimeType(format.getMimeType()).mediaCategory(format.getCategory().name())
                .mediaFormat(format.name()).mediaDetails(details)
                .contentHash(location.sha256()).resourceState("AVAILABLE")
                .resourceCheckedAt(LocalDateTime.now()).build());
    }

    private String hashAt(StorageNode node, String remotePath) {
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            String hash = DigestUtil.computeContentHash(Path.of(remotePath));
            if (hash == null) throw new IllegalStateException("目标文件不可读: " + remotePath);
            return hash;
        }
        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        Path sandbox = adapter.downloadToSandbox(node,
                VfsFile.builder().storageNodeId(node.getId()).remotePath(remotePath).build(),
                "library-verify-" + UUID.randomUUID());
        return DigestUtil.computeContentHash(sandbox);
    }

    /**
     * 三轮返工 B2：读取“当前来源”的内容指纹，供复用既有目标时与已归档的计划 hash 比对。
     * LOCAL 直接对真实路径算 hash（测试中的受控代理同样操作真实本地文件）；
     * 远端经 SPI 沙箱拉取后算 hash。任何不可核对情形返回 null，调用方按“身份不可确认”
     * 处理——宁可保留来源，也绝不把未归档的新内容当作已归档版本删除。
     */
    private String currentSourceContentHash(StorageNode sourceNode, StorageAdapter sourceAdapter,
                                            DiscoveredFile file) {
        try {
            if ("LOCAL".equalsIgnoreCase(sourceNode.getProviderType())) {
                Path local = Path.of(file.absolutePath());
                if (!Files.isRegularFile(local)) return null;
                return DigestUtil.computeContentHash(local);
            }
            Path sandbox = sourceAdapter.downloadToSandbox(sourceNode,
                    VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(file.absolutePath())
                            .localPath(file.absolutePath()).fileName(file.fileName()).build(),
                    "library-verify-source-" + UUID.randomUUID());
            return DigestUtil.computeContentHash(sandbox);
        } catch (Exception unconfirmable) {
            log.warn("[LibraryScan] 当前来源指纹不可核对，按来源已变化处理并保留原件: path={} reason={}",
                    file.absolutePath(), unconfirmable.getMessage());
            return null;
        }
    }

    /**
     * 四轮返工：判断来源与目标是否为同一物理文件。LOCAL 必须按真实文件身份（Files.isSameFile，
     * 内部走 toRealPath/fileKey）识别同路径、硬链接、符号链接等别名，不能只比较显示字符串；
     * 同节点远端用适配器的 canonicalPath 规范化逻辑地址；跨节点无法证明同一，保守返回 false。
     * 任何不可核对情形都返回 false——后续仍有 hash 验真与来源清理保护兜底，绝不会因此误删唯一副本。
     * <p>
     * 五轮返工：节点行 ID 不同不代表磁盘上是两份文件——系统允许登记多个 LOCAL 节点引用同一磁盘位置。
     * 只要两端都是 LOCAL，就直接做真实文件身份核对，不被节点 ID 差异提前短路；远端仍限定同节点
     * canonicalPath 口径，不扩大到真实云盘接入，跨节点远端一律保守按不同文件处理。
     */
    private boolean isSamePhysicalFile(StorageNode sourceNode, StorageNode targetNode,
                                       String sourcePath, String targetPath, StorageAdapter sourceAdapter) {
        try {
            if ("LOCAL".equalsIgnoreCase(sourceNode.getProviderType())
                    && "LOCAL".equalsIgnoreCase(targetNode.getProviderType())) {
                return Files.isSameFile(Path.of(sourcePath).normalize(), Path.of(targetPath).normalize());
            }
            if (sourceNode.getId() == null || !sourceNode.getId().equals(targetNode.getId())) {
                return false;
            }
            String canonicalSource = sourceAdapter.canonicalPath(sourceNode, sourcePath);
            String canonicalTarget = sourceAdapter.canonicalPath(sourceNode, targetPath);
            return canonicalSource != null && canonicalSource.equals(canonicalTarget);
        } catch (Exception unconfirmable) {
            log.info("[LibraryScan] 来源/目标是否同一物理文件不可核对，按不同文件处理: source={} target={} reason={}",
                    sourcePath, targetPath, unconfirmable.getMessage());
            return false;
        }
    }

    /**
     * 同名碰撞解析（三轮返工 B2）：
     * 路径不存在→本次新建；已存在且指纹等于计划 hash→标记为复用的既有有效目标（不复制、不清理）；
     * 已存在但内容不同→避让到保证不存在的新序号路径，新路径归属本次运行，失败清理只允许作用于它。
     */
    private TargetCandidate resolveTarget(StorageNode node, String candidate, String sha) {
        if (!"LOCAL".equalsIgnoreCase(node.getProviderType())) {
            return new TargetCandidate(candidate, false);
        }
        Path path = Path.of(candidate);
        if (!Files.exists(path)) return new TargetCandidate(candidate, false);
        String existing = DigestUtil.computeContentHash(path);
        if (sha.equals(existing)) return new TargetCandidate(candidate, true);
        String fileName = path.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            Path alt = path.resolveSibling(stem + " (" + i + ")" + ext);
            if (!Files.exists(alt)) return new TargetCandidate(alt.toString(), false);
        }
        throw new IllegalStateException("同名碰撞避让次数超限: " + candidate);
    }

    private static String joinPath(String root, String relative) {
        String normalizedRoot = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        String normalizedRel = relative.startsWith("/") ? relative.substring(1) : relative;
        return normalizedRoot + "/" + normalizedRel;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapVal(Map<String, Object> plan, String key) {
        Object value = plan.get(key);
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Map<String, Object> plan, String key) {
        Object value = plan.get(key);
        return value == null ? "" : value.toString();
    }

    private static long longVal(Map<String, Object> plan, String key) {
        Object value = plan.get(key);
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static String truncate(String message) {
        if (message == null) return null;
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
