package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.dto.LibraryViews.DefaultLocalRootView;
import com.unifiedmedia.cms.library.dto.LibraryViews.DirectoryView;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LocalMetadataCache;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 资源库与库目录管理。库独立于存储账户/目录；扫描来源与整理目标显式分开登记，
 * 未配置不得隐式移动/删除来源。库设置承载默认入库模式等可继承覆盖项。
 */
@Service
@RequiredArgsConstructor
public class MediaLibraryService {

    private static final System.Logger LOG = System.getLogger(MediaLibraryService.class.getName());

    private final MediaLibraryRepository libraries;
    private final MediaLibraryDirectoryRepository directories;
    private final StorageNodeRepository storageNodes;
    private final LibraryStoreFactory storeFactory;
    private final LibraryPathPolicy pathPolicy;
    private final CollectionGroupRepository groups;
    private final LibraryScanJobRepository scanJobs;
    private final LibraryCacheCoordinator cacheCoordinator;

    /** 仅用于排序批量更新后清空一级缓存，避免 JPQL 批量更新与托管实体之间出现陈旧状态。 */
    @PersistenceContext
    private EntityManager entityManager;

    /** U4：服务器受控基目录（部署可指向持久卷），默认资料根建议只允许生成在其下。 */
    @Value("${cms.content.root:${cms.data-root}/content}")
    private String contentRoot;

