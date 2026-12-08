package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/**
 * 正式资料位置与本地缓存的物理隔离校验（返工 S1）。
 * 创建库、策略切换、缓存淘汰三个入口共用同一口径：实际路径规范化后，
 * 正式根与缓存根相同或存在祖孙包含关系一律拒绝，淘汰因此永远不可能删掉唯一正式副本。
 * 非 LOCAL 真实节点属于工作包 B，本地路径口径不适用时显式跳过而不猜测。
 * 返工 S1 补（已有相同根引用）：本地资料根是每库私有工作区，禁止跨库共用或与别库正式位互相包含；
 * 显式正式根允许多库共享（可携带正式资料/跨库恢复的设计能力），但任何缓存/本地位都不得落入其中。
 */
@Component
@RequiredArgsConstructor
public class LibraryPathPolicy {

    private final StorageNodeRepository storageNodes;
    private final MediaLibraryRepository libraries;

    public void assertFormalCacheIsolated(String retention, UUID formalNodeId, String formalRoot,
                                          String localRoot) {
        assertFormalCacheIsolated(retention, formalNodeId, formalRoot, localRoot, java.util.List.of());
    }

    /**
     * 正式位置与全部缓存位置（系统受管缓存＋旧历史缓存）的物理隔离校验。
     * 缓存位置由系统策略决定后不再必然位于本地资料根下，因此逐个核对，而不是只比 localRoot/cache。
     */
    public void assertFormalCacheIsolated(String retention, UUID formalNodeId, String formalRoot,
                                          String localRoot, java.util.List<Path> extraCacheRoots) {
        if (localRoot == null || localRoot.isBlank()) {
            throw new IllegalArgumentException("本地资料根不能为空");
        }
        java.util.List<Path> cachePaths = new java.util.ArrayList<>();
        cachePaths.add(Path.of(localRoot, "cache"));
        if (extraCacheRoots != null) cachePaths.addAll(extraCacheRoots);
        Path formalPath = resolveFormalPath(retention, formalNodeId, formalRoot, localRoot);
        if (formalPath == null) {
            // 真实远端节点（包 B）：无本地路径可比较，不由本策略猜测，交给对应适配器口径。
            return;
        }
        Path canonicalFormal = canonical(formalPath);
        for (Path cachePath : cachePaths) {
            Path canonicalCache = canonical(cachePath);
            if (canonicalFormal.equals(canonicalCache)
                    || canonicalFormal.startsWith(canonicalCache)
                    || canonicalCache.startsWith(canonicalFormal)) {
                throw new IllegalArgumentException(
                        "正式资料位置必须与缓存物理隔离，禁止相同或互相包含：formal=" + formalPath
                                + "，cache=" + cachePath);
            }
        }
    }

    /** 淘汰前防御性复核：配置被外部改坏时 fail-closed，绝不执行可能误删正式资料的清理。 */
    public void assertCacheEvictionSafe(MediaLibrary library) {
        assertCacheEvictionSafe(library, java.util.List.of());
    }

    public void assertCacheEvictionSafe(MediaLibrary library, java.util.List<Path> cacheRoots) {
        assertFormalCacheIsolated(library.getMetadataRetention(),
                library.getFormalMetadataNodeId(), library.getFormalMetadataRoot(),
                library.getLocalMetadataRoot(), cacheRoots);
        // 清理入口同样核对已有相同根引用：若本库本地工作区与别库根发生共用/包含，
        // 按缓存相对路径删除可能抹掉别库唯一副本，必须 fail-closed。
        assertRootsNotClaimedByOtherLibraries(library.getId(), library.getMetadataRetention(),
                library.getFormalMetadataNodeId(), library.getFormalMetadataRoot(),
                library.getLocalMetadataRoot());
        assertCacheRootsExclusiveOfOtherLibraries(library.getId(), cacheRoots);
    }

    /**
     * 系统缓存根不得覆盖其他资源库的本地工作区或正式资料位置（REQ-LIBRARY-01 2026-11-19 复核补）。
     *
     * <p>系统缓存根是所有库共用的父目录，库 A 的缓存子目录完全可能落在库 B 的正式位置里，
     * 反之亦然。淘汰按相对路径删除，一旦两者重叠就会把别库正式资料当成可重建副本删掉，
     * 因此清理前逐库核对：本库缓存根与别库本地根/正式根相同或互相包含一律拒绝。
     */
    public void assertCacheRootsExclusiveOfOtherLibraries(UUID selfLibraryId, java.util.List<Path> cacheRoots) {
        if (cacheRoots == null || cacheRoots.isEmpty()) return;
        for (MediaLibrary other : libraries.findAll()) {
            if (other.getId() == null || other.getId().equals(selfLibraryId)) continue;
            Path otherLocal = other.getLocalMetadataRoot() == null || other.getLocalMetadataRoot().isBlank()
                    ? null : canonical(Path.of(other.getLocalMetadataRoot()));
            Path otherFormal = tryResolveLocalFormal(other.getMetadataRetention(),
                    other.getFormalMetadataNodeId(), other.getFormalMetadataRoot(),
                    other.getLocalMetadataRoot()).map(LibraryPathPolicy::canonical).orElse(null);
            for (Path cacheRoot : cacheRoots) {
                Path candidate = canonical(cacheRoot);
                if (otherLocal != null && overlaps(candidate, otherLocal)) {
                    throw new IllegalArgumentException(
                            "缓存位置与其他资源库的本地资料根重叠，禁止清理：cache=" + cacheRoot
                                    + "，冲突库=" + other.getName() + "(" + other.getId() + ")");
                }
                if (otherFormal != null && overlaps(candidate, otherFormal)) {
                    throw new IllegalArgumentException(
                            "缓存位置与其他资源库的正式资料位置重叠，禁止清理：cache=" + cacheRoot
                                    + "，冲突库=" + other.getName() + "(" + other.getId() + ")");
                }
            }
        }
    }

