package com.unifiedmedia.cms.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 认证与两步验证配置（{@code cms.auth.*}）。
 * 默认 {@code enabled=true}（Fail-Closed）；本机开发需显式设置 {@code CMS_AUTH_ENABLED=false}。
 */
@Component
@ConfigurationProperties(prefix = "cms.auth")
public class AuthProperties {
    private boolean enabled = true;
    private boolean allowInsecureRemote = false;
    private String cookieSecure = "auto";
    private int sessionHours = 24;
    private int rememberDays = 30;
    private int minPasswordLength = 10;
    private int maxFailedAttempts = 5;
    private int lockoutMinutes = 15;
    private String allowedOrigins = "";
    private String issuer = "墨卷 Unified Media";
    private String reset2faUser = "";
    private String setupToken = "";
    private boolean requireSetupToken = false;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public boolean isAllowInsecureRemote() { return allowInsecureRemote; }
    public void setAllowInsecureRemote(boolean allowInsecureRemote) { this.allowInsecureRemote = allowInsecureRemote; }

    public String getCookieSecure() { return cookieSecure; }
    public void setCookieSecure(String cookieSecure) { this.cookieSecure = cookieSecure == null ? "auto" : cookieSecure.trim(); }

    public int getSessionHours() { return Math.max(1, sessionHours); }
    public void setSessionHours(int sessionHours) { this.sessionHours = sessionHours; }

    public int getRememberDays() { return Math.max(1, rememberDays); }
    public void setRememberDays(int rememberDays) { this.rememberDays = rememberDays; }

    public int getMinPasswordLength() { return Math.max(8, minPasswordLength); }
    public void setMinPasswordLength(int minPasswordLength) { this.minPasswordLength = minPasswordLength; }

    public int getMaxFailedAttempts() { return Math.max(3, maxFailedAttempts); }
    public void setMaxFailedAttempts(int maxFailedAttempts) { this.maxFailedAttempts = maxFailedAttempts; }

    public int getLockoutMinutes() { return Math.max(1, lockoutMinutes); }
    public void setLockoutMinutes(int lockoutMinutes) { this.lockoutMinutes = lockoutMinutes; }

    public String getAllowedOrigins() { return allowedOrigins; }
    public void setAllowedOrigins(String allowedOrigins) { this.allowedOrigins = allowedOrigins == null ? "" : allowedOrigins; }

    public List<String> allowedOriginList() {
        if (allowedOrigins == null || allowedOrigins.isBlank()) return List.of();
        return Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public String getIssuer() { return issuer == null || issuer.isBlank() ? "墨卷 Unified Media" : issuer.trim(); }
    public void setIssuer(String issuer) { this.issuer = issuer; }

    public String getReset2faUser() { return reset2faUser == null ? "" : reset2faUser.trim(); }
    public void setReset2faUser(String reset2faUser) { this.reset2faUser = reset2faUser; }

    public String getSetupToken() { return setupToken == null ? "" : setupToken.trim(); }
    public void setSetupToken(String setupToken) { this.setupToken = setupToken; }

    public boolean isRequireSetupToken() { return requireSetupToken; }
    public void setRequireSetupToken(boolean requireSetupToken) { this.requireSetupToken = requireSetupToken; }
}
