package com.unifiedmedia.cms.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class AuthController {

    private final AuthService authService;
    private final AuthProperties properties;

    public AuthController(AuthService authService, AuthProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    public record SetupRequest(String username, String password, String setupToken) {}
    public record LoginRequest(String username, String password, boolean rememberMe) {}
    public record Verify2faRequest(String code, boolean useRecoveryCode) {}
    public record ChangePasswordRequest(String currentPassword, String newPassword) {}
    public record PasswordConfirmRequest(String currentPassword) {}
    public record Enable2faRequest(String code) {}
    public record Disable2faRequest(String currentPassword, String code, boolean useRecoveryCode) {}

    /** 容器 HEALTHCHECK 专用最小存活接口，不返回敏感信息。 */
    @GetMapping("/api/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok");
    }

    @GetMapping("/api/auth/status")
    public Map<String, Object> status(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var res = new LinkedHashMap<String, Object>();
        boolean enabled = authService.isEnabled();
        res.put("authEnabled", enabled);
        if (!enabled) {
            res.put("initialized", true);
            res.put("authenticated", true);
            res.put("requiresTwoFactorPending", false);
            res.put("user", null);
            return res;
        }
        AuthCookies.ensureCsrfCookie(request, response, properties);
        var ctx = currentContext(request);
        boolean initialized = authService.isInitialized();
        String rawPending = AuthCookies.readCookie(request, AuthCookies.PENDING_2FA_COOKIE);
        boolean pendingValid = ctx == null && authService.hasValidPendingChallenge(rawPending);
        if (ctx == null && rawPending != null && !pendingValid) {
            AuthCookies.clearPending2faCookie(request, response, properties);
        }
        res.put("initialized", initialized);
        res.put("authenticated", ctx != null);
        res.put("requiresTwoFactorPending", pendingValid);
        res.put("setupTokenRequired", !initialized && authService.setupTokenRequired(isDirectLoopback(request)));
        res.put("user", ctx == null ? null : authService.toUserView(ctx.user()));
        return res;
    }

    @PostMapping("/api/auth/setup")
    public Map<String, Object> setup(@RequestBody SetupRequest body,
                                     HttpServletRequest request,
                                     HttpServletResponse response) {
        requireAuthEnabled();
        String token = body.setupToken() != null && !body.setupToken().isBlank()
                ? body.setupToken()
                : request.getHeader("X-Setup-Token");
        var issued = authService.setupInitialAdmin(
                body.username(), body.password(),
                request.getHeader("User-Agent"),
                AuthCookies.clientIp(request), isDirectLoopback(request), token);
        AuthCookies.setSessionCookie(request, response, properties, issued.rawToken(), issued.maxAge());
        AuthCookies.ensureCsrfCookie(request, response, properties);
        return Map.of("authenticated", true, "user", issued.user());
    }

    private static boolean isDirectLoopback(HttpServletRequest request) {
        // The forwarded-header filter can rewrite the address and hide headers on its wrapper.
        while (request instanceof HttpServletRequestWrapper wrapper
                && wrapper.getRequest() instanceof HttpServletRequest rawRequest) {
            request = rawRequest;
        }
        return AuthService.isLoopbackIp(request.getRemoteAddr())
                && request.getHeader("Forwarded") == null
                && request.getHeader("X-Forwarded-For") == null
                && request.getHeader("X-Real-IP") == null
                && request.getHeader("X-Forwarded-Host") == null
                && request.getHeader("X-Forwarded-Proto") == null
                && request.getHeader("X-Forwarded-Port") == null
                && request.getHeader("X-Forwarded-Prefix") == null
                && request.getHeader("X-Forwarded-Ssl") == null;
    }

    @PostMapping("/api/auth/login")
    public Map<String, Object> login(@RequestBody LoginRequest body,
                                     HttpServletRequest request,
                                     HttpServletResponse response) {
        requireAuthEnabled();
        response.setHeader("Cache-Control", "no-store");
        var result = authService.login(
                body.username(), body.password(), body.rememberMe(),
                request.getHeader("User-Agent"), AuthCookies.clientIp(request));
        if (result.requiresTwoFactor()) {
            AuthCookies.clearSessionCookie(request, response, properties);
            AuthCookies.setPending2faCookie(request, response, properties, result.pendingChallengeToken());
            return Map.of("authenticated", false, "requiresTwoFactor", true);
        }
        AuthCookies.clearPending2faCookie(request, response, properties);
        AuthCookies.setSessionCookie(request, response, properties, result.session().rawToken(), result.session().maxAge());
        AuthCookies.ensureCsrfCookie(request, response, properties);
        return Map.of("authenticated", true, "requiresTwoFactor", false, "user", result.session().user());
    }

    @PostMapping("/api/auth/verify-2fa")
    public Map<String, Object> verifyTwoFactor(@RequestBody Verify2faRequest body,
                                               HttpServletRequest request,
                                               HttpServletResponse response) {
        requireAuthEnabled();
        response.setHeader("Cache-Control", "no-store");
        String challenge = AuthCookies.readCookie(request, AuthCookies.PENDING_2FA_COOKIE);
        var issued = authService.verifyTwoFactor(
                challenge, body.code(), body.useRecoveryCode(),
                request.getHeader("User-Agent"), AuthCookies.clientIp(request));
        AuthCookies.clearPending2faCookie(request, response, properties);
        AuthCookies.setSessionCookie(request, response, properties, issued.rawToken(), issued.maxAge());
        AuthCookies.ensureCsrfCookie(request, response, properties);
        return Map.of("authenticated", true, "user", issued.user());
    }

    @PostMapping("/api/auth/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        String raw = AuthCookies.readCookie(request, AuthCookies.SESSION_COOKIE);
        if (raw != null) authService.logout(raw);
        AuthCookies.clearSessionCookie(request, response, properties);
        AuthCookies.clearPending2faCookie(request, response, properties);
        return Map.of("ok", true);
    }

    @PostMapping("/api/auth/password")
    public Map<String, Object> changePassword(@RequestBody ChangePasswordRequest body, HttpServletRequest request) {
        var ctx = requireContext(request);
        authService.changePassword(ctx.user().getId(), ctx.session().getId(), body.currentPassword(), body.newPassword());
        return Map.of("ok", true);
    }

    @PostMapping("/api/auth/2fa/setup")
    public AuthService.TotpSetupPayload beginTwoFactorSetup(@RequestBody PasswordConfirmRequest body, HttpServletRequest request) {
        var ctx = requireContext(request);
        return authService.beginTwoFactorSetup(ctx.user().getId(), body.currentPassword());
    }

    @PostMapping("/api/auth/2fa/enable")
    public Map<String, Object> enableTwoFactor(@RequestBody Enable2faRequest body, HttpServletRequest request) {
        var ctx = requireContext(request);
        List<String> codes = authService.confirmTwoFactorEnable(ctx.user().getId(), body.code());
        return Map.of("enabled", true, "recoveryCodes", codes);
    }

    @PostMapping("/api/auth/2fa/disable")
    public Map<String, Object> disableTwoFactor(@RequestBody Disable2faRequest body, HttpServletRequest request) {
        var ctx = requireContext(request);
        authService.disableTwoFactor(ctx.user().getId(), body.currentPassword(), body.code(), body.useRecoveryCode());
        return Map.of("enabled", false);
    }

    @PostMapping("/api/auth/2fa/recovery-codes")
    public Map<String, Object> regenerateRecoveryCodes(@RequestBody PasswordConfirmRequest body, HttpServletRequest request) {
        var ctx = requireContext(request);
        return Map.of("recoveryCodes", authService.regenerateRecoveryCodes(ctx.user().getId(), body.currentPassword()));
    }

    @GetMapping("/api/auth/sessions")
    public List<AuthService.SessionView> listSessions(HttpServletRequest request) {
        var ctx = requireContext(request);
        return authService.listActiveSessions(ctx.user().getId(), ctx.session().getId());
    }

    @DeleteMapping("/api/auth/sessions/{id}")
    public Map<String, Object> revokeSession(@PathVariable UUID id, HttpServletRequest request) {
        var ctx = requireContext(request);
        authService.revokeSession(ctx.user().getId(), id);
        return Map.of("ok", true);
    }

    @PostMapping("/api/auth/sessions/revoke-others")
    public Map<String, Object> revokeOthers(HttpServletRequest request) {
        var ctx = requireContext(request);
        int revoked = authService.revokeOtherSessions(ctx.user().getId(), ctx.session().getId());
        return Map.of("revoked", revoked);
    }

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<Map<String, Object>> handleAuthException(AuthException ex) {
        return ResponseEntity.status(ex.getStatus())
                .body(Map.of("code", "AUTH_ERROR", "message", ex.getMessage()));
    }

    private void requireAuthEnabled() {
        if (!authService.isEnabled()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "当前实例未开启登录认证（CMS_AUTH_ENABLED=false）");
        }
    }

    private static AuthService.AuthenticatedContext currentContext(HttpServletRequest request) {
        Object attr = request.getAttribute(AuthFilter.ATTR_AUTH_CONTEXT);
        return attr instanceof AuthService.AuthenticatedContext ctx ? ctx : null;
    }

    private static AuthService.AuthenticatedContext requireContext(HttpServletRequest request) {
        var ctx = currentContext(request);
        if (ctx == null) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        return ctx;
    }
}
