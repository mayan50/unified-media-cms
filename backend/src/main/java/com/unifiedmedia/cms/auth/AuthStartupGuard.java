package com.unifiedmedia.cms.auth;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.Set;

/**
 * 认证安全启动护栏：
 * <ol>
 *   <li>当 {@code cms.auth.enabled=false} 且服务监听非本机环回地址（如 Docker 常见 {@code 0.0.0.0}）时，
 *       启动即失败（Fail-Fast），防止线上误把无登录实例暴露到公网；</li>
 *   <li>若配置了应急环境变量 {@code CMS_AUTH_RESET_2FA_USER}，启动后一次性解除该账号 2FA 并输出明显审计日志。</li>
 * </ol>
 */
@Component
public class AuthStartupGuard {
    private static final Logger log = LoggerFactory.getLogger(AuthStartupGuard.class);
    private static final Set<String> LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "localhost", "::1", "[::1]");

    private final AuthProperties properties;
    private final AuthUserRepository users;
    private final AuthRecoveryCodeRepository recoveryCodes;
    private final String serverAddress;

    public AuthStartupGuard(AuthProperties properties,
                            AuthUserRepository users,
                            AuthRecoveryCodeRepository recoveryCodes,
                            @Value("${server.address:127.0.0.1}") String serverAddress) {
        this.properties = properties;
        this.users = users;
        this.recoveryCodes = recoveryCodes;
        this.serverAddress = serverAddress == null ? "" : serverAddress.trim();
    }

    @PostConstruct
    public void validateBindingSecurity() {
        if (properties.isEnabled()) {
            log.info("[AuthSecurity] 登录认证已启用（CMS_AUTH_ENABLED=true）");
            return;
        }
        String addr = serverAddress.toLowerCase(Locale.ROOT);
        boolean isLoopback = !addr.isEmpty() && LOOPBACK_ADDRESSES.contains(addr);
        if (!isLoopback && !properties.isAllowInsecureRemote()) {
            throw new IllegalStateException(
                    "拒绝启动：当前 CMS_AUTH_ENABLED=false 且服务监听非本机环回地址（server.address="
                            + (serverAddress.isEmpty() ? "0.0.0.0" : serverAddress)
                            + "）。线上部署请保持 CMS_AUTH_ENABLED=true；如确需内网无鉴权监听，请显式设置 CMS_AUTH_ALLOW_INSECURE_REMOTE=true。");
        }
        log.warn("[AuthSecurity] 登录认证已关闭（CMS_AUTH_ENABLED=false，监听地址={}），仅限受信任本机/内网环境使用",
                serverAddress.isEmpty() ? "0.0.0.0" : serverAddress);
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void handleEmergencyTwoFactorReset() {
        String target = properties.getReset2faUser();
        if (target.isEmpty()) return;
        users.findByUsernameLower(target.toLowerCase(Locale.ROOT)).ifPresentOrElse(user -> {
            user.setTotpEnabled(false);
            user.setTotpSecretEncrypted(null);
            user.setTotpLastStep(null);
            user.setUpdatedAt(Instant.now());
            users.save(user);
            recoveryCodes.deleteByUserId(user.getId());
            log.warn("[AuthSecurity] EMERGENCY 2FA RESET：已按 CMS_AUTH_RESET_2FA_USER 关闭账号 {} 的两步验证并清除旧恢复码，请完成后立即移除该环境变量！",
                    user.getUsername());
        }, () -> log.warn("[AuthSecurity] CMS_AUTH_RESET_2FA_USER 指定的账号不存在，未执行重置"));
    }
}
