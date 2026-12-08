package com.unifiedmedia.cms.library.store;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 按库配置解析正式资料位置与系统管理的本地缓存。
 *
 * <p>正式位置（REQ-LIBRARY-01 2026-11-19）：
 * 组上固定了位置时按固定位置读写（历史资料不随库级配置漂移）；
 * 未固定时跟随库级当前正式位置，LONG_TERM 缺省落在库本地资料根的 {@code formal/}。
 *
 * <p>缓存（同日定案）：可重建副本统一放在系统受管网关目录，位置、容量、过期与清理由系统
 * 缓存策略负责；旧库历史上写在 {@code 本地资料根/cache/} 的副本仍按原路径兼容读取，
 * 不做整目录搬迁或扫描删除。
 */
@Component
@RequiredArgsConstructor
public class LibraryStoreFactory {

    private final StorageNodeRepository storageNodes;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapters;
    private final ControlledRemoteRegistry controlledRemoteRegistry;

    /** 系统缓存位置；部署可指向独立可写卷，默认在数据根下，与正文/正式资料目录分离。 */
    @Value("${cms.library.cache.root:${cms.data-root}/library-cache}")
    private String cacheRoot;

    /** 一个可读写资料位置的可携带表达；nodeId 为空表示服务器本地目录。 */
    public record FormalLocation(UUID nodeId, String root) {}

    public MetadataLocationStore formalStore(MediaLibrary library) {
        if (library.getFormalMetadataNodeId() == null) {
            // LONG_TERM 的正式位置即本地资料根下的 formal/，与可淘汰缓存物理分离；
            // CACHE_ONLY 不允许此回落——正式资料必须在显式的非缓存位置（创建时已强校验）。
            if (!LibraryEnums.Retention.LONG_TERM.equals(library.getMetadataRetention())) {
                throw new IllegalStateException("仅缓存策略必须配置明确的非缓存正式资料位置");
            }
            if (library.getLocalMetadataRoot() == null || library.getLocalMetadataRoot().isBlank()) {
                throw new IllegalStateException("库未配置本地资料根，无法解析正式资料位置");
            }
            return new LocalMetadataLocationStore(Path.of(library.getLocalMetadataRoot(), "formal"));
        }
        return formalStore(library.getFormalMetadataNodeId(), library.getFormalMetadataRoot());
    }

    /** 组成员资料的实际读写位置：固定位置优先，未固定跟随库级当前配置。 */
    public MetadataLocationStore formalStore(MediaLibrary library, CollectionGroup group) {
        if (group != null && group.isFormalLocationPinned()) {
            if (group.getFormalMetadataRoot() == null || group.getFormalMetadataRoot().isBlank()) {
                throw new IllegalStateException("组已固定正式资料位置但缺少根路径: " + group.getGroupKey());
            }
            if (group.getFormalStorageNodeId() == null) {
                return new LocalMetadataLocationStore(Path.of(group.getFormalMetadataRoot()));
            }
            return formalStore(group.getFormalStorageNodeId(), group.getFormalMetadataRoot());
        }
        return formalStore(library);
    }

    /** 库级配置在本次变更前的实际位置（用于固定历史组，不复制文件）。 */
    public FormalLocation effectiveFormal(MediaLibrary library) {
        if (library.getFormalMetadataNodeId() != null) {
            return new FormalLocation(library.getFormalMetadataNodeId(), library.getFormalMetadataRoot());
        }
        if (library.getLocalMetadataRoot() == null || library.getLocalMetadataRoot().isBlank()) {
            throw new IllegalStateException("库未配置本地资料根，无法解析正式资料位置");
        }
        return new FormalLocation(null, Path.of(library.getLocalMetadataRoot(), "formal").toString());
    }

    /** 按显式节点/根构造正式位置（策略切换探测新位置时不能先改库状态）。 */
    public MetadataLocationStore formalStore(UUID nodeId, String root) {
        if (nodeId == null) {
            throw new IllegalStateException("库未配置资料正式位置，不能执行资料读写");
        }
        var controlled = controlledRemoteRegistry.find(nodeId);
        if (controlled.isPresent()) return controlled.get();

        StorageNode node = storageNodes.findById(nodeId)
                .orElseThrow(() -> new IllegalStateException("资料正式位置的存储节点不存在: " + nodeId));
        if (root == null || root.isBlank()) {
            throw new IllegalStateException("正式资料根路径为空");
        }
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) return new LocalMetadataLocationStore(Path.of(root));
        return new StorageMetadataLocationStore(node, adapters.getAdapter(node.getProviderType()), root);
    }

    /** 系统管理的可重建副本位置（写入目标）。 */
    public LocalMetadataCache cache(MediaLibrary library) {
        if (library.getId() == null) throw new IllegalStateException("库缺少 ID，无法解析系统缓存位置");
        return new LocalMetadataCache(Path.of(cacheRoot, library.getId().toString()));
    }

    /** 系统缓存基目录（建库时用于核对正式位置不落入可清理范围）。 */
    public Path cacheBase() {
        return Path.of(cacheRoot).toAbsolutePath().normalize();
    }

    /**
     * 读侧缓存位置：系统位置优先，其次旧库历史缓存目录。
     * 旧目录只按记录的相对路径逐项读取，不整目录搬运或扫描删除，正式资料与正文不会被触及。
     */
    public List<LocalMetadataCache> cacheReaders(MediaLibrary library) {
        List<LocalMetadataCache> readers = new ArrayList<>();
        LocalMetadataCache primary = cache(library);
        readers.add(primary);
        LocalMetadataCache legacy = legacyCache(library);
        if (legacy != null && !legacy.cacheRoot().equals(primary.cacheRoot())) readers.add(legacy);
        return readers;
    }

    /** 旧库历史缓存目录；未配置本地资料根时没有历史缓存。 */
    public LocalMetadataCache legacyCache(MediaLibrary library) {
        String root = library.getLocalMetadataRoot();
        if (root == null || root.isBlank()) return null;
        return new LocalMetadataCache(Path.of(root, "cache"));
    }

    public boolean isCacheOnly(MediaLibrary library) {
        return LibraryEnums.Retention.CACHE_ONLY.equals(library.getMetadataRetention());
    }
}
