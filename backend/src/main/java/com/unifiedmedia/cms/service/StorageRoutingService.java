package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.exception.InsufficientStorageException;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.executor.PublicationStageException;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本次目标以内的相对路径规则，以及既有自动发布的容量路由。
 * snapshotRules/selectTemplate 用于新整理；以下 resolve 链仅供既有自动发布调用。
 *
 * 核心逻辑：
 * 1. 根据 media_category + attachment_role 匹配 storage_routings 表
 * 2. 使用权重积分法计算得分：精确Category +100, 精确Role +100, 再加 priority
 * 3. 取得分最高的路由规则
 * 4. 使用 Pebble 模板引擎渲染 path_template 生成最终路径
 * 5. 写入前执行容量探针，不足则紧急GC → 溢出降级 → 熔断
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageRoutingService {

    private final StorageRoutingRepository routingRepository;
    private final com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository libraryDirectories;
    private final StorageNodeRepository storageNodeRepository;
    private final TrashFileRepository trashFileRepository;
    private final com.unifiedmedia.cms.content.TrashReclamation reclamation;
    private final StorageAdapterRegistry adapterRegistry;
    private final OutputPathRenderer outputPaths;
    private final com.unifiedmedia.cms.content.ManagedResourceCleanup resourceCleanup;

    public static final String DEFAULT_PATH = "{{asset.title}}/{{material.fileName}}";

    public List<com.unifiedmedia.cms.library.model.StoragePathRule> snapshotRules(UUID libraryId) {
        return getRoutings().stream().filter(r -> r.getLibraryId() == null || r.getLibraryId().equals(libraryId))
                .filter(r -> "ALL".equals(r.getAttachmentRole()))
                .map(r -> new com.unifiedmedia.cms.library.model.StoragePathRule(r.getId(), r.getLibraryId(),
                        r.getMediaCategory(), r.getPriority(), r.getPathTemplate())).toList();
    }

    /** Scope first, then priority, then exact type; stable ID resolves an otherwise equal tie. */
    public static String selectTemplate(List<com.unifiedmedia.cms.library.model.StoragePathRule> rules,
                                        UUID libraryId, String type) {
        return rules.stream().filter(r -> r.libraryId() == null || r.libraryId().equals(libraryId))
                .filter(r -> "ALL".equals(r.mediaCategory()) || type.equals(r.mediaCategory()))
                .sorted(Comparator.<com.unifiedmedia.cms.library.model.StoragePathRule>comparingInt(r -> r.libraryId() == null ? 0 : 1).reversed()
                        .thenComparing(Comparator.comparingInt(com.unifiedmedia.cms.library.model.StoragePathRule::priority).reversed())
                        .thenComparing(r -> "ALL".equals(r.mediaCategory()) ? 1 : 0)
                        .thenComparing(r -> r.id().toString()))
                .map(com.unifiedmedia.cms.library.model.StoragePathRule::template).findFirst().orElse(DEFAULT_PATH);
    }

    public String templateForTarget(UUID nodeId, String root, String type) {
        // The most specific registered output root identifies its library. Temporary
        // destinations deliberately use global rules and never auto-create a library.
        StorageNode node=storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("所选输出存储不存在"));
        String normalized=com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node,root);
        if ("LOCAL".equalsIgnoreCase(node.getProviderType())) {
            java.nio.file.Path requested=java.nio.file.Path.of(normalized).toAbsolutePath().normalize();
            java.nio.file.Path existing=requested;
            while (!java.nio.file.Files.exists(existing) && existing.getParent()!=null) existing=existing.getParent();
            try { normalized=existing.toRealPath().resolve(existing.relativize(requested)).normalize().toString(); }
            catch (java.io.IOException failure) { throw new IllegalArgumentException("无法确认本地输出目录的位置",failure); }
        }
        final String effectiveRoot=normalized;
        var matches = libraryDirectories.findByStorageNodeId(nodeId).stream()
                .filter(d -> !"SOURCE".equals(d.getRole()))
                .filter(d -> effectiveRoot.equals(d.getRootPath()) || effectiveRoot.startsWith(d.getRootPath().replaceAll("/+$", "") + "/"))
                .sorted(Comparator.comparingInt((com.unifiedmedia.cms.entity.MediaLibraryDirectory d) -> d.getRootPath().length()).reversed()).toList();
        UUID libraryId = matches.isEmpty() ? null : matches.get(0).getLibraryId();
        if (matches.size() > 1 && matches.get(0).getRootPath().length() == matches.get(1).getRootPath().length()
                && !matches.get(0).getLibraryId().equals(matches.get(1).getLibraryId()))
            throw new IllegalArgumentException("输出目录属于多个库，请先明确库目录归属");
        return selectTemplate(snapshotRules(libraryId), libraryId, type);
    }

    public String renderRelative(String template, Map<String,Object> variables) {
        return outputPaths.render(template, variables);
    }

    /** 路由规则缓存：volatile 引用 + 不可变列表，保证并发读安全 */
    private volatile List<StorageRouting> cachedRoutings = List.of();
    private final AtomicLong lastRefreshTime = new AtomicLong(0);
    private static final long CACHE_TTL_MS = 60_000; // 1 分钟缓存

    /** 紧急 GC 时间上限（毫秒） */
    private static final long EMERGENCY_GC_TIMEOUT_MS = 15_000;

    /** Trash 文件待清理状态 */
    private static final String TRASH_STATUS_PENDING = "PENDING";

    /**
     * 解析路由，返回目标存储节点和渲染后的相对路径。
     * 不做容量检查，仅做路由匹配。
     */
    public RoutingResult resolve(String mediaCategory, String attachmentRole, Map<String, Object> contextVars) {
        List<StorageRouting> routings = getRoutings();

        StorageRouting bestMatch = null;
        int bestScore = -1;

        for (StorageRouting routing : routings) {
            if (routing.getLibraryId() == null && routing.getPrimaryNode() != null && routing.matches(mediaCategory, attachmentRole)) {
                int score = routing.calculateScore(mediaCategory, attachmentRole);
                if (score > bestScore) {
                    bestScore = score;
                    bestMatch = routing;
                }
            }
        }

        if (bestMatch == null) {
            throw new IllegalStateException(
                    "No storage routing found for category=" + mediaCategory + ", role=" + attachmentRole);
        }

        if (Boolean.TRUE.equals(bestMatch.getPrimaryNode().getIsReadonly()) || Boolean.TRUE.equals(bestMatch.getPrimaryNode().getIsMaintaining()))
            throw new IllegalStateException("所选输出存储只读或正在维护");
        String relativePath = renderTemplate(bestMatch.getPathTemplate(), contextVars);

        if (relativePath.contains("..")) {
            throw new IllegalArgumentException(
                    "Rendered path contains path traversal (..): " + relativePath);
        }

        log.debug("[StorageRouting] Resolved: category={}, role={} → node={}, path={}, score={}",
                mediaCategory, attachmentRole,
                bestMatch.getPrimaryNode().getName(), relativePath, bestScore);

        String directory = bestMatch.getOutputDirectory();
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException("存储规则未配置输出目录，请选择实际位置");
        }
        String target = com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(bestMatch.getPrimaryNode(), directory, relativePath);
        return new RoutingResult(bestMatch.getPrimaryNode(), target, directory);
    }

    /**
     * 解析路由并执行容量检查与溢出降级。
     *
     * 拦截链路：
     * 1. 常规路由匹配 → 目标节点
     * 2. OS 探针 → 真实剩余容量
     * 3. 剩余 > 阈值 → 放行
     * 4. 剩余 < 阈值 → 紧急 GC → 重新探针
     * 5. 仍然不足 → 溢出到其他节点
     * 6. 全部不足 → 熔断 InsufficientStorageException
     *
     * @param mediaCategory   资产大类
     * @param attachmentRole  附件职责
     * @param contextVars     模板变量上下文
     * @param fileSize        待写入文件的大小（字节），用于熔断时报告
     */
    public RoutingResult resolveWithOverflow(String mediaCategory, String attachmentRole,
                                              Map<String, Object> contextVars, long fileSize) {
        // 1. 常规路由匹配
        RoutingResult primary = resolve(mediaCategory, attachmentRole, contextVars);
        StorageNode targetNode = primary.storageNode();

        // 2. 容量探针
        StorageMetrics metrics = probeMetrics(targetNode, primary.outputDirectory());
        long threshold = targetNode.getAutoSwitchThreshold() != null ? targetNode.getAutoSwitchThreshold() : 0L;

        if (metrics.availableCapacity() < 0 || metrics.availableCapacity() > Math.max(threshold, fileSize)) {
            log.debug("[StorageRouting] Capacity OK: node={}, available={}, threshold={}",
                    targetNode.getName(), metrics.availableCapacity(), threshold);
            return primary;
        }

        log.warn("[StorageRouting] Capacity low: node={}, available={}, threshold={}",
                targetNode.getName(), metrics.availableCapacity(), threshold);

        // 3. 紧急 GC
        if (tryEmergencyGc(targetNode, threshold - metrics.availableCapacity())) {
            metrics = probeMetrics(targetNode, primary.outputDirectory());
            if (metrics.availableCapacity() > Math.max(threshold, fileSize)) {
                log.info("[StorageRouting] Emergency GC freed enough space: node={}, available={}",
                        targetNode.getName(), metrics.availableCapacity());
                return primary;
            }
        }

        // 4. 溢出降级：遍历其他可写入节点
        RoutingResult fallback = findFallbackRouting(targetNode.getId(), mediaCategory, attachmentRole, contextVars, fileSize);
        if (fallback != null) {
            log.info("[StorageRouting] Overflow to fallback node: {} → {}",
                    targetNode.getName(), fallback.storageNode().getName());
            return fallback;
        }

        // 5. 熔断
        log.error("[StorageRouting] [FATAL] 所有存储节点容量均已触达安全红线，写操作已被拦截");
        throw new InsufficientStorageException(targetNode.getId(), fileSize, metrics.availableCapacity());
    }

    /**
     * 用户显式选择输出节点时使用。
     * 目标相对路径仍由 PublicationPlanner 决定；显式选择不做静默 fallback。
     */
    public RoutingResult resolvePreferredNode(UUID nodeId, String directory, long fileSize) {
        StorageNode node = storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("所选输出存储不存在"));
        if (Boolean.TRUE.equals(node.getIsReadonly())) {
            throw new IllegalStateException("所选输出存储为只读");
        }
        if (Boolean.TRUE.equals(node.getIsMaintaining())) {
            throw new IllegalStateException("所选输出存储正在维护");
        }

        directory = com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node, directory);
        StorageMetrics metrics = probeMetrics(node, directory);
        long threshold = node.getAutoSwitchThreshold() != null ? node.getAutoSwitchThreshold() : 0L;
        if (metrics.availableCapacity() >= 0 && metrics.availableCapacity() <= Math.max(threshold, fileSize)) {
            throw new InsufficientStorageException(node.getId(), fileSize, metrics.availableCapacity());
        }
        return new RoutingResult(node, null, directory);
    }

    // ═══════════════════════════════════════
    //  容量探针与溢出降级
    // ═══════════════════════════════════════

    /**
     * 探测指定节点的容量指标。
     * <p>
     * 探测失败时直接抛出异常，不返回零值降级——让用户知道存储有问题。
     */
    private StorageMetrics probeMetrics(StorageNode node, String directory) {
        try {
            StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
            return adapter.getStorageMetrics(node, directory);
        } catch (java.util.concurrent.CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            throw PublicationStageException.of(PublicationStageException.Stage.CHECK_CAPACITY, failure);
        }
    }

    /**
     * 紧急 GC：清理 trash_files 中指定节点的待删除文件，限时 15 秒。
     * 优先删大文件以释放更多空间。
     *
     * @param node 目标节点
     * @param neededBytes 需要释放的字节数
     * @return true 如果执行了 GC（不论是否释放了足够空间）
     */
    private boolean tryEmergencyGc(StorageNode node, long neededBytes) {
        List<TrashFile> pendingTrash = trashFileRepository
                .findByStorageNodeIdAndStatusOrderByFileSizeDesc(node.getId(), TRASH_STATUS_PENDING);

        if (pendingTrash.isEmpty()) {
            log.debug("[StorageRouting] No pending trash for node {}", node.getName());
            return false;
        }

        log.info("[StorageRouting] Starting emergency GC: node={}, pendingTrash={}, neededBytes={}",
                node.getName(), pendingTrash.size(), neededBytes);

        long startTime = System.currentTimeMillis();
        long freedBytes = 0;

        for (TrashFile trash : pendingTrash) {
            // 检查超时
            if (System.currentTimeMillis() - startTime > EMERGENCY_GC_TIMEOUT_MS) {
                log.warn("[StorageRouting] Emergency GC timed out after {}ms, freed {} bytes",
                        EMERGENCY_GC_TIMEOUT_MS, freedBytes);
                break;
            }

            try {
                if (reclamation.reclaim(trash.getId())) freedBytes += trash.getFileSize()!=null ? trash.getFileSize() : 0;
            } catch (Exception e) {
                log.warn("[StorageRouting] Failed to delete trash file: {}", trash.getFilePath(), e);
                // 继续删下一个，不因单个文件失败中断
            }
        }

        log.info("[StorageRouting] Emergency GC completed: freed {} bytes in {}ms",
                freedBytes, System.currentTimeMillis() - startTime);
        return true;
    }

    /**
     * 寻找备用着陆节点：遍历其他可写入且非维护中的节点，选剩余容量最大的。
     *
     * @param excludeNodeId 排除的节点（通常是当前目标节点）
     * 只有明确配置了匹配规则与输出目录的连接才可作为备用，不猜测位置。
     * @return 备用节点，或 null
     */
    private RoutingResult findFallbackRouting(UUID excluded, String category, String role,
            Map<String, Object> vars, long size) {
        // A connection alone has no output directory. Only an explicit matching rule is eligible.
        RoutingResult best = null;
        long bestAvailable = -1;
        for (StorageRouting routing : getRoutings()) {
            StorageNode node = routing.getPrimaryNode();
            if (routing.getLibraryId() != null || node == null || !routing.matches(category, role) || node.getId().equals(excluded)
                    || Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining())
                    || routing.getOutputDirectory() == null || routing.getOutputDirectory().isBlank()) continue;
            String directory = com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node, routing.getOutputDirectory());
            long available = probeMetrics(node, directory).availableCapacity();
            if (available < 0) available = Long.MAX_VALUE;
            long threshold = node.getAutoSwitchThreshold() == null ? 0 : node.getAutoSwitchThreshold();
            if (available > Math.max(threshold, size) && available > bestAvailable) {
                best = new RoutingResult(node, com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(
                        node, directory, renderTemplate(routing.getPathTemplate(), vars)), directory);
                bestAvailable = available;
            }
        }
        return best;
    }

    // ═══════════════════════════════════════
    //  路由缓存
    // ═══════════════════════════════════════

    private String renderTemplate(String template, Map<String, Object> contextVars) {
        return outputPaths.render(template, contextVars);
    }

    private List<StorageRouting> getRoutings() {
        long now = System.currentTimeMillis();
        if (cachedRoutings.isEmpty() || (now - lastRefreshTime.get()) > CACHE_TTL_MS) {
            synchronized (this) {
                now = System.currentTimeMillis();
                if (cachedRoutings.isEmpty() || (now - lastRefreshTime.get()) > CACHE_TTL_MS) {
                    cachedRoutings = List.copyOf(routingRepository.findAll());
                    lastRefreshTime.set(now);
                    log.debug("[StorageRouting] Cache refreshed, {} rules loaded", cachedRoutings.size());
                }
            }
        }
        return cachedRoutings;
    }

    public void refreshCache() {
        synchronized (this) {
            cachedRoutings = List.of();
            lastRefreshTime.set(0);
        }
        log.info("[StorageRouting] Cache invalidated");
    }

    /**
     * 路由解析结果。
     */
    public record RoutingResult(StorageNode storageNode, String relativePath, String outputDirectory) {
        public RoutingResult(StorageNode node, String path) { this(node, path, null); }
    }
}
