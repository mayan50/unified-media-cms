package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.StringWriter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 存储路由解析器。
 * 
 * 核心逻辑：
 * 1. 根据 media_category + attachment_role 匹配 storage_routings 表
 * 2. 使用权重积分法计算得分：精确Category +100, 精确Role +100, 再加 priority
 * 3. 取得分最高的路由规则
 * 4. 使用 Pebble 模板引擎渲染 path_template 生成最终路径
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageRoutingService {

    private final StorageRoutingRepository routingRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final PebbleEngine pebbleEngine;

    /** 路由规则缓存：volatile 引用 + 不可变列表，保证并发读安全 */
    private volatile List<StorageRouting> cachedRoutings = List.of();
    private final AtomicLong lastRefreshTime = new AtomicLong(0);
    private static final long CACHE_TTL_MS = 60_000; // 1 分钟缓存

    /**
     * 解析路由，返回目标存储节点和渲染后的相对路径。
     *
     * @param mediaCategory   资产大类（如 BOOK, VIDEO）
     * @param attachmentRole  附件职责（如 COVER, BACKDROP）
     * @param contextVars     模板变量上下文（asset, material, date 等）
     * @return RoutingResult 包含目标节点和渲染路径
     */
    public RoutingResult resolve(String mediaCategory, String attachmentRole, Map<String, Object> contextVars) {
        List<StorageRouting> routings = getRoutings();

        // 按权重积分法匹配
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

        // 渲染路径模板
        String relativePath = renderTemplate(bestMatch.getPathTemplate(), contextVars);

        // 路径安全校验：禁止路径遍历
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
     * 使用 Pebble 渲染路径模板。
     */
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

    /**
     * 获取路由规则列表（带缓存）。
     * 使用双重检查锁定模式，保证并发安全。
     */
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

    /**
     * 强制刷新路由缓存。
     */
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
