package com.unifiedmedia.cms.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.metadata.cache.MetadataRedisConnection;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import com.unifiedmedia.cms.websocket.WebSocketConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AuthCoreTest {

    private SecretCipher secretCipher;

    @BeforeEach
    void setUpCipher() {
        byte[] rawKey = new byte[32];
        for (int i = 0; i < rawKey.length; i++) rawKey[i] = (byte) (i + 7);
        String b64 = Base64.getEncoder().encodeToString(rawKey);
        secretCipher = new SecretCipher(SecretMasterKeyProvider.fromBase64(b64));
    }

    @Test
    void passwordHasherHashesAndVerifiesSafely() {
        String hash = PasswordHasher.hashPassword("MySecurePass123!");
        assertTrue(hash.startsWith("pbkdf2_sha256$"));
        assertTrue(PasswordHasher.verifyPassword("MySecurePass123!", hash));
        assertFalse(PasswordHasher.verifyPassword("WrongPass123!", hash));
        assertFalse(PasswordHasher.verifyPassword("MySecurePass123!", "corrupted$hash"));
        assertNotEquals(hash, PasswordHasher.hashPassword("MySecurePass123!"));
    }

    @Test
    void totpServiceSupportsDriftAndBlocksReplay() {
        String secret = TotpService.generateBase32Secret();
        Instant t0 = Instant.ofEpochSecond(1_700_000_010L); // step = 56666667
        String code = TotpService.generateCode(secret, t0);
        assertEquals(6, code.length());

        // 当前步长验证通过
        OptionalLong matched = TotpService.verifyCode(secret, code, t0, null);
        assertTrue(matched.isPresent());
        long step = matched.getAsLong();

        // 同一 30 秒步长内重放被拦截
        assertTrue(TotpService.verifyCode(secret, code, t0.plusSeconds(5), step).isEmpty());

        // ±1 步长容差（下一窗口校验前一个步长未用过时允许；若已用过则拒绝）
        assertTrue(TotpService.verifyCode(secret, code, t0.plusSeconds(30), null).isPresent());
        assertTrue(TotpService.verifyCode(secret, code, t0.plusSeconds(30), step).isEmpty());

        // otpauth URI 格式标准
        String uri = TotpService.buildOtpAuthUri("UnifiedMediaCMS", "admin", secret);
        assertTrue(uri.startsWith("otpauth://totp/UnifiedMediaCMS:admin?secret=" + secret));
        assertTrue(uri.contains("algorithm=SHA1&digits=6&period=30"));
    }

    @Test
    void startupGuardBlocksInsecureRemoteBindWhenAuthDisabled() {
        AuthUserRepository users = mock(AuthUserRepository.class);
        AuthRecoveryCodeRepository codes = mock(AuthRecoveryCodeRepository.class);

        AuthProperties disabled = new AuthProperties();
        disabled.setEnabled(false);
        disabled.setAllowInsecureRemote(false);

        // 0.0.0.0 + auth disabled -> 拒绝启动
        AuthStartupGuard unsafe = new AuthStartupGuard(disabled, users, codes, "0.0.0.0");
        assertThrows(IllegalStateException.class, unsafe::validateBindingSecurity);

        // 127.0.0.1 + auth disabled -> 允许本机开发
        AuthStartupGuard loopback = new AuthStartupGuard(disabled, users, codes, "127.0.0.1");
        assertDoesNotThrow(loopback::validateBindingSecurity);

        // 显式开启 allowInsecureRemote -> 放行
        disabled.setAllowInsecureRemote(true);
        AuthStartupGuard allowed = new AuthStartupGuard(disabled, users, codes, "0.0.0.0");
        assertDoesNotThrow(allowed::validateBindingSecurity);

        // auth enabled + 0.0.0.0 -> 生产标准形态放行
        AuthProperties enabled = new AuthProperties();
        enabled.setEnabled(true);
        AuthStartupGuard prod = new AuthStartupGuard(enabled, users, codes, "0.0.0.0");
        assertDoesNotThrow(prod::validateBindingSecurity);
    }

    @Test
    void authServiceEndToEndSetupLockoutTotpAndRecoveryCode() {
        Map<UUID, AuthUser> userStore = new ConcurrentHashMap<>();
        Map<UUID, AuthSession> sessionStore = new ConcurrentHashMap<>();
        Map<UUID, AuthRecoveryCode> codeStore = new ConcurrentHashMap<>();

        AuthUserRepository userRepo = mock(AuthUserRepository.class);
        AuthSessionRepository sessionRepo = mock(AuthSessionRepository.class);
        AuthRecoveryCodeRepository codeRepo = mock(AuthRecoveryCodeRepository.class);

        when(userRepo.count()).thenAnswer(inv -> (long) userStore.size());
        when(userRepo.saveAndFlush(any())).thenAnswer(inv -> {
            AuthUser u = inv.getArgument(0);
            userStore.put(u.getId(), u);
            return u;
        });
        when(userRepo.save(any())).thenAnswer(inv -> {
            AuthUser u = inv.getArgument(0);
            userStore.put(u.getId(), u);
            return u;
        });
        when(userRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(userStore.get(inv.getArgument(0))));
        when(userRepo.findForUpdate(any())).thenAnswer(inv -> Optional.ofNullable(userStore.get(inv.getArgument(0))));
        when(userRepo.findByUsernameLower(any())).thenAnswer(inv -> {
            String lower = inv.getArgument(0);
            return userStore.values().stream().filter(u -> lower.equals(u.getUsernameLower())).findFirst();
        });

        when(userRepo.claimTotpStep(any(), anyLong(), any())).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            long step = inv.getArgument(1);
            Instant now = inv.getArgument(2);
            AuthUser u = userStore.get(uid);
            if (u != null && u.isTotpEnabled() && (u.getTotpLastStep() == null || u.getTotpLastStep() < step)) {
                u.setTotpLastStep(step);
                u.setUpdatedAt(now);
                return 1;
            }
            return 0;
        });

        when(sessionRepo.save(any())).thenAnswer(inv -> {
            AuthSession s = inv.getArgument(0);
            sessionStore.put(s.getId(), s);
            return s;
        });
        when(sessionRepo.touchIfActive(any(), any(), any())).thenAnswer(inv -> {
            UUID sid = inv.getArgument(0);
            Instant now = inv.getArgument(1);
            Instant exp = inv.getArgument(2);
            AuthSession s = sessionStore.get(sid);
            if (s != null && s.getRevokedAt() == null && s.getExpiresAt().isAfter(now)) {
                s.setLastSeenAt(now);
                s.setExpiresAt(exp);
                return 1;
            }
            return 0;
        });
        when(sessionRepo.findByTokenHash(any())).thenAnswer(inv -> {
            String hash = inv.getArgument(0);
            return sessionStore.values().stream().filter(s -> hash.equals(s.getTokenHash())).findFirst();
        });
        when(sessionRepo.revokeOtherSessionsForUser(any(), any(), any())).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            UUID except = inv.getArgument(1);
            Instant now = inv.getArgument(2);
            int count = 0;
            for (AuthSession s : sessionStore.values()) {
                if (uid.equals(s.getUserId()) && s.getRevokedAt() == null && !s.getId().equals(except)) {
                    s.setRevokedAt(now);
                    count++;
                }
            }
            return count;
        });

        when(codeRepo.save(any())).thenAnswer(inv -> {
            AuthRecoveryCode c = inv.getArgument(0);
            codeStore.put(c.getId(), c);
            return c;
        });
        doAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            codeStore.values().removeIf(c -> uid.equals(c.getUserId()));
            return null;
        }).when(codeRepo).deleteByUserId(any());
        when(codeRepo.findByUserIdAndUsedAtIsNull(any())).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            return codeStore.values().stream()
                    .filter(c -> uid.equals(c.getUserId()) && c.getUsedAt() == null)
                    .toList();
        });
        when(codeRepo.countByUserIdAndUsedAtIsNull(any())).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            return codeStore.values().stream()
                    .filter(c -> uid.equals(c.getUserId()) && c.getUsedAt() == null)
                    .count();
        });
        when(codeRepo.claimUnusedCode(any(), any())).thenAnswer(inv -> {
            UUID cid = inv.getArgument(0);
            Instant now = inv.getArgument(1);
            AuthRecoveryCode c = codeStore.get(cid);
            if (c != null && c.getUsedAt() == null) {
                c.setUsedAt(now);
                return 1;
            }
            return 0;
        });

        AuthProperties props = new AuthProperties();
        props.setEnabled(true);
        props.setMaxFailedAttempts(3);
        props.setLockoutMinutes(15);

        AtomicReference<Instant> nowRef = new AtomicReference<>(Instant.ofEpochSecond(1_700_000_000L));
        Clock mutableClock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return nowRef.get(); }
        };

        AuthService service = new AuthService(props, userRepo, sessionRepo, codeRepo, secretCipher, mutableClock);

        // 1. 初始化管理员成功，重复初始化返回 409
        AuthService.IssuedSession init = service.setupInitialAdmin("admin", "AdminPass2026!", "TestUA", "127.0.0.1", true, null);
        assertNotNull(init.rawToken());
        assertEquals("admin", init.user().username());
        AuthException dup = assertThrows(AuthException.class,
                () -> service.setupInitialAdmin("admin2", "AdminPass2026!", "TestUA", "127.0.0.1", true, null));
        assertEquals(HttpStatus.CONFLICT, dup.getStatus());

        // 2. 连续输错 3 次密码触发临时锁定
        for (int i = 0; i < 3; i++) {
            AuthException ex = assertThrows(AuthException.class,
                    () -> service.login("admin", "WrongPass999", false, "UA", "10.0.0.1"));
            assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
        }
        AuthException locked = assertThrows(AuthException.class,
                () -> service.login("admin", "AdminPass2026!", false, "UA", "10.0.0.1"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, locked.getStatus());

        // 锁定期过后恢复登录
        nowRef.set(nowRef.get().plusSeconds(16 * 60));
        AuthService.LoginResult normalLogin = service.login("admin", "AdminPass2026!", true, "UA-2", "10.0.0.1");
        assertFalse(normalLogin.requiresTwoFactor());
        assertNotNull(normalLogin.session());

        // 3. 启用 TOTP 2FA -> 密文加密存库 + 8 个恢复码
        UUID userId = init.user().id();
        AuthService.TotpSetupPayload payload = service.beginTwoFactorSetup(userId, "AdminPass2026!");
        String enableCode = TotpService.generateCode(payload.secret(), nowRef.get());
        List<String> recoveryCodes = service.confirmTwoFactorEnable(userId, enableCode);
        assertEquals(8, recoveryCodes.size());
        AuthUser persisted = userStore.get(userId);
        assertTrue(persisted.isTotpEnabled());
        assertTrue(persisted.getTotpSecretEncrypted().startsWith("v1:"));
        assertFalse(persisted.getTotpSecretEncrypted().contains(payload.secret()));

        // 4. 开启 2FA 后登录必须走第二步
        nowRef.set(nowRef.get().plusSeconds(60));
        AuthService.LoginResult step1 = service.login("admin", "AdminPass2026!", false, "UA-3", "10.0.0.2");
        assertTrue(step1.requiresTwoFactor());
        assertNotNull(step1.pendingChallengeToken());

        String totpCode = TotpService.generateCode(payload.secret(), nowRef.get());
        AuthService.IssuedSession step2 = service.verifyTwoFactor(step1.pendingChallengeToken(), totpCode, false, "UA-3", "10.0.0.2");
        assertNotNull(step2.rawToken());

        // 同一步长内再次登录并重放刚才的 6 位码必须失败
        AuthService.LoginResult replayStep1 = service.login("admin", "AdminPass2026!", false, "UA-4", "10.0.0.2");
        assertThrows(AuthException.class,
                () -> service.verifyTwoFactor(replayStep1.pendingChallengeToken(), totpCode, false, "UA-4", "10.0.0.2"));

        // 使用恢复码成功一次，二次复用同一恢复码必须拒绝
        String oneRecovery = recoveryCodes.get(0);
        AuthService.IssuedSession recovered = service.verifyTwoFactor(replayStep1.pendingChallengeToken(), oneRecovery, true, "UA-4", "10.0.0.2");
        assertNotNull(recovered.rawToken());

        AuthService.LoginResult reuseStep1 = service.login("admin", "AdminPass2026!", false, "UA-5", "10.0.0.2");
        assertThrows(AuthException.class,
                () -> service.verifyTwoFactor(reuseStep1.pendingChallengeToken(), oneRecovery, true, "UA-5", "10.0.0.2"));

        // 5. 修改密码吊销其他会话和已开始的登录，保留当前会话
        var pendingBeforePasswordChange = service.login("admin", "AdminPass2026!", false, "UA-3", "10.0.0.2");
        service.changePassword(userId, step2.session().getId(), "AdminPass2026!", "NewAdminPass2026!");
        assertTrue(service.resolveSession(step2.rawToken()).isPresent());
        assertTrue(service.resolveSession(init.rawToken()).isEmpty());
        assertFalse(service.hasValidPendingChallenge(reuseStep1.pendingChallengeToken()));

        nowRef.set(nowRef.get().plusSeconds(60));
        String nextCode = TotpService.generateCode(payload.secret(), nowRef.get());
        AuthException stalePassword = assertThrows(AuthException.class, () ->
                service.verifyTwoFactor(pendingBeforePasswordChange.pendingChallengeToken(), nextCode, false, "UA-3", "10.0.0.2"));
        assertEquals(HttpStatus.UNAUTHORIZED, stalePassword.getStatus());
        var pending = service.login("admin", "NewAdminPass2026!", false, "UA-3", "10.0.0.2");
        service.disableTwoFactor(userId, "NewAdminPass2026!", nextCode, false);
        AuthException invalidated = assertThrows(AuthException.class, () ->
                service.verifyTwoFactor(pending.pendingChallengeToken(), "", false, "UA-3", "10.0.0.2"));
        assertEquals(HttpStatus.UNAUTHORIZED, invalidated.getStatus());
    }

    @Test
    void authFilterProtectsApiAndEnforcesCsrf() throws Exception {
        AuthService authService = mock(AuthService.class);
        AuthProperties props = new AuthProperties();
        props.setEnabled(true);
        AuthFilter filter = new AuthFilter(authService, props, new ObjectMapper());

        when(authService.isEnabled()).thenReturn(true);
        when(authService.resolveSession("valid-token")).thenReturn(Optional.of(
                new AuthService.AuthenticatedContext(new AuthUser(), new AuthSession())));

        // 1. 未登录访问受保护 API -> 401 AUTH_REQUIRED
        MockHttpServletRequest unauthReq = new MockHttpServletRequest("GET", "/api/libraries");
        MockHttpServletResponse unauthRes = new MockHttpServletResponse();
        FilterChain chain1 = mock(FilterChain.class);
        filter.doFilter(unauthReq, unauthRes, chain1);
        assertEquals(401, unauthRes.getStatus());
        assertTrue(unauthRes.getContentAsString().contains("AUTH_REQUIRED"));
        verifyNoInteractions(chain1);

        // 2. /api/health 无需登录放行
        MockHttpServletRequest healthReq = new MockHttpServletRequest("GET", "/api/health");
        MockHttpServletResponse healthRes = new MockHttpServletResponse();
        FilterChain chain2 = mock(FilterChain.class);
        filter.doFilter(healthReq, healthRes, chain2);
        verify(chain2).doFilter(healthReq, healthRes);

        // 3. 已登录写请求缺少 X-CSRF-Token -> 403 CSRF_INVALID
        MockHttpServletRequest postNoCsrf = new MockHttpServletRequest("POST", "/api/libraries");
        postNoCsrf.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, "valid-token"),
                new Cookie(AuthCookies.CSRF_COOKIE, "csrf-abc"));
        MockHttpServletResponse postNoCsrfRes = new MockHttpServletResponse();
        FilterChain chain3 = mock(FilterChain.class);
        filter.doFilter(postNoCsrf, postNoCsrfRes, chain3);
        assertEquals(403, postNoCsrfRes.getStatus());
        assertTrue(postNoCsrfRes.getContentAsString().contains("CSRF_INVALID"));
        verifyNoInteractions(chain3);

        // 4. 已登录写请求带匹配 X-CSRF-Token -> 放行
        MockHttpServletRequest postOk = new MockHttpServletRequest("POST", "/api/libraries");
        postOk.setCookies(new Cookie(AuthCookies.SESSION_COOKIE, "valid-token"),
                new Cookie(AuthCookies.CSRF_COOKIE, "csrf-abc"));
        postOk.addHeader(AuthCookies.CSRF_HEADER, "csrf-abc");
        MockHttpServletResponse postOkRes = new MockHttpServletResponse();
        FilterChain chain4 = mock(FilterChain.class);
        filter.doFilter(postOk, postOkRes, chain4);
        verify(chain4).doFilter(postOk, postOkRes);

        // 5. 关闭认证时直接放行
        when(authService.isEnabled()).thenReturn(false);
        MockHttpServletRequest disabledReq = new MockHttpServletRequest("POST", "/api/libraries");
        MockHttpServletResponse disabledRes = new MockHttpServletResponse();
        FilterChain chain5 = mock(FilterChain.class);
        filter.doFilter(disabledReq, disabledRes, chain5);
        verify(chain5).doFilter(disabledReq, disabledRes);
    }

    @Test
    void authFilterProtectsContextPrefixDoubleSlashAndMatrixPaths() throws Exception {
        AuthService authService = mock(AuthService.class);
        AuthProperties props = new AuthProperties();
        props.setEnabled(true);
        AuthFilter filter = new AuthFilter(authService, props, new ObjectMapper());
        when(authService.isEnabled()).thenReturn(true);

        // 1. 带 contextPath / 反代 X-Forwarded-Prefix 前缀 (/cms/api/libraries) 不得绕过鉴权
        MockHttpServletRequest prefixedReq = new MockHttpServletRequest("GET", "/cms/api/libraries");
        prefixedReq.setContextPath("/cms");
        MockHttpServletResponse prefixedRes = new MockHttpServletResponse();
        FilterChain chain1 = mock(FilterChain.class);
        filter.doFilter(prefixedReq, prefixedRes, chain1);
        assertEquals(401, prefixedRes.getStatus());
        verifyNoInteractions(chain1);

        // 2. 双斜杠 //api/libraries 不得绕过鉴权
        MockHttpServletRequest doubleSlashReq = new MockHttpServletRequest("GET", "//api/libraries");
        MockHttpServletResponse doubleSlashRes = new MockHttpServletResponse();
        FilterChain chain2 = mock(FilterChain.class);
        filter.doFilter(doubleSlashReq, doubleSlashRes, chain2);
        assertEquals(401, doubleSlashRes.getStatus());
        verifyNoInteractions(chain2);

        // 3. matrix 参数 /api/libraries;jsessionid=abc 仍受保护
        MockHttpServletRequest matrixReq = new MockHttpServletRequest("GET", "/api/libraries;jsessionid=abc");
        MockHttpServletResponse matrixRes = new MockHttpServletResponse();
        FilterChain chain3 = mock(FilterChain.class);
        filter.doFilter(matrixReq, matrixRes, chain3);
        assertEquals(401, matrixRes.getStatus());
        verifyNoInteractions(chain3);

        // 4. 公开状态端点与 MVC 使用相同的应用内路径
        MockHttpServletRequest statusReq = new MockHttpServletRequest("GET", "/cms/api/auth/status");
        statusReq.setContextPath("/cms");
        MockHttpServletResponse statusRes = new MockHttpServletResponse();
        FilterChain chain4 = mock(FilterChain.class);
        filter.doFilter(statusReq, statusRes, chain4);
        verify(chain4).doFilter(statusReq, statusRes);
    }

    @Test
    void initialSetupRequiresLoopbackOrConfiguredSetupTokenAndClosesRevokedWebSockets() throws Exception {
        AuthUserRepository userRepo = mock(AuthUserRepository.class);
        AuthSessionRepository sessionRepo = mock(AuthSessionRepository.class);
        AuthRecoveryCodeRepository codeRepo = mock(AuthRecoveryCodeRepository.class);
        AuthWebSocketSessionRegistry wsRegistry = new AuthWebSocketSessionRegistry();
        AuthProperties props = new AuthProperties();
        props.setEnabled(true);
        AuthService service = new AuthService(props, userRepo, sessionRepo, codeRepo, secretCipher, wsRegistry, Clock.systemUTC());

        // 1. 未配 setupToken 时拒绝非环回 IP 初始化
        AuthException remoteBlocked = assertThrows(AuthException.class,
                () -> service.setupInitialAdmin("admin", "AdminPass2026!", "UA", "203.0.113.10", false, null));
        assertEquals(HttpStatus.FORBIDDEN, remoteBlocked.getStatus());

        // 2. 配置 setupToken 后校验令牌
        props.setSetupToken("one-time-deploy-token-999");
        AuthException badToken = assertThrows(AuthException.class,
                () -> service.setupInitialAdmin("admin", "AdminPass2026!", "UA", "203.0.113.10", false, "wrong-token"));
        assertEquals(HttpStatus.FORBIDDEN, badToken.getStatus());

        // 3. 并发唯一约束冲突转为 409
        when(userRepo.count()).thenReturn(0L);
        when(userRepo.saveAndFlush(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("uq_auth_users_single_admin"));
        AuthException raceConflict = assertThrows(AuthException.class,
                () -> service.setupInitialAdmin("admin", "AdminPass2026!", "UA", "203.0.113.10", false, "one-time-deploy-token-999"));
        assertEquals(HttpStatus.CONFLICT, raceConflict.getStatus());

        // 4. WebSocket 会话登记后，吊销会话或注销其他设备立即主动关闭对应连接
        UUID uid = UUID.randomUUID();
        UUID sid1 = UUID.randomUUID();
        UUID sid2 = UUID.randomUUID();
        org.springframework.web.socket.WebSocketSession ws1 = mock(org.springframework.web.socket.WebSocketSession.class);
        org.springframework.web.socket.WebSocketSession ws2 = mock(org.springframework.web.socket.WebSocketSession.class);
        when(ws1.getAttributes()).thenReturn(Map.of(AuthWebSocketSessionRegistry.ATTR_USER_ID, uid, AuthWebSocketSessionRegistry.ATTR_SESSION_ID, sid1));
        when(ws2.getAttributes()).thenReturn(Map.of(AuthWebSocketSessionRegistry.ATTR_USER_ID, uid, AuthWebSocketSessionRegistry.ATTR_SESSION_ID, sid2));
        when(ws1.isOpen()).thenReturn(true);
        when(ws2.isOpen()).thenReturn(true);
        wsRegistry.register(ws1);
        wsRegistry.register(ws2);

        when(sessionRepo.revokeOtherSessionsForUser(eq(uid), eq(sid1), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.revokeOtherSessions(uid, sid1);
            verify(ws2, never()).close(any());
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(ws2).close(any(org.springframework.web.socket.CloseStatus.class));
        verify(ws1, never()).close(any());
    }

    @Test
    void webSocketRegistrationRequiresAnActiveSession() throws Exception {
        AuthService auth = mock(AuthService.class);
        var registry = new AuthWebSocketSessionRegistry();
        var transport = mock(WebSocketTransportRegistration.class);
        var config = new WebSocketConfig(mock(AuthWebSocketHandshakeInterceptor.class), registry, auth);
        config.configureWebSocketTransport(transport);
        var factory = org.mockito.ArgumentCaptor.forClass(WebSocketHandlerDecoratorFactory.class);
        verify(transport).addDecoratorFactory(factory.capture());
        var applicationHandler = mock(WebSocketHandler.class);
        var handler = factory.getValue().decorate(applicationHandler);
        var session = mock(WebSocketSession.class);
        UUID sessionId = UUID.randomUUID();
        when(session.getAttributes()).thenReturn(Map.of(AuthWebSocketSessionRegistry.ATTR_SESSION_ID, sessionId));
        when(session.isOpen()).thenReturn(true);

        when(auth.isSessionActive(sessionId)).thenReturn(false);
        handler.afterConnectionEstablished(session);
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verifyNoInteractions(applicationHandler);
        assertEquals(0, registry.closeBySessionId(sessionId));

        when(auth.isSessionActive(sessionId)).thenReturn(true);
        handler.afterConnectionEstablished(session);
        verify(applicationHandler).afterConnectionEstablished(session);
        assertEquals(1, registry.closeBySessionId(sessionId));
    }

    @Test
    void webSocketExpiryHonorsCommittedRenewalThenClosesAtNewDeadline() throws Exception {
        var registry = new AuthWebSocketSessionRegistry();
        var sessions = mock(AuthSessionRepository.class);
        Instant originalExpiry = Instant.parse("2026-12-07T03:00:00Z");
        Instant renewedExpiry = originalExpiry.plusSeconds(60);
        var now = new AtomicReference<>(originalExpiry.minusSeconds(1));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var service = new AuthService(new AuthProperties(), mock(AuthUserRepository.class), sessions,
                mock(AuthRecoveryCodeRepository.class), secretCipher, registry, clock);
        UUID sessionId = UUID.randomUUID();
        var socket = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(AuthWebSocketSessionRegistry.ATTR_SESSION_ID, sessionId);
        attributes.put(AuthWebSocketSessionRegistry.ATTR_EXPIRES_AT, originalExpiry);
        when(socket.getAttributes()).thenReturn(attributes);
        when(socket.isOpen()).thenReturn(true);
        registry.register(socket);

        service.closeExpiredWebSockets();
        verifyNoInteractions(sessions);

        now.set(originalExpiry);
        when(sessions.findActiveExpiration(sessionId, originalExpiry)).thenReturn(Optional.of(renewedExpiry));
        service.closeExpiredWebSockets();
        verify(socket, never()).close(any());
        assertEquals(renewedExpiry, attributes.get(AuthWebSocketSessionRegistry.ATTR_EXPIRES_AT));

        now.set(renewedExpiry);
        when(sessions.findActiveExpiration(sessionId, renewedExpiry)).thenReturn(Optional.empty());
        service.closeExpiredWebSockets();
        verify(socket).close(any(CloseStatus.class));
        assertTrue(registry.dueSessionIds(renewedExpiry).isEmpty());
    }

    @Test
    void localMasterKeyInitializerRefusesAutoRotateWhenTotpCiphertextExists() {
        com.unifiedmedia.cms.security.FileSecretMasterKeyProvider fileProvider = mock(com.unifiedmedia.cms.security.FileSecretMasterKeyProvider.class);
        com.unifiedmedia.cms.security.store.ManagedSecretRepository managedRepo = mock(com.unifiedmedia.cms.security.store.ManagedSecretRepository.class);
        AuthUserRepository userRepo = mock(AuthUserRepository.class);
        when(managedRepo.count()).thenReturn(0L);
        when(userRepo.countByTotpSecretEncryptedIsNotNull()).thenReturn(1L);

        var init = new com.unifiedmedia.cms.security.store.LocalMasterKeyInitializer(fileProvider, managedRepo, userRepo);
        init.run(null);
        verify(fileProvider).initializeIfEmpty(false);
    }

    @Test
    void redisConnectionAcceptsOptionalUsernameAndPassword() {
        MetadataRedisConnection conn = new MetadataRedisConnection("127.0.0.1", 6379, 0, 500, "default", "s3cr3t");
        assertTrue(conn.configured());
        assertThrows(IllegalArgumentException.class,
                () -> new MetadataRedisConnection("bad@host", 6379, 0, 500, "", "pw"));
    }
}
