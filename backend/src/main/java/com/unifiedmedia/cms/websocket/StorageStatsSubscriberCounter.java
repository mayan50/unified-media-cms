package com.unifiedmedia.cms.websocket;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 存储统计 WS 订阅计数器。
 *
 * 监听 STOMP 的 SessionSubscribeEvent / SessionUnsubscribeEvent，
 * 针对 /topic/storage/stats 维护 AtomicInteger subscriberCount。
 * 当 subscriberCount == 0 时，定时推送任务直接 return，实现零性能损耗。
 */
@Slf4j
@Component
public class StorageStatsSubscriberCounter {

    private final AtomicInteger subscriberCount = new AtomicInteger(0);

    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String destination = accessor.getDestination();
        if ("/topic/storage/stats".equals(destination)) {
            int count = subscriberCount.incrementAndGet();
            log.info("[WS-StorageStats] Subscriber joined, count={}", count);
        }
    }

    @EventListener
    public void onUnsubscribe(SessionUnsubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String destination = accessor.getDestination();
        if ("/topic/storage/stats".equals(destination)) {
            int count = subscriberCount.decrementAndGet();
            if (count < 0) count = 0; // 安全兜底
            log.info("[WS-StorageStats] Subscriber left, count={}", count);
        }
    }

    public boolean hasSubscribers() {
        return subscriberCount.get() > 0;
    }

    public int getSubscriberCount() {
        return subscriberCount.get();
    }
}
