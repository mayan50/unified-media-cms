package com.unifiedmedia.cms.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;

/**
 * 全局 API 认证与 CSRF 双重提交校验过滤器。
 * <ul>
 *   <li>当 {@code cms.auth.enabled=false} 时完全直通（本机开发与非认证单测无感）；</li>
 *   <li>当 {@code cms.auth.enabled=true} 时，保护所有 {@code /api/**}（仅放行公开认证端点与 {@code /api/health}）；</li>
 *   <li>对已认证的写请求（POST/PUT/PATCH/DELETE）强制校验 {@code X-CSRF-Token} 与 {@code CMS_CSRF} Cookie 匹配。</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {
    public static final String ATTR_AUTH_CONTEXT = AuthFilter.class.getName() + ".CONTEXT";

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final PathPattern STATUS = parse("/api/auth/status");
    private static final PathPattern LOGOUT = parse("/api/auth/logout");
    private static final Set<PathPattern> PUBLIC_READS = Set.of(STATUS, parse("/api/health"));
    private static final Set<PathPattern> PUBLIC_WRITES = Set.of(
            parse("/api/auth/setup"), parse("/api/auth/login"), parse("/api/auth/verify-2fa"), LOGOUT);

    private final AuthService authService;
    private final AuthProperties properties;
    private final ObjectMapper objectMapper;

    public AuthFilter(AuthService authService, AuthProperties properties, ObjectMapper objectMapper) {
        this.authService = authService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!authService.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        PathContainer path;
        try {
            path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
        } catch (IllegalArgumentException malformedPath) {
            writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_PATH", "请求路径无效");
            return;
        }
        // Read the same decoded path segments that Spring MVC uses for matching.
        boolean apiRequest = path.elements().stream()
                .filter(PathContainer.PathSegment.class::isInstance)
                .map(PathContainer.PathSegment.class::cast)
                .findFirst().map(segment -> "api".equals(segment.valueToMatch())).orElse(false);
        if (!apiRequest) {
            filterChain.doFilter(request, response);
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        // 尝试解析会话（即便在 /api/auth/status 上也需要识别已登录状态）
        String rawSession = AuthCookies.readCookie(request, AuthCookies.SESSION_COOKIE);
        AuthService.AuthenticatedContext context = rawSession != null
                ? authService.resolveSession(rawSession).orElse(null)
                : null;
        if (context != null) {
            request.setAttribute(ATTR_AUTH_CONTEXT, context);
            AuthCookies.ensureCsrfCookie(request, response, properties);
        }

        String method = request.getMethod();
        boolean publicRead = ("GET".equals(method) || "HEAD".equals(method))
                && PUBLIC_READS.stream().anyMatch(pattern -> pattern.matches(path));
        boolean publicWrite = "POST".equals(method)
                && PUBLIC_WRITES.stream().anyMatch(pattern -> pattern.matches(path));
        if (publicRead || publicWrite) {
            if (STATUS.matches(path)) {
                AuthCookies.ensureCsrfCookie(request, response, properties);
            }
            // 已登录用户发起 /api/auth/logout 同样校验 CSRF，防止跨站强制登出
            if (LOGOUT.matches(path) && context != null && !isValidCsrf(request)) {
                writeJsonError(response, HttpServletResponse.SC_FORBIDDEN, "CSRF_INVALID", "安全校验未通过，请刷新页面后重试");
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        if (context == null) {
            writeJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "AUTH_REQUIRED", "请先登录");
            return;
        }

        if (!SAFE_METHODS.contains(method) && !isValidCsrf(request)) {
            writeJsonError(response, HttpServletResponse.SC_FORBIDDEN, "CSRF_INVALID", "安全校验未通过，请刷新页面后重试");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private static boolean isValidCsrf(HttpServletRequest request) {
        String csrfCookie = AuthCookies.readCookie(request, AuthCookies.CSRF_COOKIE);
        String csrfHeader = request.getHeader(AuthCookies.CSRF_HEADER);
        return csrfCookie != null && csrfHeader != null && !csrfCookie.isBlank()
                && MessageDigest.isEqual(csrfCookie.getBytes(StandardCharsets.UTF_8),
                csrfHeader.getBytes(StandardCharsets.UTF_8));
    }

    private static PathPattern parse(String path) {
        return PathPatternParser.defaultInstance.parse(path);
    }

    private void writeJsonError(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), Map.of("code", code, "message", message));
    }
}
