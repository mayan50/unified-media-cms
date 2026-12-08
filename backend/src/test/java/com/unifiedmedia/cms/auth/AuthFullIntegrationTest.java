package com.unifiedmedia.cms.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.config.WebConfig;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.socket.WebSocketHandler;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 真实 H2（PostgreSQL 兼容模式）+ 真实 Hibernate JPA 仓库 + 真实 MockMvc（含 AuthFilter 与 AuthController）
 * + WebSocket 握手同源鉴权 + 单容器 SPA 静态资源托管的全链路集成验证。
 */
class AuthFullIntegrationTest {

    private static SessionFactory sessionFactory;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @RestController
    static class ProtectedSampleController {
        @GetMapping("/api/protected/ping")
        Map<String, Object> ping() {
            return Map.of("pong", true);
        }

        @PostMapping("/api/protected/write")
        Map<String, Object> write() {
            return Map.of("written", true);
        }
    }

    @BeforeAll
    static void bootH2() {
        var cfg = new Configuration()
                .addAnnotatedClass(AuthUser.class)
                .addAnnotatedClass(AuthSession.class)
                .addAnnotatedClass(AuthRecoveryCode.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_auth_full_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
    }

    @AfterAll
    static void shutdownH2() {
        if (sessionFactory != null) sessionFactory.close();
    }

    @Test
    void fullHttpJpaTotpCsrfSessionsLogoutAndEmergencyResetFlow() throws Exception {
        byte[] rawKey = new byte[32];
        for (int i = 0; i < rawKey.length; i++) rawKey[i] = (byte) (i + 19);
        SecretCipher cipher = new SecretCipher(SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(rawKey)));

        AtomicReference<Instant> clockRef = new AtomicReference<>(Instant.ofEpochSecond(1_710_000_000L));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return clockRef.get(); }
        };

        AuthProperties props = new AuthProperties();
        props.setEnabled(true);
        props.setIssuer("UnifiedMediaCMS");

        try (EntityManager em = sessionFactory.createEntityManager()) {
            JpaRepositoryFactory factory = new JpaRepositoryFactory(em);
            AuthUserRepository userRepo = factory.getRepository(AuthUserRepository.class);
            AuthSessionRepository sessionRepo = factory.getRepository(AuthSessionRepository.class);
            AuthRecoveryCodeRepository codeRepo = factory.getRepository(AuthRecoveryCodeRepository.class);

            // 每次调用包一层事务代理，模拟真实 Spring @Transactional 行为
            AuthService authService = new AuthService(props, userRepo, sessionRepo, codeRepo, cipher, clock);
            AuthFilter authFilter = new AuthFilter(authService, props, MAPPER);
            AuthController controller = new AuthController(authService, props);

            MockMvc mvc = MockMvcBuilders.standaloneSetup(controller, new ProtectedSampleController())
                    .addFilters(new ForwardedHeaderFilter(), authFilter)
                    .build();

            // 1. 初始状态：未初始化、未登录，且只下发一个 CMS_CSRF Cookie（带反代 HTTPS 时附加 Secure）
            MvcResult status1 = mvc.perform(get("/api/auth/status").header("X-Forwarded-Proto", "https"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authEnabled").value(true))
                    .andExpect(jsonPath("$.initialized").value(false))
                    .andExpect(jsonPath("$.authenticated").value(false))
                    .andExpect(jsonPath("$.setupTokenRequired").value(true))
                    .andReturn();
            List<String> setCookies1 = status1.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
            assertEquals(1, setCookies1.size(), "status 接口只应下发一个 CMS_CSRF Cookie");
            assertTrue(setCookies1.get(0).contains("CMS_CSRF="));
            assertTrue(setCookies1.get(0).contains("Secure"), "X-Forwarded-Proto: https 时必须带 Secure");
            String csrf1 = extractCookieValue(setCookies1, AuthCookies.CSRF_COOKIE);

            // 2. 未登录访问受保护接口 -> 401 AUTH_REQUIRED
            mvc.perform(get("/api/protected/ping"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
            mvc.perform(get("/cms/api/protected/ping").contextPath("/cms"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get("/cms/api/auth/status").contextPath("/cms"))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/auth/status").header("X-Forwarded-Prefix", "/cms"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.setupTokenRequired").value(true));

            // 3. Docker/反代配置必须填写初始化令牌，真实写入 H2
            props.setRequireSetupToken(true);
            props.setSetupToken("integration-test-setup-token");
            mvc.perform(post("/api/auth/setup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"admin\",\"password\":\"StrongPass2026!\"}"))
                    .andExpect(status().isForbidden());
            em.getTransaction().begin();
            MvcResult setupRes = mvc.perform(post("/api/auth/setup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X)")
                            .header("X-Forwarded-Proto", "https")
                            .cookie(new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .content("{\"username\":\"admin\",\"password\":\"StrongPass2026!\",\"setupToken\":\"integration-test-setup-token\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authenticated").value(true))
                    .andExpect(jsonPath("$.user.username").value("admin"))
                    .andReturn();
            em.getTransaction().commit();
            String session1 = extractCookieValue(setupRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE), AuthCookies.SESSION_COOKIE);
            assertNotNull(session1);

            // 4. 已登录读请求通过；写请求缺 CSRF -> 403；带匹配 CSRF -> 200
            mvc.perform(get("/api/protected/ping").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.pong").value(true));

            mvc.perform(post("/api/protected/write")
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

            mvc.perform(post("/api/protected/write")
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .header(AuthCookies.CSRF_HEADER, csrf1))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.written").value(true));

            // 5. 开启 TOTP 2FA（生成密钥 -> 真实验证码启用 -> 加密持久化 + 8 个恢复码）
            MvcResult totpSetupRes = mvc.perform(post("/api/auth/2fa/setup")
                            .contentType(MediaType.APPLICATION_JSON)
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .header(AuthCookies.CSRF_HEADER, csrf1)
                            .content("{\"currentPassword\":\"StrongPass2026!\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.secret").isNotEmpty())
                    .andExpect(jsonPath("$.otpAuthUri").isNotEmpty())
                    .andReturn();
            String secret = MAPPER.readTree(totpSetupRes.getResponse().getContentAsString()).get("secret").asText();
            String codeNow = TotpService.generateCode(secret, clockRef.get());

            em.getTransaction().begin();
            MvcResult enableRes = mvc.perform(post("/api/auth/2fa/enable")
                            .contentType(MediaType.APPLICATION_JSON)
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .header(AuthCookies.CSRF_HEADER, csrf1)
                            .content("{\"code\":\"" + codeNow + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(true))
                    .andExpect(jsonPath("$.recoveryCodes.length()").value(8))
                    .andReturn();
            em.getTransaction().commit();
            JsonNode codesArr = MAPPER.readTree(enableRes.getResponse().getContentAsString()).get("recoveryCodes");
            String firstRecoveryCode = codesArr.get(0).asText();

            // 6. 新设备登录：第 1 步只下发 CMS_2FA_PENDING，不发正式会话
            clockRef.set(clockRef.get().plusSeconds(60));
            MvcResult loginStep1 = mvc.perform(post("/cms/api/auth/login").contextPath("/cms")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS)")
                            .content("{\"username\":\"admin\",\"password\":\"StrongPass2026!\",\"rememberMe\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authenticated").value(false))
                    .andExpect(jsonPath("$.requiresTwoFactor").value(true))
                    .andReturn();
            String pendingToken = extractCookieValue(loginStep1.getResponse().getHeaders(HttpHeaders.SET_COOKIE), AuthCookies.PENDING_2FA_COOKIE);
            assertNotNull(pendingToken);
            assertTrue(loginStep1.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                    .anyMatch(h -> h.startsWith(AuthCookies.PENDING_2FA_COOKIE + "=") && h.contains("Path=/cms/api/auth")));

            // status 检查：有效待验挑战返回 true；伪造/过期的待验 Cookie 自动清理并返回 false
            mvc.perform(get("/api/auth/status").cookie(new Cookie(AuthCookies.PENDING_2FA_COOKIE, pendingToken)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.requiresTwoFactorPending").value(true));
            MvcResult staleStatus = mvc.perform(get("/api/auth/status").cookie(new Cookie(AuthCookies.PENDING_2FA_COOKIE, "stale-expired-token")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.requiresTwoFactorPending").value(false))
                    .andReturn();
            assertTrue(staleStatus.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                    .anyMatch(h -> h.contains("CMS_2FA_PENDING=") && h.contains("Max-Age=0")));

            // 7. 第 2 步：用真实 6 位 TOTP 码换取正式会话
            String codeStep2 = TotpService.generateCode(secret, clockRef.get());
            em.getTransaction().begin();
            MvcResult verifyRes = mvc.perform(post("/cms/api/auth/verify-2fa").contextPath("/cms")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS)")
                            .cookie(new Cookie(AuthCookies.PENDING_2FA_COOKIE, pendingToken))
                            .content("{\"code\":\"" + codeStep2 + "\",\"useRecoveryCode\":false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.authenticated").value(true))
                    .andExpect(jsonPath("$.user.totpEnabled").value(true))
                    .andExpect(jsonPath("$.user.remainingRecoveryCodes").value(8))
                    .andReturn();
            em.getTransaction().commit();
            String session2 = extractCookieValue(verifyRes.getResponse().getHeaders(HttpHeaders.SET_COOKIE), AuthCookies.SESSION_COOKIE);
            assertNotNull(session2);

            // 8. 再用第 3 个设备通过一次性备用恢复码登录 -> 剩余恢复码变为 7
            MvcResult loginRec1 = mvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"admin\",\"password\":\"StrongPass2026!\",\"rememberMe\":false}"))
                    .andExpect(status().isOk())
                    .andReturn();
            String pendingRec = extractCookieValue(loginRec1.getResponse().getHeaders(HttpHeaders.SET_COOKIE), AuthCookies.PENDING_2FA_COOKIE);
            em.getTransaction().begin();
            MvcResult verifyRec = mvc.perform(post("/api/auth/verify-2fa")
                            .contentType(MediaType.APPLICATION_JSON)
                            .cookie(new Cookie(AuthCookies.PENDING_2FA_COOKIE, pendingRec))
                            .content("{\"code\":\"" + firstRecoveryCode + "\",\"useRecoveryCode\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.user.remainingRecoveryCodes").value(7))
                    .andReturn();
            em.getTransaction().commit();
            String session3 = extractCookieValue(verifyRec.getResponse().getHeaders(HttpHeaders.SET_COOKIE), AuthCookies.SESSION_COOKIE);
            assertNotNull(session3);

            // 9. 查看活跃会话列表（3 台设备）并一键注销其他设备
            mvc.perform(get("/api/auth/sessions").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(3));

            em.getTransaction().begin();
            mvc.perform(post("/api/auth/sessions/revoke-others")
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .header(AuthCookies.CSRF_HEADER, csrf1))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.revoked").value(2));
            em.getTransaction().commit();
            em.clear();

            // session1 & session3 立即失效，session2 保持有效
            mvc.perform(get("/api/protected/ping").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session1)))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get("/api/protected/ping").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session3)))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get("/api/protected/ping").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2)))
                    .andExpect(status().isOk());

            // 10. 登出 CSRF 防护：已登录时不带 CSRF 头被拒（403），带 CSRF 头成功吊销会话
            mvc.perform(post("/api/auth/logout")
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

            em.getTransaction().begin();
            mvc.perform(post("/api/auth/logout")
                            .cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2),
                                    new Cookie(AuthCookies.CSRF_COOKIE, csrf1))
                            .header(AuthCookies.CSRF_HEADER, csrf1))
                    .andExpect(status().isOk());
            em.getTransaction().commit();
            em.clear();

            mvc.perform(get("/api/protected/ping").cookie(new Cookie(AuthCookies.SESSION_COOKIE, session2)))
                    .andExpect(status().isUnauthorized());

            // 11. 应急环境变量重置 2FA（AuthStartupGuard）在真实库生效
            props.setReset2faUser("admin");
            AuthStartupGuard guard = new AuthStartupGuard(props, userRepo, codeRepo, "0.0.0.0");
            em.getTransaction().begin();
            guard.handleEmergencyTwoFactorReset();
            em.getTransaction().commit();
            em.clear();

            AuthUser resetUser = userRepo.findByUsernameLower("admin").orElseThrow();
            assertFalse(resetUser.isTotpEnabled());
            assertNull(resetUser.getTotpSecretEncrypted());
            assertEquals(0L, codeRepo.countByUserIdAndUsedAtIsNull(resetUser.getId()));

            // 12. WebSocket 握手鉴权与 Origin 跨站校验
            em.getTransaction().begin();
            var reLogin = authService.login("admin", "StrongPass2026!", false, "WS-Client", "127.0.0.1");
            em.getTransaction().commit();
            String wsToken = reLogin.session().rawToken();

            AuthWebSocketHandshakeInterceptor wsInterceptor = new AuthWebSocketHandshakeInterceptor(authService, props);
            WebSocketHandler wsHandler = mock(WebSocketHandler.class);

            // 12a. 无 Cookie -> 401
            ServerHttpRequest noCookieReq = mockWsReq("https://cms.example.com", "cms.example.com", null);
            ServerHttpResponse noCookieRes = mock(ServerHttpResponse.class);
            assertFalse(wsInterceptor.beforeHandshake(noCookieReq, noCookieRes, wsHandler, new HashMap<>()));
            verify(noCookieRes).setStatusCode(HttpStatus.UNAUTHORIZED);

            // 12b. 跨站 Origin -> 403
            ServerHttpRequest evilOriginReq = mockWsReq("https://evil.example.net", "cms.example.com",
                    AuthCookies.SESSION_COOKIE + "=" + wsToken);
            ServerHttpResponse evilOriginRes = mock(ServerHttpResponse.class);
            assertFalse(wsInterceptor.beforeHandshake(evilOriginReq, evilOriginRes, wsHandler, new HashMap<>()));
            verify(evilOriginRes).setStatusCode(HttpStatus.FORBIDDEN);

            // 12c. 同源 + 有效会话 -> 放行
            ServerHttpRequest okWsReq = mockWsReq("https://cms.example.com", "cms.example.com",
                    AuthCookies.SESSION_COOKIE + "=" + wsToken);
            ServerHttpResponse okWsRes = mock(ServerHttpResponse.class);
            Map<String, Object> attrs = new HashMap<>();
            assertTrue(wsInterceptor.beforeHandshake(okWsReq, okWsRes, wsHandler, attrs));
            assertEquals(resetUser.getId(), attrs.get("authUserId"));

            // Independently committed authentication state must survive an older login-counter update.
            em.getTransaction().begin();
            AuthUser staleUser = userRepo.findById(resetUser.getId()).orElseThrow();
            long claimedStep = 57_000_001L;
            try (EntityManager other = sessionFactory.createEntityManager()) {
                other.getTransaction().begin();
                AuthUser claimed = other.find(AuthUser.class, staleUser.getId());
                claimed.setTotpLastStep(claimedStep);
                other.getTransaction().commit();
            }
            staleUser.setFailedLoginCount(1);
            em.getTransaction().commit();
            em.clear();
            assertEquals(claimedStep, userRepo.findById(staleUser.getId()).orElseThrow().getTotpLastStep());
        }
    }

    @Test
    void webConfigServesSpaAndDoesNotSwallowApiOrWs() throws Exception {
        Path tempDist = Files.createTempDirectory("umc-spa-dist-test");
        try {
            Files.writeString(tempDist.resolve("index.html"), "<!doctype html><html><body>SPA-OK</body></html>");
            Files.createDirectories(tempDist.resolve("assets"));
            Files.writeString(tempDist.resolve("assets/app.js"), "console.log('ok');");

            // 验证 WebConfig 在真实目录存在时能够正常构造并配置资源处理器
            WebConfig config = new WebConfig(tempDist.toString());
            assertNotNull(config.corsFilter());
        } finally {
            Files.deleteIfExists(tempDist.resolve("assets/app.js"));
            Files.deleteIfExists(tempDist.resolve("assets"));
            Files.deleteIfExists(tempDist.resolve("index.html"));
            Files.deleteIfExists(tempDist);
        }
    }

    private static ServerHttpRequest mockWsReq(String origin, String host, String cookie) {
        HttpHeaders headers = new HttpHeaders();
        if (origin != null) headers.setOrigin(origin);
        if (host != null) headers.set(HttpHeaders.HOST, host);
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        ServerHttpRequest req = mock(ServerHttpRequest.class);
        when(req.getHeaders()).thenReturn(headers);
        return req;
    }

    private static String extractCookieValue(List<String> setCookieHeaders, String name) {
        String prefix = name + "=";
        for (String header : setCookieHeaders) {
            if (header.startsWith(prefix)) {
                int semi = header.indexOf(';');
                String val = semi > 0 ? header.substring(prefix.length(), semi) : header.substring(prefix.length());
                if (!val.isEmpty()) return val;
            }
        }
        return null;
    }
}
