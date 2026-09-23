package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.exception.InsufficientStorageException;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 存储路由解析器 — 含容量探针与溢出降级。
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
    private final StorageNodeRepository storageNodeRepository;
    private final TrashFileRepository trashFileRepository;
    private final StorageAdapterRegistry adapterRegistry;
    private final PebbleEngine pebbleEngine;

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
            if (routing.matches(mediaCategory, attachmentRole)) {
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

        String relativePath = renderTemplate(bestMatch.getPathTemplate(), contextVars);

        if (relativePath.contains("..")) {
            throw new IllegalArgumentException(
                    "Rendered path contains path traversal (..): " + relativePath);
        }

        log.debug("[StorageRouting] Resolved: category={}, role={} → node={}, path={}, score={}",
                mediaCategory, attachmentRole,
                bestMatch.getPrimaryNode().getName(), relativePath, bestScore);

        return new RoutingResult(bestMatch.getPrimaryNode(), relativePath);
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
        StorageMetrics metrics = probeMetrics(targetNode);
        long threshold = targetNode.getAutoSwitchThreshold() != null ? targetNode.getAutoSwitchThreshold() : 0L;

        if (metrics.availableCapacity() > threshold) {
            log.debug("[StorageRouting] Capacity OK: node={}, available={}, threshold={}",
                    targetNode.getName(), metrics.availableCapacity(), threshold);
            return primary;
        }

        log.warn("[StorageRouting] Capacity low: node={}, available={}, threshold={}",
                targetNode.getName(), metrics.availableCapacity(), threshold);

        // 3. 紧急 GC
        if (tryEmergencyGc(targetNode, threshold - metrics.availableCapacity())) {
            metrics = probeMetrics(targetNode);
            if (metrics.availableCapacity() > threshold) {
                log.info("[StorageRouting] Emergency GC freed enough space: node={}, available={}",
                        targetNode.getName(), metrics.availableCapacity());
                return primary;
            }
        }

        // 4. 溢出降级：遍历其他可写入节点
        StorageNode fallback = findFallbackNode(targetNode.getId(), threshold);
        if (fallback != null) {
            log.info("[StorageRouting] Overflow to fallback node: {} → {}",
                    targetNode.getName(), fallback.getName());
            return new RoutingResult(fallback, primary.relativePath());
        }

        // 5. 熔断
        log.error("[StorageRouting] [FATAL] 所有存储节点容量均已触达安全红线，写操作已被拦截");
        throw new InsufficientStorageException(targetNode.getId(), fileSize, metrics.availableCapacity());
    }

    // ═══════════════════════════════════════
    //  容量探针与溢出降级
    // ═══════════════════════════════════════

    /**
     * 探测指定节点的容量指标。
     * <p>
     * 探测失败时直接抛出异常，不返回零值降级——让用户知道存储有问题。
     */
    private StorageMetrics probeMetrics(StorageNode node) {
        try {
            StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
            return adapter.getStorageMetrics(node);
        } catch (Exception e) {
            log.error("[StorageRouting] Failed to probe metrics for node {}: {}", node.getName(), e.getMessage());
            throw new RuntimeException(
                    "存储节点 '" + node.getName() + "' 连接失败，请检查配置和连通性: " + e.getMessage(), e);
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
                Path filePath = Path.of(trash.getFilePath());
                if (Files.exists(filePath)) {
                    Files.delete(filePath);
                    freedBytes += trash.getFileSize() != null ? trash.getFileSize() : 0;
                    log.debug("[StorageRouting] Deleted trash file: {}", trash.getFilePath());
                }
                trashFileRepository.markDeleted(trash.getId());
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
     * @param minThreshold 最低可用容量阈值
     * @return 备用节点，或 null
     */
    private StorageNode findFallbackNode(UUID excludeNodeId, long minThreshold) {
        List<StorageNode> writableNodes = storageNodeRepository.findByIsReadonlyFalse();

        StorageNode bestNode = null;
        long bestAvailable = -1;

        for (StorageNode node : writableNodes) {
            if (node.getId().equals(excludeNodeId)) continue;
            // 跳过维护中的节点
            if (Boolean.TRUE.equals(node.getIsMaintaining())) continue;

            StorageMetrics metrics = probeMetrics(node);
            if (metrics.availableCapacity() > minThreshold && metrics.availableCapacity() > bestAvailable) {
                bestNode = node;
                bestAvailable = metrics.availableCapacity();
            }
        }

        return bestNode;
    }

    // ═══════════════════════════════════════
    //  路由缓存
    // ═══════════════════════════════════════

    private String renderTemplate(String template, Map<String, Object> contextVars) {
        try {
            PebbleTemplate compiled = pebbleEngine.getLiteralTemplate(template);
            StringWriter writer = new StringWriter();
            compiled.evaluate(writer, contextVars);
            return writer.toString();
        } catch (Exception e) {
            log.error("[StorageRouting] Failed to render template: {}", template, e);
            throw new RuntimeException("Template rendering failed: " + template, e);
        }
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
    public record RoutingResult(StorageNode storageNode, String relativePath) {}
}