    @Transactional
    public MediaLibrary createLibrary(String name, List<String> allowedMediaTypes, Map<String, Object> settings,
                                      String retention, UUID formalNodeId, String formalRoot, String localRoot) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("资源库名称不能为空");
        if (libraries.existsByNameIgnoreCase(name.trim())) throw new IllegalStateException("同名资源库已存在: " + name);
        // 普通建库不再要求用户选择缓存方式：未指定时按系统默认长期保存处理。
        String resolvedRetention = retention == null || retention.isBlank()
                ? LibraryEnums.Retention.LONG_TERM : retention;
        if (!LibraryEnums.Retention.LONG_TERM.equals(resolvedRetention)
                && !LibraryEnums.Retention.CACHE_ONLY.equals(resolvedRetention)) {
            throw new IllegalArgumentException("未知资料策略: " + retention);
        }
        // 本地资料根也不再要求用户填写：未显式给出时由系统在受控基目录下生成每库唯一托管位置。
        // 旧客户端显式传入的本地资料根、旧库已保存的目录继续按原值使用，不迁移、不覆盖；
        // 合法路径按原值使用，不做 trim（尾随空格等字符属于路径本身，改写会改变指向）。
        String resolvedLocalRoot = localRoot == null || localRoot.isBlank()
                ? defaultManagedLocalRoot(name) : localRoot;
        if (LibraryEnums.Retention.CACHE_ONLY.equals(resolvedRetention)) {
            if (formalNodeId == null || formalRoot == null || formalRoot.isBlank()) {
                throw new IllegalArgumentException("仅缓存策略必须配置明确的非缓存正式资料位置");
            }
        }
        // 硬前置：正式位置与缓存必须物理隔离，重叠配置直接拒绝（不依赖前端提示）。
        // 缓存已改由系统统一安排，这里按系统缓存基目录核对，避免正式资料落进可清理范围。
        Path cacheBase = storeFactory.cacheBase();
        pathPolicy.assertFormalCacheIsolated(resolvedRetention, formalNodeId, formalRoot, resolvedLocalRoot,
                cacheBase == null ? List.of() : List.of(cacheBase));
        // 硬前置（S1 已有相同根引用）：本地资料根跨库互斥，且不得与别库正式位互相包含，
        // 防止两库清单相对路径共址后互相覆盖、缓存淘汰误删别库唯一正式副本。
        pathPolicy.assertRootsNotClaimedByOtherLibraries(null, resolvedRetention, formalNodeId, formalRoot,
                resolvedLocalRoot);
        MediaLibrary library = MediaLibrary.builder()
                .name(name.trim())
                .allowedMediaTypes(allowedMediaTypes == null ? new ArrayList<>() : new ArrayList<>(allowedMediaTypes))
                .settings(settings == null ? new HashMap<>() : new HashMap<>(settings))
                .metadataRetention(resolvedRetention)
                .formalMetadataNodeId(formalNodeId)
                .formalMetadataRoot(formalRoot)
                .localMetadataRoot(resolvedLocalRoot)
                // 新建库追加到持久化优先级排列末尾；既有顺序不因新建被重排（REQ-LIBRARY-01 2026-11-17）。
                .displayOrder(libraries.findAllByOrderByDisplayOrderAscIdAsc().size())
                // 默认库概念已撤下（2026-11-17）；列作为兼容遗留保留，新库恒为 false，不再有任何业务读取它做预选。
                .isDefault(false)
                .build();
        library = libraries.save(library);
        // 正式位置可写性是创建前置；探测失败直接回滚，不留半配置库。
        if (formalNodeId != null) storeFactory.formalStore(library).probeWritable();
        try {
            // 可重建副本由系统缓存目录承载，库目录下只建正式区；旧库既有的 cache/ 保持原样可读。
            if (formalNodeId == null && LibraryEnums.Retention.LONG_TERM.equals(resolvedRetention)) {
                Files.createDirectories(Path.of(resolvedLocalRoot, "formal"));
            }
        }
        catch (Exception e) { throw new IllegalArgumentException("本地资料根不可用: " + resolvedLocalRoot, e); }
        return library;
    }

    /** User-facing creation: a library identifies a real media root, not its metadata cache. */
    @Transactional
    public MediaLibrary createWithContentRoot(String name, List<String> types, Map<String,Object> settings,
            String retention, UUID formalNode, String formalRoot, String localRoot, UUID contentNode, String contentRoot,
            String contentDisplayPath) {
        if (contentNode==null || contentRoot==null || contentRoot.isBlank())
            throw new IllegalArgumentException("请选择资源库存储节点和目录");
        var node=storageNodes.findById(contentNode).orElseThrow(() -> new IllegalArgumentException("存储节点不存在"));
        String root=com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node,contentRoot);
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            try {root=Path.of(root).toRealPath().toString();}
            catch (java.io.IOException e) {throw new IllegalArgumentException("资源库目录不存在或不可访问",e);}
            if (!Files.isDirectory(Path.of(root))) throw new IllegalArgumentException("请选择资源库目录");
        }
        final String selectedRoot=root;
        if (directories.findByStorageNodeId(contentNode).stream().anyMatch(d ->
                LibraryEnums.DirectoryRole.MEDIA_FORMAL.equals(d.getRole()) && selectedRoot.equals(d.getRootPath())))
            throw new IllegalArgumentException("该目录已配置为资源库，请使用已有库");
        var library=createLibrary(name,types,settings,retention,formalNode,formalRoot,localRoot);
        // 可读名存库（2026-11-21）：云端目录的 canonical 路径是数字 ID，展示名须随配置一起落库，
        // 整理面板首屏直读、不再闪烁；未传时 addDirectory 默认存 rootPath（LOCAL 本身可读）。
        addDirectory(library.getId(),contentNode,root,LibraryEnums.DirectoryRole.MEDIA_FORMAL,contentDisplayPath);
        return library;
    }

    @Transactional
    public MediaLibraryDirectory addDirectory(UUID libraryId, UUID storageNodeId, String rootPath,
                                              String role, String displayName) {
        MediaLibrary library = require(libraryId);
        StorageNode node = storageNodes.findById(storageNodeId)
                .orElseThrow(() -> new IllegalArgumentException("存储节点不存在: " + storageNodeId));
        if (!LibraryEnums.DirectoryRole.SOURCE.equals(role)
                && !LibraryEnums.DirectoryRole.TARGET.equals(role)
                && !LibraryEnums.DirectoryRole.MEDIA_FORMAL.equals(role)) {
            throw new IllegalArgumentException("未知目录角色: " + role);
        }
        if (rootPath == null || rootPath.isBlank()) throw new IllegalArgumentException("目录根路径不能为空");
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            if (!Files.isDirectory(Path.of(rootPath))) {
                throw new IllegalArgumentException("本地目录不存在或不可读: " + rootPath);
            }
            // 与 LOCAL 适配器给出的 canonical remotePath 对齐（macOS /var -> /private/var 等符号链接），
            // 否则清单的根内相对路径会退化成纯文件名，跨库恢复无法重新锚定文件。
            try { rootPath = Path.of(rootPath).toRealPath().toString(); }
            catch (Exception e) { throw new IllegalArgumentException("本地目录无法规范化: " + rootPath, e); }
        }
        MediaLibraryDirectory directory = MediaLibraryDirectory.builder()
                .libraryId(library.getId()).storageNodeId(storageNodeId).rootPath(rootPath)
                .role(role).displayName(displayName == null || displayName.isBlank() ? rootPath : displayName)
                .build();
        return directories.save(directory);
    }

    @Transactional(readOnly = true)
    /**
     * U4：为新建库生成服务器侧本地资料根建议。
     * 依据部署受控基目录 cms.content.root/libraries 生成每库唯一子目录（名称 slug＋短 UUID），
     * 不读取浏览器路径、不产生磁盘副作用；创建接口既有的跨库互斥/物理隔离/建目录校验一道不省。
     * 没有可写、未维护的 LOCAL 节点时显式报错，不把自动承担的工作退回逐库手选。
     */
    public DefaultLocalRootView proposeDefaultLocalRoot(String name) {
        StorageNode node = writableLocalNode();
        Path base = managedLibrariesBase();
        Path candidate = base.resolve(slugify(name) + "-" + UUID.randomUUID().toString().substring(0, 8)).normalize();
        if (!candidate.startsWith(base)) {
            throw new IllegalStateException("默认资料目录超出受控基目录，拒绝生成");
        }
        return new DefaultLocalRootView(node.getId(), candidate.toString(), base.toString());
    }

    /**
     * 未显式指定本地资料根时的系统托管位置：租户内容基目录下每库唯一子目录。
     * 与 {@link #proposeDefaultLocalRoot} 同源，但不依赖前端提案，建库缺省即可用。
     */
    private String defaultManagedLocalRoot(String name) {
        writableLocalNode();
        Path base = managedLibrariesBase();
        Path candidate = base.resolve(slugify(name) + "-" + UUID.randomUUID().toString().substring(0, 8)).normalize();
        if (!candidate.startsWith(base)) {
            throw new IllegalStateException("默认资料目录超出受控基目录，拒绝生成");
        }
        return candidate.toString();
    }

    private Path managedLibrariesBase() {
        return Path.of(contentRoot, "libraries").toAbsolutePath().normalize();
    }

    private StorageNode writableLocalNode() {
        return storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType()))
                .filter(n -> !Boolean.TRUE.equals(n.getIsReadonly()))
                .filter(n -> !Boolean.TRUE.equals(n.getIsMaintaining()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("没有可用的服务器本地存储节点，无法为资源库安排资料位置"));
    }

    /** 名称转目录段：保留 Unicode 字母/数字（含中文），其余折叠为连字符；空名回落 library。 */
    private static String slugify(String name) {
        if (name == null || name.isBlank()) return "library";
        String slug = name.trim().replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("(^-+|-+$)", "");
        if (slug.isBlank()) return "library";
        if (slug.length() <= 40) return slug;
        String clipped = slug.substring(0, 40).replaceAll("-+$", "");
        return clipped.isBlank() ? "library" : clipped;
    }

    /** 按持久化排列顺序返回；管理页与整理弹窗共用同一顺序（REQ-LIBRARY-01 2026-11-16）。 */
    public List<MediaLibrary> listLibraries() { return libraries.findAllByOrderByDisplayOrderAscIdAsc(); }

    /** 返工 S4：对外接口只暴露只读 DTO，不泄露 JPA 实体与表结构；一并汇总每库作品统计与后台扫描运行态。 */
    @Transactional(readOnly = true)
    public List<LibraryView> listLibraryViews() {
        return toLibraryViews(listLibraries());
    }

    @Transactional(readOnly = true)
    public List<LibraryView> toLibraryViews(List<MediaLibrary> orderedLibraries) {
        if (orderedLibraries.isEmpty()) return List.of();
        var libraryIds = orderedLibraries.stream().map(MediaLibrary::getId).toList();
        Map<UUID, Map<String, Integer>> countsByLibrary = new HashMap<>();
        for (Object[] row : groups.countByLibraryAndMediaType(libraryIds)) {
            countsByLibrary.computeIfAbsent((UUID) row[0], id -> new LinkedHashMap<>())
                    .put((String) row[1], ((Number) row[2]).intValue());
        }
        Map<UUID, MediaLibraryRepository.ActiveScan> activeScans = new HashMap<>();
        for (var scan : libraries.findActiveScans(libraryIds)) activeScans.put(scan.getLibraryId(), scan);
        return orderedLibraries.stream()
                .map(lib -> toLibraryView(lib, countsByLibrary.getOrDefault(lib.getId(), Map.of()), activeScans.get(lib.getId())))
                .toList();
    }

    /**
     * 内容目录可读名（2026-11-21 存库定案）：仅路径形态（以 / 开头）才可信——
     * 历史行 display_name 存的是库名，回 null 让前端走现场浏览解析并回填，不让库名冒充路径。
     */
    private static String contentDisplayPathOf(MediaLibraryDirectory directory) {
        String display = directory.getDisplayName();
        return display != null && display.startsWith("/") ? display : null;
    }

    /**
     * 可读名回填（2026-11-21）：前端浏览解析出面包屑名链后写回，历史云端库由它补齐；
     * 目录改名后前端发现不一致时也走这里更新，名字随目录走。只认路径形态，拒绝把库名塞进来。
     */
    @Transactional
    public MediaLibraryDirectory updateDirectoryDisplayName(UUID libraryId, UUID directoryId, String displayPath) {
        require(libraryId);
        MediaLibraryDirectory directory = directories.findById(directoryId)
                .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + directoryId));
        if (!libraryId.equals(directory.getLibraryId()))
            throw new IllegalArgumentException("目录不属于该资源库");
        String normalized = displayPath == null ? "" : displayPath.trim();
        if (normalized.isBlank() || !normalized.startsWith("/"))
            throw new IllegalArgumentException("可读目录名必须是绝对路径形态");
        directory.setDisplayName(normalized);
        return directories.save(directory);
    }

    @Transactional(readOnly = true)
    public LibraryView toLibraryView(MediaLibrary library) {
        return toLibraryViews(List.of(library)).get(0);
    }

    private LibraryView toLibraryView(MediaLibrary library, Map<String, Integer> typeCounts,
                                      MediaLibraryRepository.ActiveScan activeScan) {
        var content=directories.findByLibraryId(library.getId()).stream()
                .filter(d -> LibraryEnums.DirectoryRole.MEDIA_FORMAL.equals(d.getRole())).findFirst().orElse(null);
        int totalWorks = typeCounts.values().stream().mapToInt(Integer::intValue).sum();
        return new LibraryView(library.getId(), library.getName(),
                new ArrayList<>(library.getAllowedMediaTypes()),
                new HashMap<>(library.getSettings()), library.getMetadataRetention(),
                library.getFormalMetadataNodeId(), library.getFormalMetadataRoot(),
                library.getLocalMetadataRoot(),
                library.getCreatedAt() == null ? null : library.getCreatedAt().toString(),
                library.getUpdatedAt() == null ? null : library.getUpdatedAt().toString(),
                content==null?null:content.getId(), content==null?null:content.getStorageNodeId(), content==null?null:content.getRootPath(),
                content==null?null:contentDisplayPathOf(content),
                library.getDisplayOrder() == null ? 0 : library.getDisplayOrder(),
                Boolean.TRUE.equals(library.getIsDefault()),
                totalWorks, typeCounts.isEmpty() ? Map.of() : new LinkedHashMap<>(typeCounts),
                activeScan == null ? null : activeScan.getJobId(),
                activeScan == null ? null : activeScan.getRunId());
    }

    public DirectoryView toDirectoryView(MediaLibraryDirectory directory) {
        return new DirectoryView(directory.getId(), directory.getLibraryId(),
                directory.getStorageNodeId(), directory.getRootPath(), directory.getRole(),
                directory.getDisplayName(),
                directory.getCreatedAt() == null ? null : directory.getCreatedAt().toString());
    }

    @Transactional(readOnly = true)
    public MediaLibrary require(UUID id) {
        return libraries.findById(id).orElseThrow(() -> new IllegalArgumentException("资源库不存在: " + id));
    }

    /**
     * 删除资源库（用户实测反馈：设置页无法删除建错的库）。
     *
     * <p>安全语义：
     * <ul>
     *   <li>库内仍有版本组时拒绝——用户目录里的正文/原件是用户自己的文件，系统从不删除；
     *       「清空资料」不属于删除接口的职责，先把库内资料处理完再来删；</li>
     *   <li>挂在该库的整理（扫描）作业记录随库一起删除：library_scan_jobs.library_id 非空且为
     *       NO ACTION 外键，保留记录会永久挡住删除；作业行本身只是逐项检查点承载；</li>
     *   <li>目录登记（media_library_directories）与库路由（storage_routings）由外键级联清理；</li>
     *   <li>该库的系统缓存目录（可重建副本）在淘汰写锁内清理，失败不阻塞删除——缓存本来就可重建；</li>
     *   <li>显式指定的正式位置、资源库目录里的任何物理文件一律不动。</li>
     * </ul>
     */
    @Transactional
    public void deleteLibrary(UUID id) {
        MediaLibrary library = require(id);
        long groupCount = groups.countByLibraryId(id);
        if (groupCount > 0) {
            throw new IllegalArgumentException("库内仍有 " + groupCount + " 个版本组，无法删除资源库；物理文件不会被系统删除，请先处理库内资料");
        }
        scanJobs.deleteByLibraryIdOrSourceLibraryIdOrTargetLibraryId(id, id, id);
        try {
            cacheCoordinator.runEviction(id, () -> {
                for (LocalMetadataCache cache : storeFactory.cacheReaders(library)) {
                    deleteTree(cache.cacheRoot());
                }
            });
        } catch (RuntimeException cleanupFailure) {
            // 缓存目录残留不影响删除语义：副本可重建，清理失败只留待后续缓存清扫。
            LOG.log(System.Logger.Level.WARNING, "删除资源库时缓存目录清理失败，跳过: library={0}", id);
        }
        libraries.delete(library);
    }

    /** 空缓存树递归删除；目录不存在直接跳过（新建未用过的库没有缓存目录）。 */
    private void deleteTree(Path root) {
        if (!Files.isDirectory(root)) return;
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); }
                catch (java.io.IOException ignored) { /* 单个残留文件不阻塞整树清理 */ }
            });
        } catch (java.io.IOException ignored) { /* 根目录不可读时跳过 */ }
    }

    @Transactional(readOnly = true)
    public List<MediaLibraryDirectory> directories(UUID libraryId) {
        require(libraryId);
        return directories.findByLibraryId(libraryId);
    }

    @Transactional
    public MediaLibrary updateSettings(UUID libraryId, Map<String, Object> patch) {
        MediaLibrary library = require(libraryId);
        if (patch != null) library.getSettings().putAll(patch);
        return libraries.save(library);
    }

    /**
     * 持久化优先级顺序（REQ-LIBRARY-01 2026-11-17 定案：默认库概念已撤下，只剩一套优先级排列）：
     * 请求必须恰好包含当前全部库 ID（无缺失、无多余、无重复），按传入次序重写 displayOrder（从 0 开始连续）。
     * 不接受部分更新，避免顺序与实际库集合漂移。
     *
     * <p>写入隔离（复核 P2-2 修复）：只执行 display_order 单列 JPQL 更新，不做整实体 save，
     * 因此并发事务对库名、设置、媒体类型、遗留 is_default 等字段的修改绝不会被排序事务覆盖。
     * 批量更新不回写一级缓存，更新后清空持久化上下文再重读，返回值反映数据库最新状态。
     */
    @Transactional
    public List<MediaLibrary> reorder(List<UUID> orderedIds) {
        if (orderedIds == null || orderedIds.isEmpty()) throw new IllegalArgumentException("排列顺序不能为空");
        List<MediaLibrary> current = libraries.findAllByOrderByDisplayOrderAscIdAsc();
        if (orderedIds.size() != current.size()
                || !new HashSet<>(orderedIds).equals(new HashSet<>(current.stream().map(MediaLibrary::getId).toList()))) {
            throw new IllegalArgumentException("排列顺序必须包含当前全部资源库且不能重复");
        }
        for (int i = 0; i < orderedIds.size(); i++) {
            libraries.updateDisplayOrder(orderedIds.get(i), i);
        }
        entityManager.flush();
        entityManager.clear();
        return libraries.findAllByOrderByDisplayOrderAscIdAsc();
    }
}
