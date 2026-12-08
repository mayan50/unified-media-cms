package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.*;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.store.LocalMetadataCache;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 资源库浏览：单库/全部库/媒体类型组合筛选。
 * 全部库是聚合查询视图，不复制任何条目；跨库只聚展示，不共享可变资料。
 * 返工 R6：收藏文件给出经真实可达性/hash 核验的 VFS 打开入口，不可达如实标注；
 * 返工 R7：组详情真实回读清单资料（缓存优先、正式位置兜底），报告回读来源与校验结果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CollectionQueryService {

    private final MediaLibraryRepository libraries;
    private final CollectionGroupRepository groups;
    private final CollectionEntryRepository entries;
    private final CollectionFileRepository files;
    private final AssetFileRepository assetFiles;
    private final AssetRepository assets;
    private final StorageNodeRepository storageNodes;
    private final LibraryStoreFactory storeFactory;
    private final StorageAdapterRegistry adapterRegistry;
    private final VfsUriResolver vfsUriResolver;
    private final ManifestCodec codec;
    private final LibraryCacheCoordinator cacheCoordinator;

    @Transactional(readOnly = true)
    public List<GroupSummary> browse(UUID libraryId, String mediaType) {
        List<UUID> scope = libraryId == null
                ? libraries.findAll().stream().map(MediaLibrary::getId).toList()
                : List.of(libraryId);
        if (scope.isEmpty()) return List.of();
        Map<UUID, String> libraryNames = libraries.findAll().stream()
                .collect(Collectors.toMap(MediaLibrary::getId, MediaLibrary::getName));
        List<CollectionGroup> matched = groups.browseByType(scope, mediaType);
        List<GroupSummary> out = new ArrayList<>();
        for (CollectionGroup g : matched) out.add(toSummary(g, libraryNames));
        return out;
    }

    /** 资产详情的版本组入口：该资产登记到的所有收藏版本组（跨库可能多条，各自独立，不合并）。 */
    @Transactional(readOnly = true)
    public List<GroupSummary> byAsset(UUID assetId) {
        List<CollectionGroup> matched = groups.findByAssetId(assetId);
        if (matched.isEmpty()) return List.of();
        Map<UUID, String> libraryNames = libraries.findAll().stream()
                .collect(Collectors.toMap(MediaLibrary::getId, MediaLibrary::getName));
        List<GroupSummary> out = new ArrayList<>();
        for (CollectionGroup g : matched) out.add(toSummary(g, libraryNames));
        return out;
    }

    private GroupSummary toSummary(CollectionGroup g, Map<UUID, String> libraryNames) {
        String type = g.getAssetId() == null ? null
                : assets.findById(g.getAssetId()).map(Asset::getMediaType).orElse(null);
        return new GroupSummary(g.getId(), g.getLibraryId(), g.getAssetId(), g.getTitle(),
                g.getWorkKey(), g.getGroupKey(), type, g.getOrganizationMode(),
                g.getSyncState(), g.getStatus(),
                (int) entries.countByGroupId(g.getId()),
                (int) files.countByGroupId(g.getId()),
                g.getMetadataRevision(), g.getVersionTraits(),
                libraryNames.get(g.getLibraryId()),
                authorOf(g), g.getAdoptedMetadata().containsKey("coverRelativePath"));
    }

    /** 卡片浏览用已采用作者：只认字符串值，空串视同缺字段（缺字段不堆空位）。 */
    private String authorOf(CollectionGroup g) {
        Object author = g.getAdoptedMetadata().get("author");
        return author instanceof String s && !s.isBlank() ? s : null;
    }

    @Transactional(readOnly = true)
    public GroupDetail detail(UUID groupId) {
        CollectionGroup g = groups.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("收藏版本组不存在: " + groupId));
        MediaLibrary library = libraries.findById(g.getLibraryId())
                .orElseThrow(() -> new IllegalArgumentException("资源库不存在: " + g.getLibraryId()));
        // S1 补：请求入口快照淘汰世代。下方收藏文件 hash 核验耗时较长，若期间发生淘汰，
        // 本请求在清单回填时会被世代门控拦截，不能把刚淘汰的缓存复活。
        long readerEpoch = cacheCoordinator.snapshot(library.getId());
        String mediaType = g.getAssetId() == null ? null
                : assets.findById(g.getAssetId()).map(Asset::getMediaType).orElse(null);

        List<CollectionFile> allFiles = files.findByGroupIdOrderByPositionAsc(groupId);
        Map<UUID, List<FileView>> filesByEntry = new HashMap<>();
        List<FileView> loose = new ArrayList<>();
        for (CollectionFile cf : allFiles) {
            FileView view = toFileView(cf);
            if (cf.getEntryId() == null) loose.add(view);
            else filesByEntry.computeIfAbsent(cf.getEntryId(), k -> new ArrayList<>()).add(view);
        }
        List<EntryView> entryViews = new ArrayList<>();
        for (CollectionEntry entry : entries.findByGroupIdOrderByPositionAsc(groupId)) {
            entryViews.add(new EntryView(entry.getId(), entry.getSourceKey(), entry.getDisplayName(),
                    entry.getPosition(), entry.getCoverage(), entry.getTraits(),
                    entry.getPublicationMetadata(), entry.getLockedFields(),
                    filesByEntry.getOrDefault(entry.getId(), List.of())));
        }

        // R7：真实回读清单资料。缓存命中报告 CACHE；未缓存则强制走正式位置，读不到明确 UNAVAILABLE，
        // 绝不用数据库行冒充资料回读。
        String relative = CollectionMetadataService.manifestRelativeOf(library, g);
        String readSource = "UNAVAILABLE";
        String readSha = null;
        boolean cachePresent = false;
        // 读临界区与淘汰互斥：淘汰不会删到正在读取的缓存；回填受入口世代门控，陈旧读者不能复活缓存。
        long readStamp = cacheCoordinator.enterRead();
        try {
            LocalMetadataCache cache = storeFactory.cache(library);
            // 系统缓存优先，旧库历史缓存按同一相对路径兼容读取；命中即记录最近使用时间。
            LocalMetadataCache hit = null;
            for (LocalMetadataCache candidate : storeFactory.cacheReaders(library)) {
                if (candidate.isCached(relative)) { hit = candidate; break; }
            }
            cachePresent = hit != null;
            byte[] bytes;
            if (cachePresent) {
                hit.touch(relative);
                bytes = hit.read(relative);
                readSource = "CACHE";
            } else {
                MetadataLocationStore formal;
                try {
                    formal = storeFactory.formalStore(library, g);
                } catch (Exception e) {
                    formal = null;
                }
                if (formal != null && formal.isAvailable()) {
                    bytes = formal.read(relative);
                    readSource = "FORMAL";
                    // 与 CollectionMetadataService.readManifestBytes 同口径条件回填：
                    // 入口世代过期（期间发生淘汰）则丢弃，失败不影响回读结论。
                    try { cacheCoordinator.backfill(cache, library.getId(), readerEpoch, relative, bytes); }
                    catch (Exception ignored) { }
                } else {
                    bytes = null;
                }
            }
            if (bytes != null && bytes.length > 0) {
                readSha = codec.sha256(bytes);
            }
        } catch (Exception e) {
            log.warn("[LibraryQuery] 清单资料回读失败 group={} reason={}", groupId, e.getMessage());
            readSource = "UNAVAILABLE";
        } finally {
            cacheCoordinator.exitRead(readStamp);
        }
        boolean readMatchesDb = readSha != null && readSha.equals(g.getManifestSha256());

        return new GroupDetail(g.getId(), g.getLibraryId(), library.getName(), g.getAssetId(),
                g.getTitle(), g.getWorkKey(), g.getGroupKey(), mediaType, g.getOrganizationMode(),
                g.getSyncState(), g.getStatus(), g.getMetadataRevision(), g.getFormalLocator(),
                g.getManifestSha256(), g.getLastSyncError(), cachePresent,
                g.getVersionTraits(), g.getSourceSnapshot(), g.getAdoptedMetadata(),
                g.getLockedFields(), g.isAutomationLocked(), entryViews, loose,
                readSource, readSha, readMatchesDb);
    }

    private FileView toFileView(CollectionFile cf) {
        AssetFile af = assetFiles.findById(cf.getAssetFileId()).orElse(null);
        String storageName = null;
        String remotePath = null;
        String fileName = null;
        String format = null;
        String mime = null;
        Long size = null;
        String resourceState = null;
        String vfsUri = null;
        String openUrl = null;
        String accessState = "NODE_MISSING";
        boolean accessible = false;
        if (af != null) {
            fileName = af.getFileName();
            remotePath = af.getRemotePath();
            format = af.getMediaFormat();
            mime = af.getMimeType();
            size = af.getFileSize();
            resourceState = af.getResourceState();
            StorageNode node = storageNodes.findById(af.getStorageNodeId()).orElse(null);
            if (node != null) {
                storageName = node.getName();
                vfsUri = node.getProviderType().toLowerCase(Locale.ROOT) + "://" + node.getId() + "/" + remotePath;
                try {
                    StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
                    if (adapter.exists(node, remotePath)) {
                        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
                            // 本地真实 IO 核验：登记 hash 必须与当前文件一致才给打开入口。
                            String actualHash = DigestUtil.computeContentHash(Path.of(remotePath));
                            if (cf.getContentSha256() != null && cf.getContentSha256().equals(actualHash)) {
                                accessState = "VERIFIED";
                                accessible = true;
                            } else {
                                accessState = "HASH_MISMATCH";
                            }
                        } else {
                            // 远端节点首包不下载核验（包 B 范围），只如实标注“存在但未核验”。
                            accessState = "REMOTE_PRESENT_UNVERIFIED";
                            accessible = true;
                        }
                    } else {
                        accessState = "MISSING";
                    }
                } catch (Exception e) {
                    log.warn("[LibraryQuery] 收藏文件可达性核验失败 file={} reason={}",
                            cf.getId(), e.getMessage());
                    accessState = "UNREADABLE";
                }
                if (accessible) openUrl = vfsUriResolver.toProxyUrl(vfsUri);
            }
        }
        return new FileView(cf.getId(), cf.getAssetFileId(), cf.getEntryId(), fileName, storageName,
                remotePath, format, mime, cf.getFileRole(), cf.getPosition(), cf.getContentSha256(),
                size, resourceState, cf.getCoverageNote(),
                vfsUri, openUrl, accessible, accessState,
                af==null ? Map.of() : com.unifiedmedia.cms.library.manifest.SupplementMetadata.from(af.getMediaDetails().get("supplement")));
    }
}