    /**
     * 跨库根归属校验（返工 S1：已有相同根引用）。
     * 规则：
     * 1) 本地资料根（含其 cache/ 与默认 formal/ 子区）跨库互斥，相同或祖孙包含一律拒绝；
     * 2) 候选本地根不得与别库显式 LOCAL 正式根相同或互相包含（缓存淘汰不得触及别库正式位）；
     * 3) 候选显式 LOCAL 正式根不得落入别库本地根；
     * 4) 显式正式根之间允许相同引用——多库锚定同一正式资料存储是可携带资料/跨库恢复的设计能力，
     *    其清单相对路径只由可携带作品身份决定，不依赖库行 ID。
     * 非 LOCAL（远端）正式根无本地路径可比较，显式跳过，留待工作包 B 的适配器口径。
     */
    public void assertRootsNotClaimedByOtherLibraries(UUID selfLibraryId, String retention,
                                                      UUID formalNodeId, String formalRoot,
                                                      String localRoot) {
        if (localRoot == null || localRoot.isBlank()) {
            throw new IllegalArgumentException("本地资料根不能为空");
        }
        Path candidateLocal = canonical(Path.of(localRoot));
        Path candidateFormal = tryResolveLocalFormal(retention, formalNodeId, formalRoot, localRoot)
                .map(p -> canonical(p)).orElse(null);
        for (MediaLibrary other : libraries.findAll()) {
            if (other.getId() != null && other.getId().equals(selfLibraryId)) continue;
            if (other.getLocalMetadataRoot() == null || other.getLocalMetadataRoot().isBlank()) continue;
            Path otherLocal = canonical(Path.of(other.getLocalMetadataRoot()));
            // 规则 1：本地工作区跨库互斥（相同或互相包含）。
            if (overlaps(candidateLocal, otherLocal)) {
                throw new IllegalArgumentException(
                        "本地资料根已被其他资源库引用，禁止跨库共用或互相包含：local=" + localRoot
                                + "，冲突库=" + other.getName() + "(" + other.getId() + ")");
            }
            // 规则 2：候选本地根（缓存/默认正式位的父区）不得落入别库显式正式根，反之亦然。
            tryResolveLocalFormal(other.getMetadataRetention(), other.getFormalMetadataNodeId(),
                    other.getFormalMetadataRoot(), other.getLocalMetadataRoot())
                    .map(LibraryPathPolicy::canonical)
                    .ifPresent(otherFormal -> {
                        if (overlaps(candidateLocal, otherFormal)) {
                            throw new IllegalArgumentException(
                                    "本地资料根与其他资源库的正式资料位置重叠，禁止跨库共用或互相包含：local="
                                            + localRoot + "，冲突库=" + other.getName() + "(" + other.getId() + ")");
                        }
                        // 规则 3：候选显式正式根不得与别库本地根重叠。
                        if (candidateFormal != null && overlaps(candidateFormal, otherLocal)) {
                            throw new IllegalArgumentException(
                                    "正式资料根与其他资源库的本地资料根重叠，禁止跨库共用或互相包含：formal="
                                            + formalRoot + "，冲突库=" + other.getName() + "(" + other.getId() + ")");
                        }
                    });
        }
    }

    private static boolean overlaps(Path a, Path b) {
        return a.equals(b) || a.startsWith(b) || b.startsWith(a);
    }

    /** 解析可参与本地路径比较的正式根；远端节点或无法解析时返回 empty（跳过而非猜测）。 */
    private Optional<Path> tryResolveLocalFormal(String retention, UUID formalNodeId, String formalRoot,
                                                 String localRoot) {
        try {
            return Optional.ofNullable(resolveFormalPath(retention, formalNodeId, formalRoot, localRoot));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private Path resolveFormalPath(String retention, UUID formalNodeId, String formalRoot, String localRoot) {
        if (formalNodeId == null) {
            if (!LibraryEnums.Retention.LONG_TERM.equals(retention)) {
                throw new IllegalArgumentException("仅缓存策略必须配置明确的非缓存正式资料位置");
            }
            return Path.of(localRoot, "formal");
        }
        Optional<StorageNode> node = storageNodes.findById(formalNodeId);
        if (node.isPresent() && !"LOCAL".equalsIgnoreCase(node.get().getProviderType())) {
            return null;
        }
        if (formalRoot == null || formalRoot.isBlank()) {
            throw new IllegalArgumentException("正式资料根路径不能为空");
        }
        return Path.of(formalRoot);
    }

    /**
     * 路径规范化：存在的路径走 toRealPath 消除符号链接差异（macOS /var → /private/var）；
     * 不存在的路径先找到最近的真实存在父目录做 toRealPath，再拼回剩余段，
     * 避免“一条存在一条不存在”时一个走 /private、一个走 /var 导致包含关系漏判。
     */
    private static Path canonical(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (Files.exists(absolute)) {
            try {
                return absolute.toRealPath();
            } catch (Exception ignored) {
                return absolute;
            }
        }
        Path existing = absolute;
        java.util.Deque<Path> tail = new java.util.ArrayDeque<>();
        while (existing != null && !Files.exists(existing)) {
            tail.addFirst(existing.getFileName());
            existing = existing.getParent();
        }
        if (existing == null) return absolute;
        try {
            Path resolved = existing.toRealPath();
            for (Path segment : tail) resolved = resolved.resolve(segment);
            return resolved;
        } catch (Exception ignored) {
            return absolute;
        }
    }
}
