package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.library.store.StorageMetadataLocationStore;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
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
 * 从正式资料位置重建资源库（REQ-LIBRARY-01 扫描闭环）。
 * 规范库扫描用当前选择的根目录＋相对路径；旧内部资料恢复入口仍接受显式锚点。
 * 所有行 ID 重新生成，证明恢复不依赖原库 ID；清单路径不得借绝对路径覆盖别的库。
 * 重复恢复按组键/来源键/hash 幂等，不产生重复版本。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryRestoreService {

    private final MediaLibraryRepository libraries;
    private final MediaLibraryDirectoryRepository directories;
    private final StorageNodeRepository storageNodes;
    private final AssetRepository assets;
    private final CollectionGroupRepository groups;
    private final CollectionEntryRepository entries;
    private final CollectionFileRepository collectionFiles;
    private final AssetFileRepository assetFiles;
    private final ManifestCodec codec;
    private final LibraryStoreFactory storeFactory;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapters;
    private final TrashFileRepository trashFiles;
    private final com.unifiedmedia.cms.library.sidecar.WorkSidecarReader sidecarReader;

    /**
     * 显式删除权威状态：PENDING 等待定时回收、DELETED 行长期保留删除事实、
     * RELEASED 是登记已解除但字节默认保留的归档（旧清单同样不得重新挂账）。
     */
    private static final java.util.List<String> CONDEMNED_STATUSES =
            java.util.List.of("PENDING", "DELETED", com.unifiedmedia.cms.entity.TrashFile.STATUS_RELEASED);

    public record MediaAnchor(String storageName, String rootPath) {}

    public record RestoreReport(int manifests, int restored, int skipped,
                                int missingFiles, List<String> missing, List<String> errors) {}

    /** 库级恢复目标：库当前正式位置＋既有组固定的历史位置，逐一读取，互不改指。 */
    private record FormalTarget(MetadataLocationStore store, UUID nodeId, String root, boolean pinned) {}

    private java.util.List<FormalTarget> formalTargets(MediaLibrary library) {
        java.util.LinkedHashMap<String, FormalTarget> targets = new java.util.LinkedHashMap<>();
        var base = storeFactory.effectiveFormal(library);
        targets.put(base.nodeId() + "|" + base.root(),
                new FormalTarget(storeFactory.formalStore(library), base.nodeId(), base.root(), false));
        for (CollectionGroup group : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(library.getId())) {
            if (!group.isFormalLocationPinned()) continue;
            String key = group.getFormalStorageNodeId() + "|" + group.getFormalMetadataRoot();
            targets.computeIfAbsent(key, ignored -> new FormalTarget(
                    storeFactory.formalStore(library, group), group.getFormalStorageNodeId(),
                    group.getFormalMetadataRoot(), true));
        }
        return java.util.List.copyOf(targets.values());
    }

    /** 清单路径 → 它实际所在的位置；同一相对路径以库当前位置优先，其余为历史固定位置。 */
    private java.util.Map<String, FormalTarget> manifestOwners(MediaLibrary library) {
        java.util.Map<String, FormalTarget> owners = new java.util.LinkedHashMap<>();
        for (FormalTarget target : formalTargets(library)) {
            if (!target.store().isAvailable()) continue;
            for (String path : target.store().list("")) {
                if (path.endsWith(".manifest.json")) owners.putIfAbsent(path, target);
            }
        }
        return owners;
    }

    @Transactional
    public RestoreReport restore(UUID libraryId, List<MediaAnchor> anchors) {
        MediaLibrary library = libraries.findById(libraryId)
                .orElseThrow(() -> new IllegalArgumentException("资源库不存在: " + libraryId));
        registerAnchors(libraryId, anchors);

        int restored = 0, skipped = 0, missingFiles = 0;
        List<String> missing = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        var owners = manifestOwners(library);
        List<String> manifestPaths = owners.keySet().stream().sorted().toList();

        for (String manifestPath : manifestPaths) {
            try {
                FormalTarget target = owners.get(manifestPath);
                byte[] manifestBytes = target.store().read(manifestPath);
                CollectionManifest manifest = codec.read(manifestBytes);
                RestoreOutcome outcome = applyManifest(library, manifest, manifestPath,
                        codec.sha256(manifestBytes), target.store(), target.store(), null, target);
                restored += outcome.restored;
                skipped += outcome.skipped;
                missingFiles += outcome.missing;
                missing.addAll(outcome.missingPaths);
            } catch (Exception failure) {
                errors.add(manifestPath + ": " + truncate(failure.getMessage()));
            }
        }

        return new RestoreReport(manifestPaths.size(), restored, skipped, missingFiles, missing, errors);
    }

    private void registerAnchors(UUID libraryId, List<MediaAnchor> anchors) {
        // 媒体锚点先登记为 TARGET 目录（恢复只读取，不写媒体）。
        for (MediaAnchor anchor : anchors == null ? List.<MediaAnchor>of() : anchors) {
            StorageNode node = storageNodes.findByName(anchor.storageName())
                    .orElseThrow(() -> new IllegalArgumentException("清单引用的存储节点不存在: " + anchor.storageName()));
            String root = anchor.rootPath();
            // 与登记侧一致地规范化 LOCAL 根，保证根内相对路径能拼回真实文件（符号链接场景）。
            if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
                try { root = Path.of(root).toRealPath().toString(); }
                catch (Exception e) {
                    throw new IllegalArgumentException("恢复锚点目录无法规范化: " + root, e);
                }
            }
            final String normalizedRoot = root;
            boolean already = directories.findByLibraryId(libraryId).stream()
                    .anyMatch(d -> d.getStorageNodeId().equals(node.getId())
                            && normalizedRoot.equals(d.getRootPath()));
            if (!already) {
                directories.save(MediaLibraryDirectory.builder()
                        .libraryId(libraryId).storageNodeId(node.getId()).rootPath(normalizedRoot)
                        .role(LibraryEnums.DirectoryRole.TARGET).displayName("restore:" + anchor.storageName())
                        .build());
            }
        }
    }

    public List<String> manifestPaths(UUID libraryId) {
        MediaLibrary library = libraries.findById(libraryId).orElseThrow();
        return manifestOwners(library).keySet().stream().sorted().toList();
    }

    /** 由原任务逐清单调用；每个清单独立提交，不产生另一套作业记录。 */
    @Transactional
    public Map<String, Object> restoreManifest(UUID libraryId, List<MediaAnchor> anchors, String path) {
        MediaLibrary library = libraries.findById(libraryId).orElseThrow();
        registerAnchors(libraryId, anchors);
        FormalTarget target = manifestOwners(library).get(path);
        if (target == null) {
            // 不在当前已知位置清单内：按库当前正式位置解析，保持既有报错口径。
            MetadataLocationStore formal = storeFactory.formalStore(library);
            byte[] bytes = formal.read(path);
            RestoreOutcome result = applyManifest(library, codec.read(bytes), path, codec.sha256(bytes), formal, formal, null, null);
            return Map.of("restored", result.restored(), "skipped", result.skipped(),
                    "missing", result.missing(), "missingPaths", result.missingPaths());
        }
        byte[] bytes = target.store().read(path);
        RestoreOutcome result = applyManifest(library, codec.read(bytes), path,
                codec.sha256(bytes), target.store(), target.store(), null, target);
        return Map.of("restored", result.restored(), "skipped", result.skipped(),
                "missing", result.missing(), "missingPaths", result.missingPaths());
    }

    /** Import the 3-layer sidecar package (work.json + sibling <stem>.json) at the configured media root. */
    @Transactional
    public Map<String,Object> restoreFromDirectory(UUID libraryId, UUID directoryId, String path) {
        var library=libraries.findById(libraryId).orElseThrow();
        var directory=directories.findById(directoryId).orElseThrow();
        if(!libraryId.equals(directory.getLibraryId()))throw new IllegalArgumentException("目录不属于本库");
        if (!WorkDirectoryLayout.WORK_SIDECAR.equals(WorkDirectoryLayout.fileNameOf(path))) {
            throw new IllegalArgumentException("作品目录仅支持从 " + WorkDirectoryLayout.WORK_SIDECAR + " 还原: " + path);
        }
        var source=storeFactory.formalStore(directory.getStorageNodeId(),directory.getRootPath());
        List<CollectionManifest> packages = sidecarReader.readWorkPackage(source, path, library);
        int restored = 0, skipped = 0, missing = 0;
        List<String> missingPaths = new ArrayList<>();
        String type = "BOOK";
        for (CollectionManifest pkg : packages) {
            type = pkg.group().mediaType();
            byte[] canonical = codec.write(pkg);
            var outcome = applyManifest(library, pkg, path, codec.sha256(canonical), source, storeFactory.formalStore(library), directory);
            restored += outcome.restored();
            skipped += outcome.skipped();
            missing += outcome.missing();
            missingPaths.addAll(outcome.missingPaths());
        }
        return Map.of("restored", restored, "skipped", skipped, "missing", missing,
                "missingPaths", missingPaths, "type", type);
    }

    private record RestoreOutcome(int restored, int skipped, int missing, List<String> missingPaths) {}

    /**
     * 四轮返工：本次恢复选定的唯一权威清单及其落账定位。
     * 组、资料、修订、锁、封面、条目必须全部来自 {@code manifest} 这一份，
     * locator/sha 与它严格对应，禁止“本库清单 SHA＋来源旧资料”的混用。
     */
    private record RestoreSelection(CollectionManifest manifest, String locator, String sha,
                                    Map<String, Object> adoptedMetadata,
                                    Map<String, Object> provenance) {}

    private RestoreOutcome applyManifest(MediaLibrary library, CollectionManifest manifest,
                                         String manifestPath, String manifestSha,
                                         MetadataLocationStore formal) {
        return applyManifest(library,manifest,manifestPath,manifestSha,formal,formal,null,null);
    }

    private RestoreOutcome applyManifest(MediaLibrary library, CollectionManifest manifest,
            String manifestPath, String manifestSha, MetadataLocationStore source,
            MetadataLocationStore formal, MediaLibraryDirectory mediaRoot) {
        return applyManifest(library, manifest, manifestPath, manifestSha, source, formal, mediaRoot, null);
    }

    private RestoreOutcome applyManifest(MediaLibrary library, CollectionManifest manifest,
            String manifestPath, String manifestSha, MetadataLocationStore source,
            MetadataLocationStore formal, MediaLibraryDirectory mediaRoot, FormalTarget pin) {
        // 四轮返工：先选定本次唯一权威清单（本库正式副本优先且必须通过身份/有效性校验），
        // 后续组、资料、修订、锁、封面、条目全部一致地取自这一份，杜绝跨清单混用。
        RestoreSelection selection = selectManifestForRestore(library, manifest, manifestPath, source, formal);
        CollectionManifest chosen = selection.manifest();
        var g = chosen.group();
        Optional<CollectionGroup> existing =
                groups.findByLibraryIdAndGroupKey(library.getId(), g.groupKey());
        if (existing.isEmpty() && mediaRoot != null) {
            existing = findExistingGroupByMediaFiles(library.getId(), mediaRoot, chosen, source);
        }
        boolean groupExisted = existing.isPresent();
        CollectionGroup group;
        if (groupExisted) {
            // 重复恢复幂等：库内已存在的组（含较新人工修改与独立写入定位）原样保留，
            // 权威清单只用于补齐缺失的收藏文件，不回退任何资料或 locator。
            group = existing.get();
        } else {
            var sourceSnapshot=new HashMap<>(selection.provenance());sourceSnapshot.put("mediaType",g.mediaType());
            var created=CollectionGroup.builder()
                    .libraryId(library.getId()).workKey(g.workKey()).groupKey(g.groupKey())
                    .title(g.title()).organizationMode(g.organizationMode())
                    .versionTraits(nullSafe(g.versionTraits()))
                    .sourceSnapshot(sourceSnapshot)
                    .adoptedMetadata(new HashMap<>(selection.adoptedMetadata()))
                    .lockedFields(new ArrayList<>(nullSafeList(g.lockedFields())))
                    .automationLocked(g.automationLocked()).metadataRevision(Math.max(1, g.revision()))
                    .syncState(LibraryEnums.SyncState.SYNCED).status(g.status())
                    // formalLocator 只指向本库拥有的写入位置；来源位置仅作 provenance 保留。
                    .formalLocator(selection.locator()).manifestSha256(selection.sha());
            // 从历史固定位置恢复的新组固定在该位置，后续编辑/同步不会借库级默认位置改指到别处。
            if (pin != null && pin.pinned()) {
                created.formalLocationPinned(true)
                        .formalStorageNodeId(pin.nodeId()).formalMetadataRoot(pin.root());
            }
            group = groups.save(created.build());
        }
        Asset asset = group.getAssetId() == null ? null : assets.findById(group.getAssetId()).orElse(null);
        boolean assetCreated = false;
        if (asset == null) {
            asset = assets.save(Asset.builder().title(g.title()).mediaType(g.mediaType()).build());
            assetCreated = true;
            group.setAssetId(asset.getId());
            groups.save(group);
        }

        int restored = 0, skipped = 0, missing = 0, condemned = 0;
        List<String> missingPaths = new ArrayList<>();
        Map<String, CollectionEntry> entryByKey = new HashMap<>();
        for (var e : nullSafeList(chosen.entries())) {
            CollectionEntry entry = entries.findByGroupIdAndSourceKey(group.getId(), e.sourceKey())
                    .orElseGet(() -> entries.save(CollectionEntry.builder()
                            .groupId(group.getId()).sourceKey(e.sourceKey()).displayName(e.displayName())
                            .position(e.position()).coverage(e.coverage()).traits(nullSafe(e.traits()))
                            .publicationMetadata(e.publicationMetadata())
                            .lockedFields(new ArrayList<>(nullSafeList(e.lockedFields())))
                            .build()));
            entryByKey.put(e.sourceKey(), entry);
            for (var f : nullSafeList(e.files())) {
                FileOutcome fo = restoreFile(library, group, entry, f, mediaRoot);
                switch (fo) {
                    case RESTORED -> restored++;
                    case SKIPPED -> skipped++;
                    case CONDEMNED -> { condemned++; missing++; missingPaths.add(f.rootRelativePath()); }
                    case MISSING -> { missing++; missingPaths.add(f.rootRelativePath()); }
                }
            }
        }
        for (var f : nullSafeList(chosen.groupFiles())) {
            FileOutcome fo = restoreFile(library, group, null, f, mediaRoot);
            switch (fo) {
                case RESTORED -> restored++;
                case SKIPPED -> skipped++;
                case CONDEMNED -> { condemned++; missing++; missingPaths.add(f.rootRelativePath()); }
                case MISSING -> { missing++; missingPaths.add(f.rootRelativePath()); }
            }
        }
        // Only new groups or an unchanged failed selection may resolve portable identity.
        // Later manual metadata revisions and explicit selections remain authoritative.
        if (com.unifiedmedia.cms.library.text.TextAssemblySelection.shouldRemap(
                groupExisted, group.getVersionTraits(), group.getMetadataRevision(), g.revision())) {
            var candidates = new ArrayList<com.unifiedmedia.cms.library.text.TextAssemblySelection.Candidate>();
            for (var link : collectionFiles.findByGroupIdOrderByPositionAsc(group.getId())) {
                var file = assetFiles.findById(link.getAssetFileId()).orElseThrow();
                // restoreFile records this exact checked manifest claim even for opaque cloud IDs.
                Object relative = file.getMediaDetails().get("rootRelativePath");
                if (relative instanceof String path)
                    candidates.add(new com.unifiedmedia.cms.library.text.TextAssemblySelection.Candidate(
                            file.getId(), path, file.getContentHash()));
            }
            var selectionResult = com.unifiedmedia.cms.library.text.TextAssemblySelection.remap(group.getVersionTraits(), candidates);
            var traits = new LinkedHashMap<>(selectionResult.traits());
            if (selectionResult.issue() != null) {
                missing++; missingPaths.add(selectionResult.issue());
                traits.put("textAssemblySelectionRevision", group.getMetadataRevision());
            } else traits.remove("textAssemblySelectionRevision");
            group.setVersionTraits(traits);
            groups.save(group);
        }
        if (missing > 0) {
            group.setStatus(LibraryEnums.GroupStatus.PARTIAL);
            groups.save(group);
        }
        // 显式删除收口与同库去重收口：全新组没有任何可重新落账的正文，且要么至少一份文件被既有删除入口
        // 判定删除（trash PENDING/DELETED/RELEASED），要么所有文件均因同库已存在同指纹归档而被 SKIPPED
        // （例如同库归档纠错后旧清单残留），清单恢复都不得把零文件空壳组重新建出来。纯灾备场景
        // （仅媒体缺失、无删除权威且非同库跳过）仍保留 PARTIAL 壳组与既有关系/资料。
        if (!groupExisted && restored == 0 && (condemned > 0 || (skipped > 0 && missing == 0))
                && collectionFiles.countByGroupId(group.getId()) == 0) {
            var otherGroups = groups.findByAssetId(asset.getId()).stream()
                    .filter(candidate -> !candidate.getId().equals(group.getId())).toList();
            entries.deleteByGroupId(group.getId());
            entries.flush();
            groups.deleteById(group.getId());
            groups.flush();
            if (assetCreated && otherGroups.isEmpty()) assets.deleteById(asset.getId());
        }
        return new RestoreOutcome(restored, skipped, missing, missingPaths);
    }

    private enum FileOutcome {
        RESTORED, SKIPPED, MISSING,
        /** 清单声明的正文仍在磁盘上，但已被既有删除入口显式判定删除（trash PENDING/DELETED/RELEASED）。 */
        CONDEMNED
    }

    /**
     * 四轮返工：恢复的清单选择必须先于任何数据库落账。
     * 本库命名空间下已有正式副本时，先做身份/有效性校验再整份采用（资料、修订、锁、封面、条目一致），
     * 校验失败抛 {@link ManifestRestoreConflictException} 显式冲突，绝不静默回退来源清单；
     * 本库尚无副本时，才把来源清单重写为本库身份后独立落位（三轮 B1 口径保持不变）。
     * 选择只取决于本库 locator 的归属与校验结果，不依赖目录枚举顺序。
     */
    /**
     * 整理→扫描→重扫身份对齐：通过既有存储适配器把伴生中的可读相对路径解析为规范对象地址
     * （例如 115 的数字对象路径 /20/3001/3002，本地为规范绝对路径），再按同一库、同一存储节点、
     * 同一规范对象地址及对应文件指纹匹配已有版本组，彻底消除可读路径与数字对象路径混用导致的重复建组。
     */
    private Optional<CollectionGroup> findExistingGroupByMediaFiles(
            UUID libraryId, MediaLibraryDirectory mediaRoot, CollectionManifest manifest, MetadataLocationStore source) {
        StorageNode node = storageNodes.findById(mediaRoot.getStorageNodeId()).orElse(null);
        if (node == null) return Optional.empty();
        var adapter = adapters.getAdapter(node.getProviderType());
        boolean local = "LOCAL".equalsIgnoreCase(node.getProviderType());
        var sms = source instanceof com.unifiedmedia.cms.library.store.StorageMetadataLocationStore s
                ? s : (!local ? new com.unifiedmedia.cms.library.store.StorageMetadataLocationStore(node, adapter, mediaRoot.getRootPath()) : null);
        Path localRoot = local ? Path.of(mediaRoot.getRootPath()).toAbsolutePath().normalize() : null;

        Map<String, String> claimedShaByCanonical = new LinkedHashMap<>();
        for (var e : nullSafeList(manifest.entries())) {
            for (var f : nullSafeList(e.files())) {
                if (f.rootRelativePath() == null || f.rootRelativePath().isBlank()) continue;
                String rel = f.rootRelativePath().replace('\\', '/').replaceAll("^/+", "");
                String canonical = null;
                if (local && localRoot != null) {
                    Path body = localRoot.resolve(rel).normalize();
                    if (body.startsWith(localRoot)) canonical = body.toString();
                } else if (sms != null) {
                    canonical = sms.locate(rel)
                            .filter(v -> !v.isDirectory())
                            .map(com.unifiedmedia.cms.pipeline.core.VfsFile::getRemotePath)
                            .orElse(null);
                    if (canonical == null) {
                        canonical = adapter.canonicalPath(node,
                                com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(node, mediaRoot.getRootPath(), rel));
                    }
                }
                if (canonical != null && !canonical.isBlank()) {
                    claimedShaByCanonical.put(canonical, f.sha256());
                }
            }
        }
        if (claimedShaByCanonical.isEmpty()) return Optional.empty();

        for (CollectionGroup candidate : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)) {
            for (CollectionFile cf : collectionFiles.findByGroupIdOrderByPositionAsc(candidate.getId())) {
                AssetFile af = assetFiles.findById(cf.getAssetFileId()).orElse(null);
                if (af == null || !Objects.equals(af.getStorageNodeId(), mediaRoot.getStorageNodeId())) continue;
                String afAddr = af.getRemotePath();
                if (afAddr == null || afAddr.isBlank()) continue;
                if (!claimedShaByCanonical.containsKey(afAddr)) {
                    try {
                        String normalizedAf = local ? Path.of(afAddr).toAbsolutePath().normalize().toString()
                                : adapter.canonicalPath(node, afAddr);
                        if (normalizedAf != null && claimedShaByCanonical.containsKey(normalizedAf)) {
                            afAddr = normalizedAf;
                        } else {
                            continue;
                        }
                    } catch (RuntimeException ignored) {
                        continue;
                    }
                }
                String claimedSha = claimedShaByCanonical.get(afAddr);
                if (claimedSha == null || af.getContentHash() == null || claimedSha.equals(af.getContentHash())) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    private RestoreSelection selectManifestForRestore(MediaLibrary library, CollectionManifest source,
                                                       String sourceLocator, MetadataLocationStore sourceStore, MetadataLocationStore formal) {
        var sg = source.group();
        String ownedLocator = LibraryKeys.manifestRelativePath(
                library.getId(), library.getName(), sg.workKey(), sg.groupKey());
        Map<String, Object> provenance = new HashMap<>();
        provenance.put("restoredFromManifestLocator", sourceLocator);

        if (formal.exists(ownedLocator)) {
            byte[] ownedBytes = formal.read(ownedLocator);
            CollectionManifest owned = validateOwnedManifest(library, source, ownedLocator, ownedBytes, formal);
            Map<String, Object> adopted = nullSafe(owned.group().adoptedMetadata());
            if (owned.group().cover() != null && owned.group().cover().relativePath() != null
                    && !owned.group().cover().relativePath().isBlank()) {
                adopted.put("coverRelativePath", owned.group().cover().relativePath());
            }
            provenance.put("restoredOwnedManifestLocator", ownedLocator);
            return new RestoreSelection(owned, ownedLocator, codec.sha256(ownedBytes), adopted, provenance);
        }
        return writeOwnedManifestFromSource(library, source, sourceLocator, sourceStore, formal, provenance);
    }

    /**
     * 复用本库正式副本前的硬校验：可解析、类型/版本支持、库身份与组键匹配、封面定位属于本库命名空间
     * 且字节指纹与清单声明一致。任一项不满足即显式冲突——调用方落 FAILED，不允许带混用资料成功返回。
     */
    private CollectionManifest validateOwnedManifest(MediaLibrary library, CollectionManifest source,
                                                      String ownedLocator, byte[] ownedBytes,
                                                      MetadataLocationStore formal) {
        CollectionManifest owned;
        try {
            owned = codec.read(ownedBytes);
        } catch (RuntimeException failure) {
            throw new ManifestRestoreConflictException(
                    "本库正式清单损坏或不可解析，拒绝混用来源资料恢复: " + ownedLocator
                            + "（" + truncate(failure.getMessage()) + "）", failure);
        }
        if (!CollectionManifest.KIND.equals(owned.kind())
                || owned.manifestVersion() > CollectionManifest.CURRENT_VERSION) {
            throw new ManifestRestoreConflictException(
                    "本库正式清单类型或版本不受支持，拒绝恢复: " + ownedLocator);
        }
        if (owned.library() == null || !library.getName().equals(owned.library().name())) {
            String actualName = owned.library() == null ? "<null>" : owned.library().name();
            throw new ManifestRestoreConflictException(
                    "本库正式清单库身份不匹配：清单属于 <" + actualName + ">，当前库为 <"
                            + library.getName() + ">，拒绝混用恢复: " + ownedLocator);
        }
        var og = owned.group();
        var sg = source.group();
        if (og == null || !sg.workKey().equals(og.workKey()) || !sg.groupKey().equals(og.groupKey())) {
            throw new ManifestRestoreConflictException(
                    "本库正式清单组键与来源清单不一致，拒绝混用恢复: " + ownedLocator);
        }
        CollectionManifest.CoverPortable cover = og.cover();
        if (cover != null && cover.relativePath() != null && !cover.relativePath().isBlank()) {
            String namespacePrefix = "covers/"
                    + LibraryKeys.libraryNamespace(library.getId(), library.getName()) + "/";
            if (!cover.relativePath().startsWith(namespacePrefix)) {
                throw new ManifestRestoreConflictException(
                        "本库正式清单封面定位不属于本库命名空间，拒绝恢复: " + cover.relativePath());
            }
            if (!formal.exists(cover.relativePath())) {
                throw new ManifestRestoreConflictException(
                        "本库正式清单声明的封面缺失或不可读取，拒绝伪装成功恢复: " + cover.relativePath());
            }
            String actualCoverSha;
            try {
                actualCoverSha = codec.sha256(formal.read(cover.relativePath()));
            } catch (RuntimeException failure) {
                throw new ManifestRestoreConflictException(
                        "本库正式清单封面不可读取，拒绝伪装成功恢复: " + cover.relativePath()
                                + "（" + truncate(failure.getMessage()) + "）", failure);
            }
            if (!java.util.Objects.equals(actualCoverSha, cover.sha256())) {
                throw new ManifestRestoreConflictException(
                        "本库正式清单封面指纹不匹配，拒绝混用恢复: " + cover.relativePath());
            }
        }
        return owned;
    }

    /**
     * B1 收口：本库尚无正式副本时，为新恢复的组确定本库独立的正式资料归属。
     * 来源清单/封面只读取；本库命名空间下没有独立副本时才写入，任何情况下都不覆盖来源位置。
     * 写失败直接抛出：由分项捕获落 FAILED，绝不会带着来源 locator 落账而在后续同步中跨库覆盖。
     */
    private RestoreSelection writeOwnedManifestFromSource(MediaLibrary library, CollectionManifest manifest,
                                                          String sourceLocator, MetadataLocationStore sourceStore, MetadataLocationStore formal,
                                                          Map<String, Object> provenance) {
        var g = manifest.group();
        String ownedLocator = LibraryKeys.manifestRelativePath(
                library.getId(), library.getName(), g.workKey(), g.groupKey());

        Map<String, Object> adopted = nullSafe(g.adoptedMetadata());
        CollectionManifest.GroupPortable groupPortable = g;

        // 封面与清单同等隔离：来源封面路径只读取，本库封面在自己的命名空间下落独立副本。
        if (g.cover() != null && g.cover().relativePath() != null && !g.cover().relativePath().isBlank()) {
            String sourceCoverRel = g.cover().relativePath();
            String ownedCoverRel = LibraryKeys.coverRelativePath(library.getId(), library.getName(),
                    g.workKey(), g.groupKey(), extensionOf(sourceCoverRel));
            if (sourceStore != formal || !ownedCoverRel.equals(sourceCoverRel)) {
                if (!formal.exists(ownedCoverRel)) {
                    byte[] coverBytes=sourceStore.read(sourceCoverRel);
                    if(g.cover().sha256()!=null&&!g.cover().sha256().equals(codec.sha256(coverBytes)))
                        throw new ManifestRestoreConflictException("来源封面与清单指纹不一致");
                    formal.write(ownedCoverRel, coverBytes);
                }
                adopted.put("coverRelativePath", ownedCoverRel);
                provenance.put("restoredFromCoverLocator", sourceCoverRel);
                groupPortable = new CollectionManifest.GroupPortable(g.workKey(), g.groupKey(), g.title(),
                        g.mediaType(), g.organizationMode(), g.status(), g.versionTraits(), g.sourceSnapshot(),
                        adopted, g.lockedFields(), g.automationLocked(), g.revision(),
                        new CollectionManifest.CoverPortable(ownedCoverRel, g.cover().sha256()));
            }
        }

        String effectiveLocator;
        String effectiveSha;
        CollectionManifest chosen;
        if (sourceStore == formal && ownedLocator.equals(sourceLocator)) {
            // 同库灾备恢复：来源本就位于本库命名空间，直接沿用，不重写。
            effectiveLocator = sourceLocator;
            effectiveSha = codec.sha256(formal.read(sourceLocator));
            chosen = manifest;
        } else {
            // 清单头改写为本库身份，保证后续淘汰身份校验与可携带恢复口径一致。
            CollectionManifest rehomed = new CollectionManifest(
                    CollectionManifest.KIND, CollectionManifest.CURRENT_VERSION,
                    LocalDateTime.now().toString(),
                    new CollectionManifest.LibraryPortable(library.getName(), library.getAllowedMediaTypes()),
                    groupPortable, manifest.entries(), manifest.groupFiles());
            byte[] ownedBytes = codec.write(rehomed);
            formal.write(ownedLocator, ownedBytes);
            effectiveLocator = ownedLocator;
            effectiveSha = codec.sha256(ownedBytes);
            chosen = rehomed;
        }
        return new RestoreSelection(chosen, effectiveLocator, effectiveSha, adopted, provenance);
    }

    private static String extensionOf(String relativePath) {
        int dot = relativePath.lastIndexOf('.');
        if (dot < 0 || dot == relativePath.length() - 1) return "bin";
        return relativePath.substring(dot + 1).replaceAll("[^a-zA-Z0-9]", "");
    }

    private FileOutcome restoreFile(MediaLibrary library, CollectionGroup group, CollectionEntry entry,
                                    CollectionManifest.FilePortable f, MediaLibraryDirectory mediaRoot) {
        StorageNode node;
        String absolute;
        String resourceRoot;
        boolean verified;
        if(mediaRoot!=null) {
            node=storageNodes.findById(mediaRoot.getStorageNodeId()).orElseThrow();
            resourceRoot=mediaRoot.getRootPath();
            if("LOCAL".equalsIgnoreCase(node.getProviderType())) {
                Path root=Path.of(resourceRoot).toAbsolutePath().normalize();
                resourceRoot=root.toString();
                Path body=root.resolve(f.rootRelativePath()).normalize();
                if(!body.startsWith(root))return FileOutcome.MISSING;
                // 实际在册引用先于删除权威：本组已挂账（同节点/同址/同哈希）的文件不是旧清单复活，
                // 共享归档在仍有在册收藏引用时必须保持 SKIPPED——CONDEMNED 只挡「重新落账」，不挡
                // 独立建立的在册引用继续存在；最后一条引用解除后此条件不成立，下面的删除权威才生效。
                // 但 SKIPPED 必须以本地字节真实存在、真实路径仍在库根内且指纹一致为前提：仅凭数据库
                // 在册链接不得把确实缺失、指纹已变或借符号链接越出库根的本地文件当正常。真实路径核验
                // 先于读取/哈希——越界文件即使哈希恰好一致也不得借道读取库外字节；越界或
                // 缺失/指纹变化落入下面的存在性/真实路径/指纹核验判 MISSING。
                if(alreadyRegisteredInGroup(group,node,body.toString(),f.sha256())
                        && Files.isRegularFile(body)
                        && realPathWithinRoot(body,root)
                        && f.sha256().equals(DigestUtil.computeContentHash(body)))return FileOutcome.SKIPPED;
                // 与无 mediaRoot 分支同序：显式删除权威（PENDING/DELETED/RELEASED）先于磁盘存在性
                // 核验——定时回收后字节已不在时，必须仍判 CONDEMNED 触发零文件组回滚，而不是
                // 落入普通 MISSING 留下空壳组；指纹比对保证同路径合法新化身不被旧权威误伤。
                if(trashFiles.existsCondemned(node.getId(),body.toString(),f.sha256(),CONDEMNED_STATUSES))return FileOutcome.CONDEMNED;
                if(!Files.isRegularFile(body))return FileOutcome.MISSING;
                if(!realPathWithinRoot(body,root))return FileOutcome.MISSING;
                absolute=body.toString();verified=true;
                if(!f.sha256().equals(DigestUtil.computeContentHash(body)))return FileOutcome.MISSING;
            } else {
                var adapter=adapters.getAdapter(node.getProviderType());
                var store=new StorageMetadataLocationStore(node,adapter,resourceRoot);
                var file=store.locate(f.rootRelativePath()).filter(v->!v.isDirectory());
                if(file.isEmpty())return missingRemoteFile(node,adapter,resourceRoot,store,f);
                if(file.get().getSize()==null||file.get().getSize()!=f.size())return FileOutcome.MISSING;
                absolute=file.get().getRemotePath();verified=false; // Metadata indexing does not download the body.
                // 同 LOCAL 分支：在册引用优先，远端不下载正文，仅凭在册行的节点/地址/指纹判定。
                if(alreadyRegisteredInGroup(group,node,absolute,f.sha256()))return FileOutcome.SKIPPED;
            }
            // 显式删除权威优先于磁盘现状：正文即使仍在（PENDING 等待回收、RELEASED 登记解除
            // 但字节保留）也不得重新登记。指纹比对使同路径的合法新化身不被旧删除事实误伤
            // （无指纹历史行仍 fail-closed）。
            if(trashFiles.existsCondemned(node.getId(),absolute,f.sha256(),CONDEMNED_STATUSES))return FileOutcome.CONDEMNED;
            if(alreadyRegisteredInGroup(group,node,absolute,f.sha256()))return FileOutcome.SKIPPED;
        } else {
            if(collectionFiles.existsByContentSha256AndGroupLibraryId(f.sha256(),library.getId()))return FileOutcome.SKIPPED;
            node=storageNodes.findByName(f.storageName()).orElse(null);
            if(node==null)return FileOutcome.MISSING;
            resourceRoot=directories.findByLibraryId(library.getId()).stream().filter(d->d.getStorageNodeId().equals(node.getId()))
                    .map(MediaLibraryDirectory::getRootPath).findFirst().orElse(null);
            if(resourceRoot==null)return FileOutcome.MISSING;
            absolute=joinPath(resourceRoot,f.rootRelativePath());verified=true;
            // 删除权威先于存在性/哈希核验：DELETED 行对应的物理文件可能已不在，
            // 否则会落入普通 MISSING 而把显式删除误当灾备缺失；权威带指纹，同路径新化身放行。
            if(trashFiles.existsCondemned(node.getId(),absolute,f.sha256(),CONDEMNED_STATUSES))return FileOutcome.CONDEMNED;
            if(!"LOCAL".equalsIgnoreCase(node.getProviderType())) {
                var adapter=adapters.getAdapter(node.getProviderType());
                var store=new StorageMetadataLocationStore(node,adapter,resourceRoot);
                var file=store.locate(f.rootRelativePath()).filter(v->!v.isDirectory());
                if(file.isEmpty())return missingRemoteFile(node,adapter,resourceRoot,store,f);
                return trashFiles.existsCondemned(node.getId(),file.get().getRemotePath(),f.sha256(),CONDEMNED_STATUSES)
                        ? FileOutcome.CONDEMNED : FileOutcome.MISSING;
            }
            if(!Files.isRegularFile(Path.of(absolute))
                    ||!f.sha256().equals(DigestUtil.computeContentHash(Path.of(absolute))))return FileOutcome.MISSING;
        }
        String role = f.role() == null ? LibraryEnums.CollectionFileRole.FORMAL_MEDIA : f.role();
        boolean recordingTrack = entry != null && LibraryEnums.CollectionFileRole.FORMAL_MEDIA.equals(role)
                && Boolean.TRUE.equals(nullSafe(group.getVersionTraits()).get("audiobook"))
                && ("MP3".equalsIgnoreCase(f.mediaFormat()) || "M4B".equalsIgnoreCase(f.mediaFormat()));
        var details = new LinkedHashMap<String, Object>(Map.of("restoredFromManifest", true,
                "rootRelativePath", f.rootRelativePath(), "fingerprintVerified", verified, "supplement", f.supplement()));
        if (recordingTrack) {
            var traits = nullSafe(entry.getTraits());
            details.put("audiobook", true);
            details.put("assetRole", "ORIGINAL_SOURCE");
            if (traits.get("trackTitle") instanceof String title) details.put("trackTitle", title);
            if (traits.get("durationMillis") instanceof Number duration) details.put("durationMillis", duration);
            if (traits.get("chapters") instanceof List<?> chapters) details.put("chapters", chapters);
        }
        AssetFile assetFile = assetFiles.save(AssetFile.builder()
                .assetId(group.getAssetId()).storageNodeId(node.getId()).remotePath(absolute)
                .fileName(f.fileName()).fileSize(f.size()).mimeType(f.mimeType())
                .mediaCategory(mediaCategoryOf(f.mediaFormat())).mediaFormat(f.mediaFormat())
                .mediaDetails(details)
                .publicationPurpose(recordingTrack ? "ORIGINAL_SOURCE" : null)
                .resourceRoot(recordingTrack ? resourceRoot : null)
                .contentHash(f.sha256()).resourceState("AVAILABLE")
                .resourceCheckedAt(verified?LocalDateTime.now():null).build());
        collectionFiles.save(CollectionFile.builder()
                .groupId(group.getId()).entryId(entry == null ? null : entry.getId()).assetFileId(assetFile.getId())
                .fileRole(role)
                .position(f.position()).contentSha256(f.sha256())
                .coverageNote(f.coverageNote()).build());
        return FileOutcome.RESTORED;
    }

    private FileOutcome missingRemoteFile(StorageNode node, StorageAdapter adapter, String root,
            StorageMetadataLocationStore store, CollectionManifest.FilePortable file) {
        // Portable paths use names; deletion receipts retain the now-missing opaque file ID.
        String relative=file.rootRelativePath();
        int separator=relative.lastIndexOf('/');
        String parent=separator<0 ? adapter.canonicalPath(node,root)
                : store.locate(relative.substring(0,separator)).filter(v->v.isDirectory()).map(v->v.getRemotePath()).orElse(null);
        return parent!=null && trashFiles.existsByStorageNodeIdAndRestorePathAndExpectedContentHashAndStatusIn(
                node.getId(),joinPath(parent,relative.substring(separator+1)),file.sha256(),CONDEMNED_STATUSES)
                ? FileOutcome.CONDEMNED : FileOutcome.MISSING;
    }

    /**
     * 本组是否已实际在册引用该归档（collection_files 经 asset_files 定位到同节点/同址/同指纹行）。
     * 共享归档的存活以实际在册引用为准，而不是发布登记数量：已挂账文件命中旧删除权威时按
     * SKIPPED 保留现状，只有在没有任何在册引用时 CONDEMNED 才阻止旧清单重新落账。
     */
    private boolean alreadyRegisteredInGroup(CollectionGroup group,StorageNode node,String absolute,String sha256) {
        return collectionFiles.findByGroupIdOrderByPositionAsc(group.getId()).stream().anyMatch(link->
                assetFiles.findById(link.getAssetFileId()).map(af->node.getId().equals(af.getStorageNodeId())
                        &&absolute.equals(af.getRemotePath())&&sha256.equals(af.getContentHash())).orElse(false));
    }

    /**
     * 真实路径（解析符号链接后）是否仍在库根内。读取/哈希前的路径边界守卫：词法路径在根内
     * 不足以证明安全，符号链接可指向库外字节；越界即拒，避免借道符号链接读取或哈希库外文件。
     */
    private boolean realPathWithinRoot(Path body,Path root) {
        try { return body.toRealPath().startsWith(root.toRealPath()); }
        catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
    }

    private String mediaCategoryOf(String format) {
        try {
            return com.unifiedmedia.cms.pipeline.core.MediaFormat.valueOf(format).getCategory().name();
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }

    private static String joinPath(String root, String relative) {
        String r = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        String rel = relative.startsWith("/") ? relative.substring(1) : relative;
        return r + "/" + rel;
    }

    private static Map<String, Object> nullSafe(Map<String, Object> map) {
        return map == null ? new HashMap<>() : new HashMap<>(map);
    }

    private static <T> List<T> nullSafeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String truncate(String message) {
        if (message == null) return null;
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
