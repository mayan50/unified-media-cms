package com.unifiedmedia.cms.auth;

import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretDecryptionException;
import com.unifiedmedia.cms.security.SecretEncryptionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 账号认证、会话生命周期与 TOTP 2FA 核心服务。
 */
@Service
public class AuthService {
    private static final int RECOVERY_CODE_COUNT = 8;
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // 去掉易混淆 0/O/1/I
    private static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
    private static final Duration SETUP_TTL = Duration.ofMinutes(10);
    private static final int MAX_CHALLENGE_ATTEMPTS = 5;
    private static final int IP_WINDOW_MAX_ATTEMPTS = 20;
    private static final Duration IP_WINDOW = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AuthProperties properties;
    private final AuthUserRepository users;
    private final AuthSessionRepository sessions;
    private final AuthRecoveryCodeRepository recoveryCodes;
    private final SecretCipher secretCipher;
    private final AuthWebSocketSessionRegistry wsSessions;
    private final Clock clock;

    private static final class PendingChallenge {
        final UUID userId;
        final boolean rememberMe;
        final Instant expiresAt;
        private final String passwordHash;
        private final String encryptedTotpSecret;
        int attempts;
        boolean consumed;

        PendingChallenge(AuthUser user, boolean rememberMe, Instant expiresAt) {
            this.userId = user.getId();
            this.rememberMe = rememberMe;
            this.expiresAt = expiresAt;
            this.passwordHash = user.getPasswordHash();
            this.encryptedTotpSecret = user.getTotpSecretEncrypted();
        }

        boolean matches(AuthUser user) {
            return user.isTotpEnabled() && Objects.equals(passwordHash, user.getPasswordHash())
                    && Objects.equals(encryptedTotpSecret, user.getTotpSecretEncrypted());
        }
    }
    private record PendingTotpSetup(String base32Secret, Instant expiresAt) {}

    private final Map<String, PendingChallenge> pendingChallenges = new ConcurrentHashMap<>();
    private final Map<UUID, PendingTotpSetup> pendingSetups = new ConcurrentHashMap<>();
    private final Map<String, ArrayDeque<Instant>> ipAttempts = new ConcurrentHashMap<>();

    @Autowired
    public AuthService(AuthProperties properties,
                       AuthUserRepository users,
                       AuthSessionRepository sessions,
                       AuthRecoveryCodeRepository recoveryCodes,
                       SecretCipher secretCipher,
                       AuthWebSocketSessionRegistry wsSessions) {
        this(properties, users, sessions, recoveryCodes, secretCipher, wsSessions, Clock.systemUTC());
    }

    AuthService(AuthProperties properties,
                AuthUserRepository users,
                AuthSessionRepository sessions,
                AuthRecoveryCodeRepository recoveryCodes,
                SecretCipher secretCipher,
                Clock clock) {
        this(properties, users, sessions, recoveryCodes, secretCipher, new AuthWebSocketSessionRegistry(), clock);
    }

    AuthService(AuthProperties properties,
                AuthUserRepository users,
                AuthSessionRepository sessions,
                AuthRecoveryCodeRepository recoveryCodes,
                SecretCipher secretCipher,
                AuthWebSocketSessionRegistry wsSessions,
                Clock clock) {
        this.properties = properties;
        this.users = users;
        this.sessions = sessions;
        this.recoveryCodes = recoveryCodes;
        this.secretCipher = secretCipher;
        this.wsSessions = wsSessions == null ? new AuthWebSocketSessionRegistry() : wsSessions;
        this.clock = clock;
    }

    public record UserView(UUID id, String username, String role, boolean totpEnabled, long remainingRecoveryCodes, Instant createdAt) {}
    public record AuthenticatedContext(AuthUser user, AuthSession session) {}
    public record IssuedSession(String rawToken, AuthSession session, UserView user, Duration maxAge) {}
    public record LoginResult(boolean requiresTwoFactor, IssuedSession session, String pendingChallengeToken) {}
    public record TotpSetupPayload(String secret, String otpAuthUri, String issuer, String accountName) {}
    public record SessionView(UUID id, String userAgent, String ipAddress, boolean rememberMe,
                              Instant createdAt, Instant lastSeenAt, Instant expiresAt, boolean current) {}

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    @Transactional(readOnly = true)
    public boolean isInitialized() {
        return users.count() > 0;
    }

