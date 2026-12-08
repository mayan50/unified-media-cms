package com.unifiedmedia.cms.auth;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URI;
import java.util.Map;

/**
 * WebSocket `/ws` 握手认证与 Origin 同源校验拦截器：
 * 当 {@code cms.auth.enabled=true} 时，未携带有效 {@code CMS_SESSION} Cookie 或跨站 Origin 的连接将被拒绝。
 */
@Component
public class AuthWebSocketHandshakeInterceptor implements HandshakeInterceptor {

    private final AuthService authService;
    private final AuthProperties properties;

    public AuthWebSocketHandshakeInterceptor(AuthService authService, AuthProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (!authService.isEnabled()) {
            return true;
        }
        String origin = request.getHeaders().getOrigin();
        if (origin != null && !origin.isBlank() && !isAllowedOrigin(origin, request)) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        String cookieHeader = request.getHeaders().getFirst(HttpHeaders.COOKIE);
        String rawSession = AuthCookies.readCookieFromHeader(cookieHeader, AuthCookies.SESSION_COOKIE);
        var context = authService.resolveSession(rawSession);
        if (context.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attributes.put(AuthWebSocketSessionRegistry.ATTR_USER_ID, context.get().user().getId());
        attributes.put(AuthWebSocketSessionRegistry.ATTR_SESSION_ID, context.get().session().getId());
        attributes.put(AuthWebSocketSessionRegistry.ATTR_EXPIRES_AT, context.get().session().getExpiresAt());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {}

    private boolean isAllowedOrigin(String origin, ServerHttpRequest request) {
        if (properties.allowedOriginList().stream().anyMatch(allowed -> allowed.equalsIgnoreCase(origin))) {
            return true;
        }
        try {
            URI originUri = URI.create(origin);
            String scheme = originUri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return false;
            }
            if (originUri.getHost() == null || originUri.getHost().isBlank()) {
                return false;
            }
            String hostHeader = request.getHeaders().getFirst("X-Forwarded-Host");
            if (hostHeader == null || hostHeader.isBlank()) {
                hostHeader = request.getHeaders().getFirst(HttpHeaders.HOST);
            }
            if (hostHeader == null || hostHeader.isBlank()) return false;
            int comma = hostHeader.indexOf(',');
            String effectiveHost = (comma > 0 ? hostHeader.substring(0, comma) : hostHeader).trim();
            String originHostPort = originUri.getPort() > 0
                    ? originUri.getHost() + ":" + originUri.getPort()
                    : originUri.getHost();
            return effectiveHost.equalsIgnoreCase(originHostPort) || effectiveHost.equalsIgnoreCase(originUri.getHost());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
