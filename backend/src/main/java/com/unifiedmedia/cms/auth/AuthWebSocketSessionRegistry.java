package com.unifiedmedia.cms.auth;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 追踪已认证的在线 WebSocket 会话，确保登出、踢下线或修改密码时立即切断既有长连接。
 */
@Component
public class AuthWebSocketSessionRegistry {
    public static final String ATTR_USER_ID = "authUserId";
    public static final String ATTR_SESSION_ID = "authSessionId";
    static final String ATTR_EXPIRES_AT = "authExpiresAt";
    private static final CloseStatus REVOKED_STATUS = new CloseStatus(CloseStatus.POLICY_VIOLATION.getCode(), "Session revoked");

    private final Map<UUID, Set<WebSocketSession>> bySessionId = new ConcurrentHashMap<>();
    private final Map<UUID, Set<WebSocketSession>> byUserId = new ConcurrentHashMap<>();

    public void register(WebSocketSession wsSession) {
        if (wsSession == null) return;
        UUID sessionId = attrUuid(wsSession, ATTR_SESSION_ID);
        UUID userId = attrUuid(wsSession, ATTR_USER_ID);
        if (sessionId != null) {
            add(bySessionId, sessionId, wsSession);
        }
        if (userId != null) {
            add(byUserId, userId, wsSession);
        }
    }

    private static void add(Map<UUID, Set<WebSocketSession>> index, UUID id, WebSocketSession session) {
        index.compute(id, (key, current) -> {
            Set<WebSocketSession> sessions = current == null ? ConcurrentHashMap.newKeySet() : current;
            sessions.add(session);
            return sessions;
        });
    }

    public void unregister(WebSocketSession wsSession) {
        if (wsSession == null) return;
        UUID sessionId = attrUuid(wsSession, ATTR_SESSION_ID);
        UUID userId = attrUuid(wsSession, ATTR_USER_ID);
        if (sessionId != null) {
            bySessionId.computeIfPresent(sessionId, (k, set) -> {
                set.remove(wsSession);
                return set.isEmpty() ? null : set;
            });
        }
        if (userId != null) {
            byUserId.computeIfPresent(userId, (k, set) -> {
                set.remove(wsSession);
                return set.isEmpty() ? null : set;
            });
        }
    }

    public int closeBySessionId(UUID authSessionId) {
        if (authSessionId == null) return 0;
        Set<WebSocketSession> targets = bySessionId.remove(authSessionId);
        if (targets == null || targets.isEmpty()) return 0;
        int closed = 0;
        for (WebSocketSession ws : targets) {
            unregister(ws);
            if (closeQuietly(ws)) closed++;
        }
        return closed;
    }

    public int closeByUserExcept(UUID userId, UUID keepAuthSessionId) {
        if (userId == null) return 0;
        Set<WebSocketSession> candidates = byUserId.get(userId);
        if (candidates == null || candidates.isEmpty()) return 0;
        int closed = 0;
        for (WebSocketSession ws : Set.copyOf(candidates)) {
            UUID sid = attrUuid(ws, ATTR_SESSION_ID);
            if (keepAuthSessionId != null && Objects.equals(sid, keepAuthSessionId)) continue;
            unregister(ws);
            if (closeQuietly(ws)) closed++;
        }
        return closed;
    }

    Set<UUID> dueSessionIds(Instant now) {
        Set<UUID> due = new HashSet<>();
        bySessionId.forEach((id, sockets) -> {
            if (sockets.stream().anyMatch(socket -> socket.getAttributes().get(ATTR_EXPIRES_AT) instanceof Instant expiry
                    && !expiry.isAfter(now))) {
                due.add(id);
            }
        });
        return due;
    }

    void updateExpiry(UUID id, Instant expiresAt) {
        bySessionId.getOrDefault(id, Set.of()).forEach(socket -> socket.getAttributes().put(ATTR_EXPIRES_AT, expiresAt));
    }

    private static UUID attrUuid(WebSocketSession wsSession, String key) {
        Object val = wsSession.getAttributes().get(key);
        return val instanceof UUID id ? id : null;
    }

    private static boolean closeQuietly(WebSocketSession ws) {
        try {
            if (ws.isOpen()) {
                ws.close(REVOKED_STATUS);
                return true;
            }
        } catch (IOException ignored) {
            // 连接已断开时忽略
        }
        return false;
    }
}