    @Transactional(readOnly = true)
    public UserView toUserView(AuthUser user) {
        long remaining = user.isTotpEnabled() ? recoveryCodes.countByUserIdAndUsedAtIsNull(user.getId()) : 0L;
        return new UserView(user.getId(), user.getUsername(), user.getRole(), user.isTotpEnabled(), remaining, user.getCreatedAt());
    }

    public boolean setupTokenRequired(boolean directLoopback) {
        return properties.isRequireSetupToken() || !properties.getSetupToken().isEmpty() || !directLoopback;
    }

    @Transactional
    public synchronized IssuedSession setupInitialAdmin(String rawUsername, String rawPassword, String userAgent,
                                                        String clientIp, boolean directLoopback, String providedSetupToken) {
        enforceInitialSetupGuard(directLoopback, providedSetupToken);
        if (users.count() > 0) {
            throw new AuthException(HttpStatus.CONFLICT, "管理员账号已初始化，请直接登录");
        }
        String username = validateUsername(rawUsername);
        validateNewPassword(rawPassword);
        Instant now = clock.instant();

        AuthUser user = new AuthUser();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setUsernameLower(username.toLowerCase(Locale.ROOT));
        user.setPasswordHash(PasswordHasher.hashPassword(rawPassword));
        user.setRole("ADMIN");
        user.setTotpEnabled(false);
        user.setFailedLoginCount(0);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException concurrent) {
            throw new AuthException(HttpStatus.CONFLICT, "管理员账号已初始化，请直接登录");
        }

