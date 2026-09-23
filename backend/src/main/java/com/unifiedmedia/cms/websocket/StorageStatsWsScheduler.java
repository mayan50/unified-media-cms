package com.unifiedmedia.cms.websocket;

import com.unifiedmedia.cms.service.StorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 存储容量 WS 定时推送调度器。
 *
 * 每 10 秒推送一次各节点容量数据。
 * 如果 subscriberCount == 0，直接 return，连 OS API 都不调，实现零损耗。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StorageStatsWsScheduler {

    private final StorageStatsSubscriberCounter subscriberCounter;
    private final WebSocketOpsEventPublisher opsEventPublisher;
    private final StorageService storageService;

    @Scheduled(fixedDelay = 10000) // 10 秒
    public void pushStorageStats() {
        if (!subscriberCounter.hasSubscribers()) {
            return; // 零损耗！无前端连接时完全不执行
        }

        try {
            List<Map<String, Object>> stats = storageService.getStorageMetricsOnly();
            opsEventPublisher.pushStorageStats(stats);
        } catch (Exception e) {
            log.error("[WS-StorageStats] Failed to push storage stats", e);
        }
    }
}
