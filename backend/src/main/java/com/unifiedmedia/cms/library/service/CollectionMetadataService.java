package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.store.LocalMetadataCache;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 收藏资料的采用、锁、修订同步与缓存生命周期。
 * 数据库修订/待办与正式资料文件按同一 revision 协调；未确认写回只报 PENDING_SYNC，
 * 绝不在写入失败时假报“数据库与文件均已保存”。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CollectionMetadataService {

    private final MediaLibraryRepository libraries;
    private final CollectionGroupRepository groups;
    private final CollectionEntryRepository entries;
    private final CollectionFileRepository files;
    private final AssetFileRepository assetFiles;
    private final StorageNodeRepository storageNodes;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapters;
    private final CollectionMetadataRevisionRepository revisions;
    private final MediaLibraryDirectoryRepository libraryDirectories;
    private final ManifestCodec codec;
    private final LibraryStoreFactory storeFactory;
    private final LibraryPathPolicy pathPolicy;
    private final LibraryCacheCoordinator cacheCoordinator;
    private final com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter sidecarWriter;

    // ------------------------------------------------------------------ 路径归属

    /**
     * 组级清单相对路径的唯一口径（二轮返工 A1/A2）：
     * 已落账的 formalLocator 优先（跨库恢复继承的正式位、策略切换后的定位都持久在组行上），
     * 未落账时按库命名空间＋可携带作品/组键稳定推导。同包查询/淘汰/同步共用，避免多处漂移。
     */
    static String manifestRelativeOf(MediaLibrary library, CollectionGroup group) {
        String locator = group.getFormalLocator();
        if (locator != null && !locator.isBlank()) return locator;
        return LibraryKeys.manifestRelativePath(library.getId(), library.getName(),
                group.getWorkKey(), group.getGroupKey());
    }

    // ------------------------------------------------------------------ 清单组装

    @Transactional(readOnly = true)
    public CollectionManifest buildManifest(UUID groupId) {
        CollectionGroup group = requireGroup(groupId);
        MediaLibrary library = requireLibrary(group.getLibraryId());
        List<CollectionEntry> orderedEntries = entries.findByGroupIdOrderByPositionAsc(groupId);
        List<CollectionFile> groupFiles = files.findByGroupIdOrderByPositionAsc(groupId);

        List<MediaLibraryDirectory> directories = libraryDirectories.findByLibraryId(library.getId());
        List<CollectionManifest.EntryPortable> entryPortables = new ArrayList<>();
        Map<UUID, List<CollectionManifest.FilePortable>> filesByEntry = new HashMap<>();
        List<CollectionManifest.FilePortable> looseFiles = new ArrayList<>();
        for (CollectionFile cf : groupFiles) {
            CollectionManifest.FilePortable portable = toPortable(cf, library, directories);
            if (cf.getEntryId() == null) looseFiles.add(portable);
            else filesByEntry.computeIfAbsent(cf.getEntryId(), k -> new ArrayList<>()).add(portable);
        }
        for (CollectionEntry entry : orderedEntries) {
            entryPortables.add(new CollectionManifest.EntryPortable(
                    entry.getSourceKey(), entry.getDisplayName(), entry.getPosition(),
                    entry.getCoverage(), entry.getTraits(), entry.getPublicationMetadata(),
                    entry.getLockedFields(), filesByEntry.getOrDefault(entry.getId(), List.of())));
        }

        CollectionManifest.CoverPortable cover = null;
        Object coverRel = group.getAdoptedMetadata().get("coverRelativePath");
        Object coverSha = group.getAdoptedMetadata().get("coverSha256");
        if (coverRel instanceof String rel) {
            cover = new CollectionManifest.CoverPortable(rel, coverSha instanceof String s ? s : null);
        }

        return new CollectionManifest(
                CollectionManifest.KIND, CollectionManifest.CURRENT_VERSION,
                LocalDateTime.now().toString(),
                new CollectionManifest.LibraryPortable(library.getName(), library.getAllowedMediaTypes()),
                new CollectionManifest.GroupPortable(
                        group.getWorkKey(), group.getGroupKey(), group.getTitle(),
                        mediaTypeOf(group), group.getOrganizationMode(), group.getStatus(),
                        com.unifiedmedia.cms.library.text.TextAssemblySelection.portableTraits(group.getVersionTraits()), group.getSourceSnapshot(), group.getAdoptedMetadata(),
                        group.getLockedFields(), group.isAutomationLocked(), group.getMetadataRevision(), cover),
                entryPortables, looseFiles);
    }

    private CollectionManifest.FilePortable toPortable(CollectionFile cf, MediaLibrary library,
                                                       List<MediaLibraryDirectory> directories) {
        AssetFile af = assetFiles.findById(cf.getAssetFileId())
                .orElseThrow(() -> new IllegalStateException("收藏文件缺少物理定位: " + cf.getAssetFileId()));
        StorageNode node = storageNodes.findById(af.getStorageNodeId())
                .orElseThrow(() -> new IllegalStateException("物理文件的存储节点不存在: " + af.getStorageNodeId()));
        String rootRelative = rootRelativePath(directories, node.getId(), af.getRemotePath());
        return new CollectionManifest.FilePortable(
                node.getName(), rootRelative, af.getFileName(), cf.getContentSha256(),
                af.getFileSize() == null ? 0L : af.getFileSize(),
                af.getMediaFormat(), af.getMimeType(), cf.getFileRole(), cf.getPosition(),
                cf.getCoverageNote(),com.unifiedmedia.cms.library.manifest.SupplementMetadata.from(af.getMediaDetails().get("supplement")));
    }

    /** 物理定位的可携带表达：节点名＋登记根内相对路径，绝不写死节点 UUID/本机绝对路径。 */
    private String rootRelativePath(List<MediaLibraryDirectory> directories, UUID nodeId, String remotePath) {
        var candidates=directories.stream().filter(d->d.getStorageNodeId().equals(nodeId))
                .filter(d->remotePath.startsWith(d.getRootPath().replaceAll("/+$","")+"/"))
                .sorted(Comparator.comparingInt((MediaLibraryDirectory d)->d.getRootPath().length()).reversed()).toList();
        if(candidates.isEmpty())throw new IllegalStateException("资源不在库的已登记目录内，无法导出相对位置");
        var root=candidates.get(0);var node=storageNodes.findById(nodeId).orElseThrow();
        return new com.unifiedmedia.cms.library.store.StorageMetadataLocationStore(node,adapters.getAdapter(node.getProviderType()),root.getRootPath()).relativePath(remotePath);
    }

    /** Carry clean 3-layer sidecars (work.json + <stem>.json + optional <stem>.ocr.txt + cover.<ext>) beside media. */
    private void writePortableManifest(MediaLibrary library, CollectionGroup groupEntity, CollectionManifest manifest,
                                       MetadataLocationStore formal, byte[] publishedCover) {
        var content = libraryDirectories.findByLibraryId(library.getId()).stream()
                .filter(d -> "MEDIA_FORMAL".equals(d.getRole())).findFirst();
        if (content.isEmpty()) return;
        var root = content.get();
        var destination = storeFactory.formalStore(root.getStorageNodeId(), root.getRootPath());
        var g = manifest.group();
        String workDir = WorkDirectoryLayout.workDirOf(manifest);
        String coverFileName = null;
        String coverSha256 = null;
        var cover = g.cover();
        if (cover != null) {
            String extension = cover.relativePath().contains(".")
                    ? cover.relativePath().substring(cover.relativePath().lastIndexOf('.') + 1).replaceAll("[^a-zA-Z0-9]", "")
                    : "jpg";
            String locator = WorkDirectoryLayout.workCoverPath(workDir, extension);
            byte[] coverBytes = publishedCover != null && Objects.equals(cover.sha256(), codec.sha256(publishedCover))
                    ? publishedCover : formal.read(cover.relativePath());
            if (!destination.exists(locator) || !java.util.Arrays.equals(destination.read(locator), coverBytes)) {
                destination.write(locator, coverBytes);
            }
            coverFileName = WorkDirectoryLayout.fileNameOf(locator);
            coverSha256 = cover.sha256();
        }
        List<com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter.ItemEntry> items = buildSidecarItems(groupEntity, manifest);
        UUID versionId = items.stream().map(i -> i.mediaFile() == null ? null : i.mediaFile().getContentVersionId())
                .filter(Objects::nonNull).findFirst().orElse(null);
        Map<String, Object> adoptedWithLocks = new LinkedHashMap<>(g.adoptedMetadata() == null ? Map.of() : g.adoptedMetadata());
        if (g.lockedFields() != null && !g.lockedFields().isEmpty()) {
            adoptedWithLocks.put("lockedFields", g.lockedFields());
        }
        sidecarWriter.writePackage(
                destination,
                workDir,
                g.mediaType(),
                groupEntity.getAssetId(),
                versionId,
                adoptedWithLocks,
                coverFileName,
                coverSha256,
                items);
    }

    private List<com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter.ItemEntry> buildSidecarItems(
            CollectionGroup groupEntity, CollectionManifest manifest) {
        var result = new ArrayList<com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter.ItemEntry>();
        var cfBySha = new HashMap<String, AssetFile>();
        for (CollectionFile cf : files.findByGroupIdOrderByPositionAsc(groupEntity.getId())) {
            assetFiles.findById(cf.getAssetFileId()).ifPresent(af -> {
                if (af.getContentHash() != null) cfBySha.putIfAbsent(af.getContentHash(), af);
            });
        }
        boolean multiPart = manifest.entries() != null && (manifest.entries().size() > 1
                || !"SINGLE".equalsIgnoreCase(groupEntity.getOrganizationMode()));
        if (manifest.entries() != null) {
            for (var entry : manifest.entries()) {
                com.unifiedmedia.cms.library.sidecar.SidecarModels.Coordinate part = null;
                if (multiPart) {
                    String kind = entry.coverage() != null && entry.coverage().get("kind") instanceof String k
                            ? k : "VOLUME";
                    Integer idx = entry.coverage() != null && entry.coverage().get("ordinal") instanceof Number n
                            ? n.intValue() : entry.position();
                    part = new com.unifiedmedia.cms.library.sidecar.SidecarModels.Coordinate(kind, idx, entry.displayName());
                }
                for (var fp : entry.files()) {
                    AssetFile af = fp.sha256() == null ? null : cfBySha.get(fp.sha256());
                    if (af == null) {
                        af = AssetFile.builder()
                                .fileName(fp.fileName())
                                .mediaFormat(fp.mediaFormat())
                                .fileSize(fp.size())
                                .contentHash(fp.sha256())
                                .build();
                    }
                    result.add(new com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter.ItemEntry(
                            fp.rootRelativePath(), af, null, null, null, part));
                }
            }
        }
        return result;
    }

    private String mediaTypeOf(CollectionGroup group) {
        Object value = group.getSourceSnapshot().get("mediaType");
        return value instanceof String s ? s : "BOOK";
    }

    // ------------------------------------------------------------------ 同步

    /** 组装并把当前修订写到正式位置；失败保留 PENDING 待同步项并保护缓存。 */
    @Transactional
    public Map<String, Object> syncManifest(UUID groupId) {
        return syncManifest(groupId, null, null);
    }

    /** A text comparison changes a trait in the library manifest. Work/item sidecars do not contain it. */
    @Transactional
    public Map<String, Object> syncTextComparisonManifest(UUID groupId, int comparisonRevision) {
        return syncManifest(groupId, null, comparisonRevision);
    }

    private Map<String, Object> syncManifest(UUID groupId, byte[] publishedCover, Integer comparisonRevision) {
        CollectionGroup group = groups.lockForMetadata(groupId)
                .orElseThrow(() -> new IllegalArgumentException("收藏版本组不存在: " + groupId));
        MediaLibrary library = requireLibrary(group.getLibraryId());

        byte[] bytes = null;
        String relative = manifestRelativeOf(library, group);

        // 同一 revision 重扫/重试只复用原修订行，不制造重复版本；revision 仅在资料变更时递增。
        CollectionMetadataRevision pending = revisions.findByGroupIdAndRevision(groupId, group.getMetadataRevision())
                .orElseGet(() -> CollectionMetadataRevision.builder()
                        .groupId(groupId).revision(group.getMetadataRevision()).build());
        pending.setState("PENDING");
        pending.setLastError(null);
        pending = revisions.save(pending);

        Map<String, Object> result = new LinkedHashMap<>();
        try {
            CollectionManifest manifest = buildManifest(groupId);
            bytes=codec.write(manifest);String sha=codec.sha256(bytes);
            pending.setManifestSha256(sha);
            // 组固定了正式位置时写回原位（历史资料不因库级配置变更被改指），新组跟随库级当前位置。
            MetadataLocationStore formal = storeFactory.formalStore(library, group);
            formal.write(relative, bytes);
            LocalMetadataCache cache = storeFactory.cache(library);
            cache.put(relative, bytes);
            boolean sidecarsAlreadySynced = comparisonRevision != null && comparisonRevision == group.getMetadataRevision()
                    && revisions.findByGroupIdAndRevision(groupId, comparisonRevision - 1)
                            .filter(previous -> "SYNCED".equals(previous.getState())).isPresent();
            if (!sidecarsAlreadySynced) writePortableManifest(library, group, manifest, formal, publishedCover);

            pending.setState("SYNCED");
            pending.setSyncedAt(LocalDateTime.now());
            revisions.save(pending);

            group.setSyncState(LibraryEnums.SyncState.SYNCED);
            group.setFormalLocator(relative);
            group.setManifestSha256(sha);
            group.setCachedManifestPath(cache.cacheRoot().resolve(relative).toString());
            group.setLastSyncError(null);
            groups.save(group);
            result.put("syncState", LibraryEnums.SyncState.SYNCED);
            result.put("formalLocator", relative);
            result.put("manifestSha256", sha);
        } catch (Exception failure) {
            // 持久待办保留 PENDING；本地缓存尽最大努力保留，淘汰受保护。
            LocalMetadataCache cache = safeCache(library);
            if (cache != null && bytes != null) cache.put(relative, bytes);
            String safeFailure = formatSyncFailure(failure);
            pending.setLastError(truncate(safeFailure));revisions.save(pending);
            group.setSyncState(LibraryEnums.SyncState.PENDING_SYNC);
            if(cache!=null && bytes!=null)group.setCachedManifestPath(cache.cacheRoot().resolve(relative).toString());
            group.setLastSyncError(truncate(safeFailure));
            groups.save(group);
            String site=java.util.Arrays.stream(failure.getStackTrace()).filter(frame->frame.getClassName().startsWith("com.unifiedmedia."))
                    .findFirst().map(frame->frame.getClassName()+"#"+frame.getMethodName()+":"+frame.getLineNumber()).orElse("external");
            log.warn("[LibraryMetadata] 正式写回失败，保留待同步: group={} type={} site={} reason={}",
                    groupId, failure.getClass().getSimpleName(), site, safeFailure);
            result.put("syncState", LibraryEnums.SyncState.PENDING_SYNC);
            result.put("error", truncate(safeFailure));
        }
        return result;
    }

    private static String formatSyncFailure(Throwable failure) {
        if (failure instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException spe) {
            String stage = switch (spe.operation()) {
                case CHECK_DIRECTORY -> "查目录阶段失败";
                case CREATE_DIRECTORY -> "创建目录阶段失败";
                case UPLOAD -> "上传清单阶段失败";
                case VERIFY_TARGET -> "核验清单阶段失败";
                case NONE -> "写回清单失败";
            };
            String detail = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(spe.getMessage());
            if (detail == null || detail.isBlank() || detail.equals(spe.code().name())) {
                detail = switch (spe.code()) {
                    case UNAVAILABLE -> "存储服务暂不可用，请稍后重试";
                    case RATE_LIMITED -> "存储请求触发限频，请稍后重试";
                    case AUTH_REQUIRED -> "存储授权已失效，请重新登录";
                    case CONFLICT -> "目标目录存在同名冲突";
                    case INVALID_RESPONSE -> "存储服务返回异常响应";
                    default -> "存储写回未完成";
                };
            }
            return stage + "：" + detail;
        }
        String summarized = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(failure.getMessage());
        return summarized == null || summarized.isBlank() ? "写回清单失败，请稍后重试" : summarized;
    }

    /** 缓存→正式位置回读；正式位置不可用时明确失败，绝不返回空资料冒充。 */
    @Transactional(readOnly = true)
    public byte[] readManifestBytes(UUID groupId) {
        CollectionGroup group = requireGroup(groupId);
        MediaLibrary library = requireLibrary(group.getLibraryId());
        // S1 补：入口快照淘汰世代，回填经协调器门控，与淘汰并发时不能复活已淘汰缓存。
        long readerEpoch = cacheCoordinator.snapshot(library.getId());
        String relative = manifestRelativeOf(library, group);
        LocalMetadataCache primary = storeFactory.cache(library);
        long stamp = cacheCoordinator.enterRead();
        try {
            // 系统缓存优先；旧库历史缓存按同一相对路径兼容读取，不做整目录搬迁。
            for (LocalMetadataCache cache : storeFactory.cacheReaders(library)) {
                if (cache.isCached(relative)) {
                    cache.touch(relative);
                    return cache.read(relative);
                }
            }

            MetadataLocationStore formal;
            try {
                formal = storeFactory.formalStore(library, group);
            } catch (Exception e) {
                throw new MetadataUnavailableException("资料未缓存且正式位置不可用: " + e.getMessage(), e);
            }
            if (!formal.isAvailable()) {
                throw new MetadataUnavailableException("资料未缓存且正式位置当前不可用（离线或故障）");
            }
            try {
                byte[] bytes = formal.read(relative);
                cacheCoordinator.backfill(primary, library.getId(), readerEpoch, relative, bytes);
                return bytes;
            } catch (MetadataUnavailableException e) {
                throw e;
            } catch (Exception e) {
                throw new MetadataUnavailableException("正式资料回读失败: " + e.getMessage(), e);
            }
        } finally {
            cacheCoordinator.exitRead(stamp);
        }
    }

    @Transactional(readOnly = true)
    public CollectionManifest readManifest(UUID groupId) {
        return codec.read(readManifestBytes(groupId));
    }

    // ------------------------------------------------------------------ 采用与锁

    /** 人工采用：允许更新含锁字段（用户显式操作），并可追加锁；随后正式写回。 */
    @Transactional
    public Map<String, Object> manualAdopt(UUID groupId, Map<String, Object> patch, List<String> addLocks) {
        CollectionGroup group = requireGroup(groupId);
        if (patch != null && !patch.isEmpty()) {
            if (group.isAutomationLocked()) {
                // 全量自动锁只阻断自动写入；人工入口要求显式 unlock 标记，避免页面误改。
                if (!Boolean.TRUE.equals(patch.get("_manualOverride"))) {
                    throw new IllegalStateException("该版本组已全量锁定，人工修改需显式解锁操作");
                }
            }
            // 复制为可变 Map：调用方可能传入不可变 Map；协议控制键只用于锁门判断，绝不持久化。
            Map<String, Object> materialized = new HashMap<>(patch);
            materialized.remove("_manualOverride");
            group.getAdoptedMetadata().putAll(materialized);
        }
        if (addLocks != null) {
            for (String field : addLocks) {
                if (!group.getLockedFields().contains(field)) group.getLockedFields().add(field);
            }
        }
        groups.save(group);
        return afterMutation(group);
    }

    /** 自动采用（刮削/扫描）：锁内字段一律跳过，来源原词另存 sourceSnapshot，不覆盖人工资料。 */
    @Transactional
    public Map<String, Object> automatedAdopt(UUID groupId, Map<String, Object> patch,
                                              Map<String, Object> sourceEvidence) {
        CollectionGroup group = requireGroup(groupId);
        if (sourceEvidence != null) group.getSourceSnapshot().putAll(sourceEvidence);
        List<String> skipped = new ArrayList<>();
        if (patch != null && !group.isAutomationLocked()) {
            for (var e : patch.entrySet()) {
                if (group.getLockedFields().contains(e.getKey())) {
                    skipped.add(e.getKey());
                    continue;
                }
                group.getAdoptedMetadata().put(e.getKey(), e.getValue());
            }
        } else if (patch != null) {
            skipped.addAll(patch.keySet());
        }
        groups.save(group);
        Map<String, Object> result = afterMutation(group);
        result.put("lockedSkipped", skipped);
        return result;
    }

    /**
     * 全量设置字段锁（返工 R5）：fields 即调用方期望的完整锁集合，支持真正移除锁；
     * 追加语义只保留在 {@link #manualAdopt} 的 addLocks。页面与接口同口径。
     */
    @Transactional
    public Map<String, Object> lockFields(UUID groupId, List<String> fields, boolean automationLocked) {
        CollectionGroup group = requireGroup(groupId);
        List<String> normalized = fields == null ? new ArrayList<>()
                : fields.stream().filter(f -> f != null && !f.isBlank()).distinct().toList();
        group.setLockedFields(new ArrayList<>(normalized));
        group.setAutomationLocked(automationLocked);
        groups.save(group);
        return afterMutation(group);
    }

    @Transactional
    public Map<String, Object> reorderEntries(UUID groupId, List<UUID> orderedEntryIds) {
        CollectionGroup group = requireGroup(groupId);
        List<CollectionEntry> existing = entries.findByGroupIdOrderByPositionAsc(groupId);
        if (orderedEntryIds == null || orderedEntryIds.size() != existing.size()
                || !new HashSet<>(orderedEntryIds).equals(new HashSet<>(existing.stream().map(CollectionEntry::getId).toList()))) {
            throw new IllegalArgumentException("重排请求必须覆盖组内全部条目且不得增删");
        }
        for (int i = 0; i < orderedEntryIds.size(); i++) {
            UUID entryId = orderedEntryIds.get(i);
            CollectionEntry entry = entries.findById(entryId)
                    .orElseThrow(() -> new IllegalArgumentException("条目不存在: " + entryId));
            entry.setPosition(i);
            entries.save(entry);
        }
        return afterMutation(group);
    }

    private Map<String, Object> afterMutation(CollectionGroup group) {
        return afterMutation(group, null);
    }

    private Map<String, Object> afterMutation(CollectionGroup group, byte[] publishedCover) {
        group.setMetadataRevision(group.getMetadataRevision() + 1);
        groups.save(group);
        return syncManifest(group.getId(), publishedCover, null);
    }

    // ------------------------------------------------------------------ 封面

    @Transactional
    public Map<String, Object> storeCover(UUID groupId, byte[] imageBytes, String extension) {
        CollectionGroup group = requireGroup(groupId);
        MediaLibrary library = requireLibrary(group.getLibraryId());
        String rel = LibraryKeys.coverRelativePath(library.getId(), library.getName(),
                group.getWorkKey(), group.getGroupKey(), extension);
        String sha = codec.sha256(imageBytes);
        MetadataLocationStore formal = storeFactory.formalStore(library, group);
        formal.write(rel, imageBytes);
        LocalMetadataCache primary = storeFactory.cache(library);
        primary.put(rel, imageBytes);
        group.getAdoptedMetadata().put("coverRelativePath", rel);
        group.getAdoptedMetadata().put("coverSha256", sha);
        group.setCachedCoverPath(primary.cacheRoot().resolve(rel).toString());
        groups.save(group);
        Map<String, Object> result = afterMutation(group, imageBytes);
        result.put("coverRelativePath", rel);
        return result;
    }

    @Transactional(readOnly = true)
    public byte[] readCover(UUID groupId) {
        CollectionGroup group = requireGroup(groupId);
        Object relObj = group.getAdoptedMetadata().get("coverRelativePath");
        if (!(relObj instanceof String rel)) throw new MetadataUnavailableException("该版本组没有已登记封面");
        MediaLibrary library = requireLibrary(group.getLibraryId());
        long readerEpoch = cacheCoordinator.snapshot(library.getId());
        var primary = storeFactory.cache(library);
        long stamp = cacheCoordinator.enterRead();
        try {
            for (LocalMetadataCache cache : storeFactory.cacheReaders(library)) {
                if (cache.isCached(rel)) {
                    cache.touch(rel);
                    return cache.read(rel);
                }
            }
            var formal = storeFactory.formalStore(library, group);
            if (!formal.isAvailable()) throw new MetadataUnavailableException("封面未缓存且正式位置当前不可用");
            byte[] bytes = formal.read(rel);
            cacheCoordinator.backfill(primary, library.getId(), readerEpoch, rel, bytes);
            return bytes;
        } finally {
            cacheCoordinator.exitRead(stamp);
        }
    }

    // ------------------------------------------------------------------ 淘汰与保护

    public boolean isEvictionProtected(CollectionGroup group) {
        if (LibraryEnums.SyncState.PENDING_SYNC.equals(group.getSyncState())) return true;
        return revisions.existsByGroupIdAndState(group.getId(), "PENDING");
    }

    /**
     * 逐组缓存占用（系统位置＋旧库历史位置按相对路径合并）。仅统计可重建副本目录内的文件，
     * 正式资料、原书与正文永远不在统计范围内；缺失/不可读由调用方按“统计不完整”处理。
     */
    public record CacheFootprint(long bytes, int files, long lastUsed, List<String> relativePaths) {}

    /** 一个库全部缓存文件的索引：相对路径 → 字节数与最近使用时间（多读位置取最大值）。 */
    private Map<String, CacheFootprint> cacheIndex(MediaLibrary library) {
        return cacheIndex(storeFactory.cacheReaders(library));
    }

    /** 批内复核用：直接对给定读位置建索引，便于在排他临界区内重扫本地文件。 */
    private Map<String, CacheFootprint> cacheIndex(List<LocalMetadataCache> readers) {
        Map<String, long[]> index = new LinkedHashMap<>();
        for (LocalMetadataCache cache : readers) {
            for (LocalMetadataCache.Entry entry : cache.files()) {
                long[] current = index.get(entry.relativePath());
                if (current == null) index.put(entry.relativePath(), new long[]{entry.bytes(), entry.lastModified()});
                else {
                    current[0] = Math.max(current[0], entry.bytes());
                    current[1] = Math.max(current[1], entry.lastModified());
                }
            }
        }
        Map<String, CacheFootprint> out = new LinkedHashMap<>();
        index.forEach((rel, value) -> out.put(rel, new CacheFootprint(value[0], 1, value[1], List.of(rel))));
        return out;
    }

    /** 组在缓存中的可释放相对路径（清单＋已登记封面），不扫描目录、不猜测其他文件。 */
    private List<String> groupCachePaths(MediaLibrary library, CollectionGroup group) {
        List<String> rels = new ArrayList<>();
        rels.add(manifestRelativeOf(library, group));
        Object coverRel = group.getAdoptedMetadata().get("coverRelativePath");
        if (coverRel instanceof String cr && !cr.isBlank()) rels.add(cr);
        return rels;
    }

    /** 缓存占用汇总：总字节、文件数、受保护字节与可释放字节；任何读取失败都标记为不完整。 */
    public record CacheUsage(long bytes, int files, long protectedBytes, int protectedFiles,
                             long reclaimableBytes, int pendingGroups, String state, String detail) {}

    /**
     * 系统缓存页使用的真实占用：受保护副本计入占用但不算可释放；
     * 任一缓存位置不可读或单组核验超时则返回 INCOMPLETE，字节数为“未知”而不是零。
     */
    @Transactional(readOnly = true)
    public CacheUsage cacheUsage(UUID libraryId) {
        MediaLibrary library = requireLibrary(libraryId);
        long deadline = System.currentTimeMillis() + 5_000;
        Map<String, CacheFootprint> index;
        try {
            index = cacheIndex(library);
        } catch (RuntimeException failure) {
            return new CacheUsage(-1, 0, -1, 0, -1, 0, "INCOMPLETE", "缓存目录不可读");
        }
        long total = index.values().stream().mapToLong(CacheFootprint::bytes).sum();
        int files = index.size();
        long protectedBytes = 0;
        int protectedFiles = 0;
        int pending = 0;
        boolean incomplete = false;
        String detail = null;
        Map<String, Boolean> availability = new HashMap<>();
        for (CollectionGroup group : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)) {
            if (System.currentTimeMillis() > deadline) { incomplete = true; detail = "核验超时，统计不完整"; break; }
            List<String> rels = groupCachePaths(library, group);
            long bytes = rels.stream().mapToLong(rel -> index.containsKey(rel) ? index.get(rel).bytes() : 0L).sum();
            int count = (int) rels.stream().filter(index::containsKey).count();
            String reason = evictionProtectionReason(library, group, availability);
            if (reason != null) {
                protectedBytes += bytes;
                protectedFiles += count;
                if ("pending-unsynced".equals(reason)) pending++;
            }
        }
        if (incomplete) {
            return new CacheUsage(-1, files, -1, protectedFiles, -1, pending, "INCOMPLETE", detail);
        }
        return new CacheUsage(total, files, protectedBytes, protectedFiles,
                Math.max(0, total - protectedBytes), pending, "COMPLETE", null);
    }

    /** 其他资源库的可重建副本合计字节数；用于把统一预算折算到单个库的可用额度。 */
    @Transactional(readOnly = true)
    public long totalCacheBytesExcluding(UUID excludedLibraryId) {
        long total = 0;
        for (MediaLibrary library : libraries.findAll()) {
            if (library.getId() != null && library.getId().equals(excludedLibraryId)) continue;
            try {
                total += cacheIndex(library).values().stream().mapToLong(CacheFootprint::bytes).sum();
            } catch (RuntimeException failure) {
                log.warn("[LibraryMetadata] 库缓存统计失败，折算额度时忽略该库: library={} reason={}",
                        library.getId(), failure.getMessage());
            }
        }
        return total;
    }

    /** 按组解析正式位置并缓存可读性，避免同一位置重复建立存储对象。 */
    private String evictionProtectionReason(MediaLibrary library, CollectionGroup group,
                                            Map<String, Boolean> availability) {
        if (isEvictionProtected(group)) return "pending-unsynced";
        MetadataLocationStore formal;
        try {
            formal = storeFactory.formalStore(library, group);
        } catch (Exception e) {
            return "formal-store-unavailable";
        }
        String key = String.valueOf(group.getFormalStorageNodeId()) + "|" + group.getFormalMetadataRoot();
        boolean available = availability.computeIfAbsent(key, ignored -> {
            try { return formal.isAvailable(); } catch (RuntimeException e) { return false; }
        });
        return evictionProtectionReason(library, group, formal, available);
    }

    /** 手动释放：本库全部可释放副本；未同步项与缺少可验证正式副本的组受保护跳过。 */
    @Transactional
    public Map<String, Object> evictCache(UUID libraryId) {
        return evictSelective(libraryId, Long.MAX_VALUE, Long.MAX_VALUE, true);
    }

    /**
     * 系统缓存回收：过期（早于 cutoff）或超出容量（总量大于 maxBytes）时按最近使用顺序逐组释放。
     * 与手动释放共用同一套保护判断；只删组自身记录的缓存路径，不整目录删除，不触碰正式资料。
     */
    @Transactional
    public Map<String, Object> sweepCache(UUID libraryId, long cutoffMillis, long maxBytes) {
        return evictSelective(libraryId, cutoffMillis, maxBytes, false);
    }

    /**
     * 系统统一预算回收（REQ-LIBRARY-01 2026-11-19 复核补）。
     *
     * <p>容量上限针对「所有资源库的可重建副本合计」，不是逐库各给一份额度——否则库越多实际占用越大。
     * 过期项与超限项共用同一套保护判断与最近使用顺序；受保护数据本身已超预算时保留数据，
     * 结果里如实给出 remainingBytes / overBudgetBytes，由界面显示"仍超限"而不是假装清理成功。
     * 任一库统计或路径核对失败只跳过该库并记入 detail，不阻断其他库回收，也不放宽保护。
     *
     * <p>复核 P2 收口（2026-11-19）：
     * <ul>
     *   <li>容量决策与结算使用批内有效占用：盘点与慢速远端资料校验留在锁外，加锁后只重扫本地
     *       缓存索引；盘点与加锁之间普通读取回填的副本同样计入，不会出现「结算回到预算内、
     *       磁盘实际仍超限」的少报；</li>
     *   <li>回填资格以整批完成为界：受影响库世代只在批次结束、释放写锁前统一推进
     *       （{@link LibraryCacheCoordinator#runBatchEviction}），批次中途进入的读请求
     *       拿到的仍是旧世代快照，回填被世代门控丢弃；各库世代仍按库隔离；</li>
     *   <li>部分删除失败不伪装成无事发生：受影响库在首个有副作用的删除前登记，删除中途抛错
     *       时协调器同样在释放写锁前推进世代，结果如实上报已删副本、批内剩余占用与原始原因，
     *       状态为 FAILED。</li>
     * </ul>
     */
    @Transactional
    public Map<String, Object> sweepAll(long cutoffMillis, long maxBytes) {
        record Candidate(MediaLibrary library, List<LocalMetadataCache> readers, CollectionGroup group,
                         List<String> rels, long bytes, long lastUsed) {}
        List<Candidate> global = new ArrayList<>();
        // 批内复核范围：盘点阶段缓存可读的库（盘点失败的库占用本来就未知、不参与本轮结算）。
        List<MediaLibrary> recheckable = new ArrayList<>();
        int libraryCount = 0;
        long totalBytes = 0;
        int protectedGroups = 0;
        List<String> skipped = new ArrayList<>();
        for (MediaLibrary library : libraries.findAll()) {
            libraryCount++;
            Map<String, CacheFootprint> index;
            try {
                index = cacheIndex(library);
            } catch (RuntimeException failure) {
                skipped.add(library.getName() + "：缓存目录不可读");
                log.warn("[LibraryMetadata] 库缓存统计失败，本次不回收该库: library={} reason={}",
                        library.getId(), failure.getMessage());
                continue;
            }
            recheckable.add(library);
            totalBytes += index.values().stream().mapToLong(CacheFootprint::bytes).sum();
            record PendingGroup(CollectionGroup group, List<String> rels, long bytes, long lastUsed) {}
            List<PendingGroup> list = new ArrayList<>();
            Map<String, Boolean> availability = new HashMap<>();
            for (CollectionGroup group : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(library.getId())) {
                if (evictionProtectionReason(library, group, availability) != null) {
                    protectedGroups++;
                    continue;
                }
                List<String> rels = groupCachePaths(library, group);
                List<CacheFootprint> present = rels.stream().filter(index::containsKey)
                        .map(index::get).toList();
                if (present.isEmpty()) continue;
                list.add(new PendingGroup(group, rels,
                        present.stream().mapToLong(CacheFootprint::bytes).sum(),
                        present.stream().mapToLong(CacheFootprint::lastUsed).min().orElse(Long.MAX_VALUE)));
            }
            if (list.isEmpty()) continue;
            // 路径核对在加入全局候选前完成：不通过的库一个候选都不处理，而不是删到一半停下。
            List<LocalMetadataCache> readers;
            try {
                readers = storeFactory.cacheReaders(library);
                pathPolicy.assertCacheEvictionSafe(library,
                        readers.stream().map(LocalMetadataCache::cacheRoot).toList());
            } catch (RuntimeException failure) {
                skipped.add(library.getName() + "：" + failure.getMessage());
                log.warn("[LibraryMetadata] 库缓存路径核对未通过，本次不回收该库: library={} reason={}",
                        library.getId(), failure.getMessage());
                continue;
            }
            for (PendingGroup pending : list) global.add(new Candidate(library, readers, pending.group(),
                    pending.rels(), pending.bytes(), pending.lastUsed()));
        }
        // 跨库合并成单一全局候选并按最近使用从早到晚释放：统一预算与“最久未用先释放”都是
        // 全系统口径，不能按库分批处理——分批会先删 A 库较新的副本而留下 B 库更旧的副本。
        global.sort(Comparator.comparingLong(Candidate::lastUsed));
        java.util.concurrent.atomic.AtomicLong remaining = new java.util.concurrent.atomic.AtomicLong(totalBytes);
        java.util.concurrent.atomic.AtomicInteger evictedGroups = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger evictedFiles = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicLong evictedBytes = new java.util.concurrent.atomic.AtomicLong();
        // 复核 P2：整批删除与结算必须同处一个排他临界区。逐组加锁会在同一库两组之间空出窗口，
        // 读者按已推进的新世代把刚删的第一组从正式位置回填，结算仍按删除口径扣减——
        // 结果少报占用（回到预算内的结论失真），磁盘实际仍超限。批次期间进入的读请求
        // 仍可回读正式资料，但锁释放前才推进世代，其旧世代回填被丢弃。
        // StampedLock 不可重入：批次入口内直接删除，不得再调用逐组加写锁的 runEviction。
        Set<UUID> affected = new HashSet<>();
        java.util.concurrent.atomic.AtomicReference<RuntimeException> batchFailure =
                new java.util.concurrent.atomic.AtomicReference<>();
        try {
            cacheCoordinator.runBatchEviction(affected, () -> {
                // 收口 1：盘点到加锁之间的窗口里，普通读取可能已回填新副本——初始统计不能再用。
                // 批内重扫本地缓存索引（复核缓存占用与淘汰候选），窗口副本计入本轮容量决策与结算；
                // 慢速远端资料校验与保护判断已在锁外盘点完成，不进全局写锁。
                Map<UUID, List<LocalMetadataCache>> freshReaders = new HashMap<>();
                Map<UUID, Map<String, CacheFootprint>> freshIndex = new HashMap<>();
                long freshTotal = 0;
                for (MediaLibrary library : recheckable) {
                    List<LocalMetadataCache> readers;
                    Map<String, CacheFootprint> index;
                    try {
                        readers = storeFactory.cacheReaders(library);
                        index = cacheIndex(readers);
                    } catch (RuntimeException failure) {
                        skipped.add(library.getName() + "：批内复核失败，" + failure.getMessage());
                        log.warn("[LibraryMetadata] 库缓存批内复核失败，本轮不结算该库: library={} reason={}",
                                library.getId(), failure.getMessage());
                        continue;
                    }
                    freshReaders.put(library.getId(), readers);
                    freshIndex.put(library.getId(), index);
                    freshTotal += index.values().stream().mapToLong(CacheFootprint::bytes).sum();
                }
                remaining.set(freshTotal);
                // 收口 1 续：候选按批内有效占用复核——缺失的即已被其他路径释放，自然跳过；
                // 字节与最近使用取批内最新值，保持全局最久未用顺序。
                List<Candidate> executable = new ArrayList<>();
                for (Candidate candidate : global) {
                    Map<String, CacheFootprint> index = freshIndex.get(candidate.library().getId());
                    if (index == null) continue;
                    List<String> present = candidate.rels().stream().filter(index::containsKey).toList();
                    if (present.isEmpty()) continue;
                    executable.add(new Candidate(candidate.library(),
                            freshReaders.get(candidate.library().getId()), candidate.group(), present,
                            present.stream().mapToLong(rel -> index.get(rel).bytes()).sum(),
                            present.stream().mapToLong(rel -> index.get(rel).lastUsed()).min()
                                    .orElse(Long.MAX_VALUE)));
                }
                executable.sort(Comparator.comparingLong(Candidate::lastUsed));
                for (Candidate candidate : executable) {
                    boolean expired = candidate.lastUsed() < cutoffMillis;
                    // 候选全局按最近使用升序：一旦回到预算内且本条不再过期，后续只会更新，无需继续释放。
                    if (!expired && remaining.get() <= maxBytes) break;
                    Map<String, CacheFootprint> index = freshIndex.get(candidate.library().getId());
                    // 收口 3：首个有副作用的删除之前登记受影响库——此后本候选任何一步失败，
                    // 协调器释放写锁前也会推进该库世代，旧读请求不能复活已删副本。
                    affected.add(candidate.library().getId());
                    boolean groupCounted = false;
                    for (String rel : candidate.rels()) {
                        long relBytes = index.get(rel).bytes();
                        boolean relDeleted = false;
                        try {
                            for (LocalMetadataCache cache : candidate.readers()) {
                                if (cache.evict(rel)) {
                                    evictedFiles.incrementAndGet();
                                    relDeleted = true;
                                }
                            }
                        } catch (RuntimeException failure) {
                            // 复核 P2 收口（同一相对路径多份副本删到一半）：系统位置已删、
                            // 旧库历史位置删除失败时，已发生的删除不能从结算里消失——
                            // 按同一预算口径（同一相对路径取各缓存根最大值）重算该路径实际
                            // 释放的占用后如实结算，再原样上抛：剩余占用与磁盘一致、保留失败原因。
                            // 收口三（等大副本）：两份等大副本删剩一份时预算占用未变（差额为零），
                            // 但文件确实删了一个、组确实受影响——组数与文件数按实际删除计，
                            // 预算字节按占用差额计，差额为零也照常计入组数。
                            long freed = freedBudgetedBytes(candidate.readers(), rel, relBytes);
                            if (relDeleted || freed > 0) {
                                remaining.addAndGet(-freed);
                                evictedBytes.addAndGet(freed);
                                if (!groupCounted) {
                                    evictedGroups.incrementAndGet();
                                    groupCounted = true;
                                }
                            }
                            throw failure;
                        }
                        if (!relDeleted) continue;
                        // 逐文件扣减：同一组删到一半失败时，结算仍与磁盘一致。
                        remaining.addAndGet(-relBytes);
                        evictedBytes.addAndGet(relBytes);
                        if (!groupCounted) {
                            evictedGroups.incrementAndGet();
                            groupCounted = true;
                        }
                    }
                    if (!groupCounted) continue;
                    candidate.group().setCachedManifestPath(null);
                    candidate.group().setCachedCoverPath(null);
                    groups.save(candidate.group());
                    log.info("[LibraryMetadata] 系统预算回收副本: library={} group={} bytes={} expired={}",
                            candidate.library().getId(), candidate.group().getGroupKey(), candidate.bytes(), expired);
                }
            });
        } catch (RuntimeException failure) {
            // 收口 3：批次异常退出（协调器已在释放写锁前推进受影响库世代）不伪装成「副本全未变化」：
            // 已删文件与批内占用如实结算，保留原始失败原因，状态 FAILED。
            log.error("[LibraryMetadata] 系统预算整批回收中断: evictedFiles={} evictedGroups={} evictedBytes={} affected={}",
                    evictedFiles.get(), evictedGroups.get(), evictedBytes.get(), affected, failure);
            batchFailure.set(failure);
        }
        long after = Math.max(0, remaining.get());
        Map<String, Object> result = new LinkedHashMap<>();
        if (batchFailure.get() != null) {
            result.put("state", "FAILED");
            String detail = "整批回收中断：" + batchFailure.get().getMessage() + "；已删副本照常生效";
            if (!skipped.isEmpty()) detail += "；" + String.join("；", skipped);
            result.put("detail", detail);
        } else {
            result.put("state", skipped.isEmpty() ? "DONE" : "PARTIAL");
            if (!skipped.isEmpty()) result.put("detail", String.join("；", skipped));
        }
        result.put("libraries", libraryCount);
        result.put("evicted", evictedFiles.get());
        result.put("evictedGroups", evictedGroups.get());
        result.put("evictedBytes", evictedBytes.get());
        result.put("protected", protectedGroups);
        result.put("budgetBytes", maxBytes);
        result.put("remainingBytes", after);
        result.put("overBudget", after > maxBytes);
        result.put("overBudgetBytes", Math.max(0, after - maxBytes));
        return result;
    }

    /**
     * 异常路径结算辅助：同一相对路径在多个缓存根（系统位置＋旧库历史位置）的副本
     * 删到一半失败时，按预算口径（同一相对路径取各缓存根最大值）重算该路径实际释放的占用：
     * 删除前预算记 {@code relBytes}，删除后仍留在任一缓存根的最大副本字节数即未释放部分。
     * 任一根的存在性/大小核对也失败时保守记 0——宁可少报释放，不虚报磁盘状态。
     */
    private long freedBudgetedBytes(List<LocalMetadataCache> readers, String rel, long relBytes) {
        long surviving = 0L;
        try {
            for (LocalMetadataCache cache : readers) {
                if (cache.isCached(rel)) surviving = Math.max(surviving, cache.size(rel));
            }
        } catch (RuntimeException checkFailure) {
            log.warn("[LibraryMetadata] 部分删除后的残留大小核对失败，保守按零释放结算: rel={} reason={}",
                    rel, checkFailure.getMessage());
            return 0L;
        }
        return Math.max(0L, relBytes - surviving);
    }

    private Map<String, Object> evictSelective(UUID libraryId, long cutoffMillis, long maxBytes, boolean releaseAll) {
        MediaLibrary library = requireLibrary(libraryId);
        // 防御性复核：正式/缓存路径若被改坏成重叠，fail-closed，绝不执行可能误删正式资料的清理。
        pathPolicy.assertCacheEvictionSafe(library, storeFactory.cacheReaders(library).stream()
                .map(LocalMetadataCache::cacheRoot).toList());
        List<LocalMetadataCache> readers = storeFactory.cacheReaders(library);
        Map<String, CacheFootprint> index = cacheIndex(library);
        List<String> protectedGroups = new ArrayList<>();
        // 二轮返工 A2：逐组给出可读保护原因，不再只给布尔计数。
        Map<String, String> protectionReasons = new LinkedHashMap<>();
        List<CollectionGroup> candidates = new ArrayList<>();
        Map<String, Boolean> availability = new HashMap<>();
        long totalBytes = index.values().stream().mapToLong(CacheFootprint::bytes).sum();
        for (CollectionGroup group : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)) {
            String reason = evictionProtectionReason(library, group, availability);
            if (reason != null) {
                // 正式副本不可恢复时缓存可能是唯一可读副本：保留并明示原因，绝不删成 409。
                protectedGroups.add(group.getGroupKey());
                protectionReasons.put(group.getGroupKey(), reason);
                continue;
            }
            candidates.add(group);
        }
        candidates.sort(Comparator.comparingLong(group -> groupCachePaths(library, group).stream()
                .mapToLong(rel -> index.containsKey(rel) ? index.get(rel).lastUsed() : Long.MAX_VALUE)
                .min().orElse(Long.MAX_VALUE)));
        // S1 补：整库淘汰在排他临界区内删除并推进世代，读侧回填要么先于删除完成、要么被世代门控丢弃，
        // 杜绝“淘汰已提交、缓存被在途读者复活”导致的首个读后误报 CACHE。
        java.util.concurrent.atomic.AtomicInteger evictedGroups = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger evictedFiles = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicLong evictedBytes = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicLong remainingBytes = new java.util.concurrent.atomic.AtomicLong(totalBytes);
        cacheCoordinator.runEviction(libraryId, () -> {
            for (CollectionGroup group : candidates) {
                List<String> rels = groupCachePaths(library, group);
                List<CacheFootprint> present = rels.stream().filter(index::containsKey)
                        .map(index::get).toList();
                long groupBytes = present.stream().mapToLong(CacheFootprint::bytes).sum();
                long lastUsed = present.stream().mapToLong(CacheFootprint::lastUsed).min().orElse(Long.MAX_VALUE);
                boolean expired = !releaseAll && lastUsed < cutoffMillis;
                // 手动释放不看额度；系统回收只在过期或超容量时动手，且受保护组从不进入候选。
                if (!releaseAll && !expired && remainingBytes.get() <= maxBytes) continue;
                for (String rel : rels) {
                    for (LocalMetadataCache cache : readers) {
                        if (cache.evict(rel)) evictedFiles.incrementAndGet();
                    }
                }
                remainingBytes.addAndGet(-groupBytes);
                evictedGroups.incrementAndGet();
                evictedBytes.addAndGet(groupBytes);
                group.setCachedManifestPath(null);
                group.setCachedCoverPath(null);
                groups.save(group);
                log.info("[LibraryMetadata] 释放可重建副本: library={} group={} bytes={} expired={}",
                        libraryId, group.getGroupKey(), groupBytes, expired);
            }
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("evicted", evictedFiles.get());
        result.put("evictedGroups", evictedGroups.get());
        result.put("evictedBytes", evictedBytes.get());
        result.put("protected", protectedGroups.size());
        result.put("protectedGroups", protectedGroups);
        result.put("protectionReasons", protectionReasons);
        result.put("retention", library.getMetadataRetention());
        result.put("formalAvailable", protectionReasons.values().stream()
                .noneMatch("formal-store-unavailable"::equals));
        return result;
    }

    /**
     * 二轮返工 A2：逐资源淘汰前置校验。根目录在线不等于该组正式副本可恢复——
     * 必须逐组确认正式清单存在、可解析、身份匹配且指纹一致，登记封面同样可恢复，才允许淘汰缓存。
     * 任一环节不通过返回明确原因码（调用方保留缓存），全部通过返回 null。
     */
    private String evictionProtectionReason(MediaLibrary library, CollectionGroup group,
                                            MetadataLocationStore formal, boolean formalAvailable) {
        if (isEvictionProtected(group)) return "pending-unsynced";
        if (!formalAvailable || formal == null) return "formal-store-unavailable";
        String manifestRel = manifestRelativeOf(library, group);
        try {
            if (!formal.exists(manifestRel)) return "formal-manifest-missing";
            byte[] bytes = formal.read(manifestRel);
            CollectionManifest manifest;
            try {
                manifest = codec.read(bytes);
            } catch (Exception parseFailure) {
                return "formal-manifest-corrupt";
            }
            if (manifest.group() == null
                    || !Objects.equals(manifest.group().workKey(), group.getWorkKey())
                    || !Objects.equals(manifest.group().groupKey(), group.getGroupKey())
                    || manifest.library() == null
                    || !Objects.equals(manifest.library().name(), library.getName())) {
                return "formal-manifest-identity-mismatch";
            }
            // 库行记录过指纹时必须一致；未记录（历史行）不凭空阻断，交由身份字段兜底。
            if (group.getManifestSha256() != null && !group.getManifestSha256().isBlank()
                    && !group.getManifestSha256().equals(codec.sha256(bytes))) {
                return "formal-manifest-identity-mismatch";
            }
        } catch (Exception readFailure) {
            log.warn("[LibraryMetadata] 正式清单读取失败，淘汰受保护: group={} reason={}",
                    group.getGroupKey(), readFailure.getMessage());
            return "formal-manifest-unreadable";
        }
        Object coverRel = group.getAdoptedMetadata().get("coverRelativePath");
        if (coverRel instanceof String cr && !cr.isBlank()) {
            try {
                if (!formal.exists(cr)) return "formal-cover-missing";
                Object expectedSha = group.getAdoptedMetadata().get("coverSha256");
                if (expectedSha instanceof String s && !s.isBlank()
                        && !s.equals(codec.sha256(formal.read(cr)))) {
                    return "formal-cover-hash-mismatch";
                }
            } catch (Exception readFailure) {
                log.warn("[LibraryMetadata] 正式封面读取失败，淘汰受保护: group={} reason={}",
                        group.getGroupKey(), readFailure.getMessage());
                return "formal-cover-unreadable";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 正式位置变更

    /**
     * 更改库的正式资料位置（REQ-LIBRARY-01 2026-11-19 定案）：只影响后续写入。
     *
     * <p>保存前把每个未固定的既有组固定到它当前实际生效的位置，写入位置不再随库级配置漂移；
     * 不批量复制历史清单/封面、不删除旧目录、不回写历史文件。新入库的组没有固定位置，
     * 自然写入本次设置的新位置。旧资料此后的编辑、同步、恢复与缓存回读仍按原位置进行。
     */
    @Transactional
    public MediaLibrary updateFormalLocation(UUID libraryId, UUID newFormalNodeId, String newFormalRoot) {
        MediaLibrary library = requireLibrary(libraryId);
        boolean explicit = newFormalNodeId != null || (newFormalRoot != null && !newFormalRoot.isBlank());
        if (explicit) {
            if (newFormalNodeId == null) throw new IllegalArgumentException("请选择正式资料位置的存储节点");
            if (newFormalRoot == null || newFormalRoot.isBlank())
                throw new IllegalArgumentException("请选择正式资料目录");
            MetadataLocationStore candidate = storeFactory.formalStore(newFormalNodeId, newFormalRoot);
            // 新位置必须与系统缓存、旧历史缓存物理隔离；探测不可写则整体失败，库状态不变。
            // 与建库同一条口径：比对的是整条系统缓存根（而不是本库自己的子目录），
            // 因此库 A 不能把正式资料改到库 B 的系统缓存子目录里，反之亦然。
            pathPolicy.assertFormalCacheIsolated(library.getMetadataRetention(), newFormalNodeId, newFormalRoot,
                    library.getLocalMetadataRoot(), List.of(storeFactory.cacheBase()));
            pathPolicy.assertRootsNotClaimedByOtherLibraries(library.getId(), library.getMetadataRetention(),
                    newFormalNodeId, newFormalRoot, library.getLocalMetadataRoot());
            candidate.probeWritable();
        } else if (!LibraryEnums.Retention.LONG_TERM.equals(library.getMetadataRetention())) {
            throw new IllegalArgumentException("仅缓存策略必须配置明确的非缓存正式资料位置");
        }

        // 固定既有组：只写定位元数据，不复制、不删除、不改写历史文件。
        LibraryStoreFactory.FormalLocation previous = storeFactory.effectiveFormal(library);
        int pinned = 0;
        for (CollectionGroup group : groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)) {
            if (group.isFormalLocationPinned()) continue;
            group.setFormalLocationPinned(true);
            group.setFormalStorageNodeId(previous.nodeId());
            group.setFormalMetadataRoot(previous.root());
            groups.save(group);
            pinned++;
        }

        library.setFormalMetadataNodeId(explicit ? newFormalNodeId : null);
        library.setFormalMetadataRoot(explicit ? newFormalRoot : null);
        MediaLibrary saved = libraries.save(library);
        log.info("[LibraryMetadata] 正式位置更新，历史组保持原位置 library={} pinnedGroups={} newFormal={}",
                libraryId, pinned, explicit ? newFormalRoot : "<系统默认>");
        return saved;
    }

    /**
     * 旧客户端入口保留：切换保存策略并更新正式位置。语义与 {@link #updateFormalLocation} 一致——
     * 既有资料固定原位置、不批量复制或删除；仅当确有新位置时校验可写性。
     */
    @Transactional
    public MediaLibrary switchRetentionPolicy(UUID libraryId, String newRetention,
                                              UUID newFormalNodeId, String newFormalRoot) {
        MediaLibrary library = requireLibrary(libraryId);
        if (!LibraryEnums.Retention.LONG_TERM.equals(newRetention)
                && !LibraryEnums.Retention.CACHE_ONLY.equals(newRetention)) {
            throw new IllegalArgumentException("未知资料策略: " + newRetention);
        }
        if (LibraryEnums.Retention.CACHE_ONLY.equals(newRetention)
                && (newFormalNodeId == null || newFormalRoot == null || newFormalRoot.isBlank())) {
            throw new IllegalArgumentException("仅缓存策略必须配置明确的非缓存正式资料位置");
        }
        String oldRetention = library.getMetadataRetention();
        library.setMetadataRetention(newRetention);
        library = libraries.save(library);
        MediaLibrary saved = updateFormalLocation(libraryId, newFormalNodeId, newFormalRoot);
        log.info("[LibraryMetadata] 策略切换完成 {} -> {} (library={})，历史资料保留原位置",
                oldRetention, newRetention, libraryId);
        return saved;
    }

    /** 本库涉及的全部缓存位置：系统受管位置＋旧历史缓存。 */
    private List<Path> cacheRoots(MediaLibrary library) {
        return storeFactory.cacheReaders(library).stream().map(LocalMetadataCache::cacheRoot).toList();
    }

    // ------------------------------------------------------------------ 基础设施

    private LocalMetadataCache safeCache(MediaLibrary library) {
        try { return storeFactory.cache(library); } catch (Exception e) { return null; }
    }

    private CollectionGroup requireGroup(UUID id) {
        return groups.findById(id).orElseThrow(() -> new IllegalArgumentException("收藏版本组不存在: " + id));
    }

    private MediaLibrary requireLibrary(UUID id) {
        return libraries.findById(id).orElseThrow(() -> new IllegalArgumentException("资源库不存在: " + id));
    }

    private static String truncate(String message) {
        if (message == null) return null;
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