        return createSession(user, true, userAgent, clientIp);
    }

    private void enforceInitialSetupGuard(boolean directLoopback, String providedSetupToken) {
        if (!setupTokenRequired(directLoopback)) return;
        String configuredToken = properties.getSetupToken();
        if (configuredToken.isEmpty()) {
            throw new AuthException(HttpStatus.FORBIDDEN,
                    "当前入口的首次初始化需要令牌，请先在服务端配置 CMS_AUTH_SETUP_TOKEN");
        }
        String supplied = providedSetupToken == null ? "" : providedSetupToken.trim();
        if (!MessageDigest.isEqual(configuredToken.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new AuthException(HttpStatus.FORBIDDEN, "首次初始化令牌无效，请填写服务端配置的 CMS_AUTH_SETUP_TOKEN");
        }
    }

    static boolean isLoopbackIp(String ip) {
        if (ip == null || ip.isBlank()) return false;
        String v = ip.trim().toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(v) || "::1".equals(v) || "0:0:0:0:0:0:0:1".equals(v) || "localhost".equals(v);
    }

    @Transactional(noRollbackFor = AuthException.class)
    public LoginResult login(String rawUsername, String rawPassword, boolean rememberMe, String userAgent, String ip) {
        checkIpRateLimit(ip);
        if (rawUsername == null || rawUsername.isBlank() || rawPassword == null || rawPassword.isEmpty()) {
            recordIpAttempt(ip);
            throw new AuthException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        Instant now = clock.instant();
        String lower = rawUsername.trim().toLowerCase(Locale.ROOT);
        AuthUser user = users.findByUsernameLower(lower).orElse(null);
        if (user == null) {
            // 无论账号是否存在都执行一次等价计算，防止时间侧信道枚举用户名
            PasswordHasher.hashPassword("dummy-timing-guard-value");
            recordIpAttempt(ip);
            throw new AuthException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        if (user.getLockedUntil() != null && now.isBefore(user.getLockedUntil())) {
            long mins = Math.max(1, Duration.between(now, user.getLockedUntil()).toMinutes() + 1);
            throw new AuthException(HttpStatus.TOO_MANY_REQUESTS, "尝试失败次数过多，账号已临时锁定，请约 " + mins + " 分钟后重试");
        }
        if (!PasswordHasher.verifyPassword(rawPassword, user.getPasswordHash())) {
            recordFailedAttempt(user, now);
            recordIpAttempt(ip);
            throw new AuthException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }

        // 密码正确：重置失败计数
        if (user.getFailedLoginCount() > 0 || user.getLockedUntil() != null) {
            user.setFailedLoginCount(0);
            user.setLockedUntil(null);
            user.setUpdatedAt(now);
            users.save(user);
        }

        if (user.isTotpEnabled()) {
            cleanupExpiredChallenges(now);
            String rawChallenge = PasswordHasher.generateToken(32);
            pendingChallenges.put(PasswordHasher.sha256Hex(rawChallenge),
                    new PendingChallenge(user, rememberMe, now.plus(CHALLENGE_TTL)));
            return new LoginResult(true, null, rawChallenge);
        }

        return new LoginResult(false, createSession(user, rememberMe, userAgent, ip), null);
    }

    @Transactional(noRollbackFor = AuthException.class)
    public IssuedSession verifyTwoFactor(String rawChallengeToken, String code, boolean useRecoveryCode, String userAgent, String ip) {
        checkIpRateLimit(ip);
        if (rawChallengeToken == null || rawChallengeToken.isBlank()) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "两步验证会话已失效，请重新输入密码登录");
        }
        Instant now = clock.instant();
        String hash = PasswordHasher.sha256Hex(rawChallengeToken);
        PendingChallenge challenge = pendingChallenges.get(hash);
        if (challenge == null) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "两步验证已超时，请重新登录");
        }
        // 针对同一 2FA 挑战串行校验与原子消费，避免并发提交同一挑战或验证码被消费两次
        synchronized (challenge) {
            if (challenge.consumed || now.isAfter(challenge.expiresAt)) {
                pendingChallenges.remove(hash, challenge);
                throw new AuthException(HttpStatus.UNAUTHORIZED, "两步验证已超时，请重新登录");
            }
            if (challenge.attempts >= MAX_CHALLENGE_ATTEMPTS) {
                challenge.consumed = true;
                pendingChallenges.remove(hash, challenge);
                throw new AuthException(HttpStatus.TOO_MANY_REQUESTS, "验证码错误次数过多，请重新输入密码登录");
            }
            AuthUser user = users.findForUpdate(challenge.userId)
                    .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "账号不存在"));
            if (!challenge.matches(user)) {
                challenge.consumed = true;
                pendingChallenges.remove(hash, challenge);
                throw new AuthException(HttpStatus.UNAUTHORIZED, "账号安全设置已变更，请重新登录");
            }

            boolean verified = verifyTotpOrRecovery(user, code, useRecoveryCode, now);
            if (!verified) {
                challenge.attempts++;
                if (challenge.attempts >= MAX_CHALLENGE_ATTEMPTS) {
                    challenge.consumed = true;
                    pendingChallenges.remove(hash, challenge);
                }
                recordIpAttempt(ip);
                throw new AuthException(HttpStatus.UNAUTHORIZED, useRecoveryCode ? "备用恢复码无效或已使用" : "两步验证码错误或已过期");
            }

            challenge.consumed = true;
            pendingChallenges.remove(hash, challenge);
            return createSession(user, challenge.rememberMe, userAgent, ip);
        }
    }

    public boolean hasValidPendingChallenge(String rawChallengeToken) {
        if (rawChallengeToken == null || rawChallengeToken.isBlank()) return false;
        String hash = PasswordHasher.sha256Hex(rawChallengeToken);
        PendingChallenge challenge = pendingChallenges.get(hash);
        if (challenge == null) return false;
        synchronized (challenge) {
            if (challenge.consumed || clock.instant().isAfter(challenge.expiresAt)
                    || challenge.attempts >= MAX_CHALLENGE_ATTEMPTS
                    || users.findById(challenge.userId).filter(challenge::matches).isEmpty()) {
                pendingChallenges.remove(hash, challenge);
                return false;
            }
            return true;
        }
    }

    @Transactional
    public Optional<AuthenticatedContext> resolveSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return Optional.empty();
        Instant now = clock.instant();
        String tokenHash = PasswordHasher.sha256Hex(rawToken);
        AuthSession session = sessions.findByTokenHash(tokenHash).orElse(null);
        if (session == null || session.getRevokedAt() != null || !session.getExpiresAt().isAfter(now)) {
            return Optional.empty();
        }
        AuthUser user = users.findById(session.getUserId()).orElse(null);
        if (user == null) return Optional.empty();

        // 节流条件更新最后活跃时间与滑动过期（每 5 分钟最多写一次库），绝不覆盖已吊销状态
        if (session.getLastSeenAt() == null || Duration.between(session.getLastSeenAt(), now).toMinutes() >= 5) {
            Duration ttl = session.isRememberMe()
                    ? Duration.ofDays(properties.getRememberDays())
                    : Duration.ofHours(properties.getSessionHours());
            Instant nextExpires = now.plus(ttl);
            int touched = sessions.touchIfActive(session.getId(), now, nextExpires);
            if (touched == 0) {
                return Optional.empty();
            }
            session.setLastSeenAt(now);
            session.setExpiresAt(nextExpires);
        }
        return Optional.of(new AuthenticatedContext(user, session));
    }

    @Transactional(readOnly = true)
    public boolean isSessionActive(UUID sessionId) {
        return sessions.existsByIdAndRevokedAtIsNullAndExpiresAtAfter(sessionId, clock.instant());
    }

    @Scheduled(fixedDelay = 5000)
    public void closeExpiredWebSockets() {
        Instant now = clock.instant();
        for (UUID id : wsSessions.dueSessionIds(now)) {
            sessions.findActiveExpiration(id, now).ifPresentOrElse(
                    expiresAt -> wsSessions.updateExpiry(id, expiresAt),
                    () -> wsSessions.closeBySessionId(id));
        }
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        sessions.findByTokenHash(PasswordHasher.sha256Hex(rawToken)).ifPresent(session -> {
            if (session.getRevokedAt() == null) {
                session.setRevokedAt(clock.instant());
                sessions.save(session);
            }
            afterCommit(() -> wsSessions.closeBySessionId(session.getId()));
        });
    }

    @Transactional
    public void changePassword(UUID userId, UUID currentSessionId, String currentPassword, String newPassword) {
        AuthUser user = requireUserForUpdate(userId);
        if (!PasswordHasher.verifyPassword(currentPassword, user.getPasswordHash())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "当前密码不正确");
        }
        validateNewPassword(newPassword);
        if (PasswordHasher.verifyPassword(newPassword, user.getPasswordHash())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "新密码不能与当前密码相同");
        }
        Instant now = clock.instant();
        user.setPasswordHash(PasswordHasher.hashPassword(newPassword));
        user.setUpdatedAt(now);
        users.save(user);
        // 改密后立即吊销其他所有设备的会话并切断既有 WebSocket 连接
        if (currentSessionId == null) {
            sessions.revokeAllSessionsForUser(userId, now);
        } else {
            sessions.revokeOtherSessionsForUser(userId, currentSessionId, now);
        }
        afterCommit(() -> wsSessions.closeByUserExcept(userId, currentSessionId));
    }

    @Transactional(readOnly = true)
    public TotpSetupPayload beginTwoFactorSetup(UUID userId, String currentPassword) {
        AuthUser user = requireUser(userId);
        if (!PasswordHasher.verifyPassword(currentPassword, user.getPasswordHash())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "当前密码不正确");
        }
        if (user.isTotpEnabled()) {
            throw new AuthException(HttpStatus.CONFLICT, "两步验证已开启，如需更换请先关闭");
        }
        String secret = TotpService.generateBase32Secret();
        // 提前检查主密钥加密能力是否可用，避免用户扫码后启用时报错
        encryptTotpSecret(user.getId(), secret);
        pendingSetups.put(user.getId(), new PendingTotpSetup(secret, clock.instant().plus(SETUP_TTL)));
        String uri = TotpService.buildOtpAuthUri(properties.getIssuer(), user.getUsername(), secret);
        return new TotpSetupPayload(secret, uri, properties.getIssuer(), user.getUsername());
    }

    @Transactional
    public List<String> confirmTwoFactorEnable(UUID userId, String code) {
        AuthUser user = requireUserForUpdate(userId);
        if (user.isTotpEnabled()) {
            throw new AuthException(HttpStatus.CONFLICT, "两步验证已开启");
        }
        Instant now = clock.instant();
        PendingTotpSetup pending = pendingSetups.get(userId);
        if (pending == null || now.isAfter(pending.expiresAt())) {
            pendingSetups.remove(userId);
            throw new AuthException(HttpStatus.BAD_REQUEST, "绑定二维码已过期，请重新生成");
        }
        OptionalLong matchedStep = TotpService.verifyCode(pending.base32Secret(), code, now, null);
        if (matchedStep.isEmpty()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "验证码错误，请确认手机时间已自动同步后重试");
        }
        user.setTotpSecretEncrypted(encryptTotpSecret(user.getId(), pending.base32Secret()));
        user.setTotpEnabled(true);
        user.setTotpLastStep(matchedStep.getAsLong());
        user.setUpdatedAt(now);
        users.save(user);
        pendingSetups.remove(userId);
        return replaceRecoveryCodes(user.getId(), now);
    }

    @Transactional
    public void disableTwoFactor(UUID userId, String currentPassword, String code, boolean useRecoveryCode) {
        AuthUser user = requireUserForUpdate(userId);
        if (!user.isTotpEnabled()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "两步验证尚未开启");
        }
        if (!PasswordHasher.verifyPassword(currentPassword, user.getPasswordHash())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "当前密码不正确");
        }
        if (!verifyTotpOrRecovery(user, code, useRecoveryCode, clock.instant())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, useRecoveryCode ? "备用恢复码无效" : "两步验证码错误");
        }
        user.setTotpEnabled(false);
        user.setTotpSecretEncrypted(null);
        user.setTotpLastStep(null);
        user.setUpdatedAt(clock.instant());
        users.save(user);
        recoveryCodes.deleteByUserId(userId);
    }

    @Transactional
    public List<String> regenerateRecoveryCodes(UUID userId, String currentPassword) {
        AuthUser user = requireUser(userId);
        if (!user.isTotpEnabled()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "请先开启两步验证");
        }
        if (!PasswordHasher.verifyPassword(currentPassword, user.getPasswordHash())) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "当前密码不正确");
        }
        return replaceRecoveryCodes(userId, clock.instant());
    }

    @Transactional(readOnly = true)
    public List<SessionView> listActiveSessions(UUID userId, UUID currentSessionId) {
        return sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByLastSeenAtDesc(userId, clock.instant())
                .stream()
                .map(s -> new SessionView(
                        s.getId(), s.getUserAgent(), s.getIpAddress(), s.isRememberMe(),
                        s.getCreatedAt(), s.getLastSeenAt(), s.getExpiresAt(),
                        Objects.equals(s.getId(), currentSessionId)))
                .toList();
    }

    @Transactional
    public void revokeSession(UUID userId, UUID sessionId) {
        sessions.findById(sessionId).ifPresent(session -> {
            if (!Objects.equals(session.getUserId(), userId)) {
                throw new AuthException(HttpStatus.FORBIDDEN, "无权操作该会话");
            }
            if (session.getRevokedAt() == null) {
                session.setRevokedAt(clock.instant());
                sessions.save(session);
            }
            afterCommit(() -> wsSessions.closeBySessionId(sessionId));
        });
    }

    @Transactional
    public int revokeOtherSessions(UUID userId, UUID currentSessionId) {
        Instant now = clock.instant();
        int revoked = currentSessionId == null
                ? sessions.revokeAllSessionsForUser(userId, now)
                : sessions.revokeOtherSessionsForUser(userId, currentSessionId, now);
        afterCommit(() -> wsSessions.closeByUserExcept(userId, currentSessionId));
        return revoked;
    }

    private void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private IssuedSession createSession(AuthUser user, boolean rememberMe, String userAgent, String ip) {
        Instant now = clock.instant();
        Duration ttl = rememberMe
                ? Duration.ofDays(properties.getRememberDays())
                : Duration.ofHours(properties.getSessionHours());
        String rawToken = PasswordHasher.generateToken(32);

        AuthSession session = new AuthSession();
        session.setId(UUID.randomUUID());
        session.setUserId(user.getId());
        session.setTokenHash(PasswordHasher.sha256Hex(rawToken));
        session.setUserAgent(truncate(userAgent, 512));
        session.setIpAddress(truncate(ip, 128));
        session.setRememberMe(rememberMe);
        session.setCreatedAt(now);
        session.setLastSeenAt(now);
        session.setExpiresAt(now.plus(ttl));
        sessions.save(session);

        return new IssuedSession(rawToken, session, toUserView(user), ttl);
    }

    private boolean verifyTotpOrRecovery(AuthUser user, String code, boolean useRecoveryCode, Instant now) {
        if (code == null || code.isBlank()) return false;
        if (useRecoveryCode) {
            String normalized = code.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "");
            if (normalized.length() != 8) return false;
            List<AuthRecoveryCode> active = recoveryCodes.findByUserIdAndUsedAtIsNull(user.getId());
            for (AuthRecoveryCode rc : active) {
                if (PasswordHasher.verifyPassword(normalized, rc.getCodeHash())) {
                    // 原子单次消费：仅第一个并发请求能成功将 usedAt 从 NULL 改为 now
                    return recoveryCodes.claimUnusedCode(rc.getId(), now) == 1;
                }
            }
            return false;
        }
        String secret = decryptTotpSecret(user.getId(), user.getTotpSecretEncrypted());
        OptionalLong matchedStep = TotpService.verifyCode(secret, code, now, user.getTotpLastStep());
        if (matchedStep.isPresent()) {
            // 原子单次推进步长：同一 30 秒窗口内并发重放只有一个请求能返回 1
            if (users.claimTotpStep(user.getId(), matchedStep.getAsLong(), now) == 1) {
                user.setTotpLastStep(matchedStep.getAsLong());
                return true;
            }
        }
        return false;
    }

    private List<String> replaceRecoveryCodes(UUID userId, Instant now) {
        recoveryCodes.deleteByUserId(userId);
        List<String> plaintext = new ArrayList<>(RECOVERY_CODE_COUNT);
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            String raw = generateRecoveryCode();
            plaintext.add(raw.substring(0, 4) + "-" + raw.substring(4));
            AuthRecoveryCode entity = new AuthRecoveryCode();
            entity.setId(UUID.randomUUID());
            entity.setUserId(userId);
            entity.setCodeHash(PasswordHasher.hashPassword(raw));
            entity.setCreatedAt(now);
            recoveryCodes.save(entity);
        }
        return List.copyOf(plaintext);
    }

    private static String generateRecoveryCode() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            sb.append(RECOVERY_ALPHABET.charAt(RANDOM.nextInt(RECOVERY_ALPHABET.length())));
        }
        return sb.toString();
    }

    private String encryptTotpSecret(UUID userId, String base32Secret) {
        byte[] plaintext = base32Secret.getBytes(StandardCharsets.UTF_8);
        try {
            EncryptedSecret enc = secretCipher.encrypt(plaintext, aadFor(userId));
            return "v" + enc.getKeyVersion() + ":"
                    + Base64.getEncoder().encodeToString(enc.getNonce()) + ":"
                    + Base64.getEncoder().encodeToString(enc.getCiphertext());
        } catch (SecretEncryptionException e) {
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE,
                    "系统主密钥未就绪，无法加密保存两步验证密钥；请先配置 CMS_SECRET_MASTER_KEY 或 master.key");
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private String decryptTotpSecret(UUID userId, String envelope) {
        if (envelope == null || envelope.isBlank()) {
            throw new AuthException(HttpStatus.INTERNAL_SERVER_ERROR, "两步验证密钥缺失");
        }
        String[] parts = envelope.split(":");
        if (parts.length != 3 || !parts[0].startsWith("v")) {
            throw new AuthException(HttpStatus.INTERNAL_SERVER_ERROR, "两步验证密钥格式异常");
        }
        byte[] decrypted = null;
        try {
            int version = Integer.parseInt(parts[0].substring(1));
            byte[] nonce = Base64.getDecoder().decode(parts[1]);
            byte[] ciphertext = Base64.getDecoder().decode(parts[2]);
            decrypted = secretCipher.decrypt(
                    new EncryptedSecret(EncryptedSecret.ALGORITHM_AES_256_GCM, version, nonce, ciphertext),
                    aadFor(userId));
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | SecretDecryptionException e) {
            throw new AuthException(HttpStatus.SERVICE_UNAVAILABLE,
                    "无法解密两步验证密钥，请检查系统主密钥配置（或使用 CMS_AUTH_RESET_2FA_USER 应急重置）");
        } finally {
            if (decrypted != null) Arrays.fill(decrypted, (byte) 0);
        }
    }

    private static byte[] aadFor(UUID userId) {
        return ("auth-totp:" + userId).getBytes(StandardCharsets.UTF_8);
    }

    private AuthUser requireUser(UUID userId) {
        return users.findById(userId)
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "登录状态无效"));
    }

    private AuthUser requireUserForUpdate(UUID userId) {
        return users.findForUpdate(userId)
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "登录状态无效"));
    }

    private void recordFailedAttempt(AuthUser user, Instant now) {
        int count = user.getFailedLoginCount() + 1;
        user.setFailedLoginCount(count);
        if (count >= properties.getMaxFailedAttempts()) {
            user.setLockedUntil(now.plus(Duration.ofMinutes(properties.getLockoutMinutes())));
            user.setFailedLoginCount(0);
        }
        user.setUpdatedAt(now);
        users.save(user);
    }

    private void checkIpRateLimit(String ip) {
        String key = ip == null || ip.isBlank() ? "unknown" : ip;
        Instant cutoff = clock.instant().minus(IP_WINDOW);
        ArrayDeque<Instant> q = ipAttempts.get(key);
        if (q == null) return;
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) q.removeFirst();
            if (q.size() >= IP_WINDOW_MAX_ATTEMPTS) {
                throw new AuthException(HttpStatus.TOO_MANY_REQUESTS, "当前来源尝试过于频繁，请稍后再试");
            }
        }
    }

    private void recordIpAttempt(String ip) {
        String key = ip == null || ip.isBlank() ? "unknown" : ip;
        if (ipAttempts.size() > 2048) ipAttempts.clear();
        ArrayDeque<Instant> q = ipAttempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        Instant now = clock.instant();
        Instant cutoff = now.minus(IP_WINDOW);
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) q.removeFirst();
            q.addLast(now);
        }
    }

    private void cleanupExpiredChallenges(Instant now) {
        if (pendingChallenges.size() > 256) {
            pendingChallenges.entrySet().removeIf(e -> e.getValue().consumed || now.isAfter(e.getValue().expiresAt));
        }
    }

    private String validateUsername(String raw) {
        String u = raw == null ? "" : raw.trim();
        if (!u.matches("[A-Za-z0-9_.-]{3,32}")) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "用户名须为 3–32 位字母、数字或 . _ -");
        }
        return u;
    }

    private void validateNewPassword(String raw) {
        if (raw == null || raw.length() < properties.getMinPasswordLength()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "密码长度至少 " + properties.getMinPasswordLength() + " 位");
        }
        if (raw.length() > 128) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "密码长度不能超过 128 位");
        }
        boolean hasLetter = raw.chars().anyMatch(Character::isLetter);
        boolean hasDigit = raw.chars().anyMatch(Character::isDigit);
        if (!hasLetter || !hasDigit) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "密码须同时包含字母与数字");
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
