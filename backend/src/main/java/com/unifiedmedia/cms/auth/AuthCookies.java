package com.unifiedmedia.cms.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

import java.time.Duration;

/**
 * 统一管理会话、2FA 挑战与 CSRF Cookie 属性，兼容反代 HTTPS（X-Forwarded-Proto）。
 */
public final class AuthCookies {
    public static final String SESSION_COOKIE = "CMS_SESSION";
    public static final String PENDING_2FA_COOKIE = "CMS_2FA_PENDING";
    public static final String CSRF_COOKIE = "CMS_CSRF";
    public static final String CSRF_HEADER = "X-CSRF-Token";

    private AuthCookies() {}

    public static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    public static String readCookieFromHeader(String cookieHeader, String name) {
        if (cookieHeader == null || cookieHeader.isBlank()) return null;
        for (String pair : cookieHeader.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (name.equals(pair.substring(0, eq).trim())) {
                return pair.substring(eq + 1).trim();
            }
        }
        return null;
    }

    public static boolean isSecure(HttpServletRequest request, AuthProperties properties) {
        String mode = properties.getCookieSecure();
        if ("true".equalsIgnoreCase(mode)) return true;
        if ("false".equalsIgnoreCase(mode)) return false;
        if (request.isSecure()) return true;
        String proto = request.getHeader("X-Forwarded-Proto");
        return proto != null && proto.toLowerCase().startsWith("https");
    }

    public static void setSessionCookie(HttpServletRequest request, HttpServletResponse response,
                                        AuthProperties properties, String rawToken, Duration maxAge) {
        ResponseCookie cookie = ResponseCookie.from(SESSION_COOKIE, rawToken)
                .httpOnly(true)
                .secure(isSecure(request, properties))
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public static void clearSessionCookie(HttpServletRequest request, HttpServletResponse response, AuthProperties properties) {
        ResponseCookie cookie = ResponseCookie.from(SESSION_COOKIE, "")
                .httpOnly(true)
                .secure(isSecure(request, properties))
                .sameSite("Lax")
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public static void setPending2faCookie(HttpServletRequest request, HttpServletResponse response,
                                           AuthProperties properties, String challengeToken) {
        ResponseCookie cookie = ResponseCookie.from(PENDING_2FA_COOKIE, challengeToken)
                .httpOnly(true)
                .secure(isSecure(request, properties))
                .sameSite("Lax")
                .path(request.getContextPath() + "/api/auth")
                .maxAge(Duration.ofMinutes(5))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public static void clearPending2faCookie(HttpServletRequest request, HttpServletResponse response, AuthProperties properties) {
        ResponseCookie cookie = ResponseCookie.from(PENDING_2FA_COOKIE, "")
                .httpOnly(true)
                .secure(isSecure(request, properties))
                .sameSite("Lax")
                .path(request.getContextPath() + "/api/auth")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private static final String ATTR_CSRF_ISSUED = AuthCookies.class.getName() + ".CSRF_ISSUED";

    public static String ensureCsrfCookie(HttpServletRequest request, HttpServletResponse response, AuthProperties properties) {
        Object issued = request.getAttribute(ATTR_CSRF_ISSUED);
        if (issued instanceof String token && token.length() >= 32) {
            return token;
        }
        String existing = readCookie(request, CSRF_COOKIE);
        if (existing != null && existing.length() >= 32) {
            request.setAttribute(ATTR_CSRF_ISSUED, existing);
            return existing;
        }
        String token = PasswordHasher.generateToken(32);
        request.setAttribute(ATTR_CSRF_ISSUED, token);
        ResponseCookie cookie = ResponseCookie.from(CSRF_COOKIE, token)
                .httpOnly(false)
                .secure(isSecure(request, properties))
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofDays(30))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return token;
    }

    public static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
