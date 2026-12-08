package com.unifiedmedia.cms.pipeline.fetch;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 远程资产下载配置（REMOTE-01）— 环境变量唯一入口，启动期 fail closed 校验。
 * <p>
 * 全部值来自环境变量（{@code CMS_REMOTE_FETCH_*}）；非法、负数或荒谬值在
 * Bean 创建时直接抛出 {@link IllegalStateException} —— 应用启动失败，绝不静默降级
 * 为"不限制"。默认值即安全默认值：26MB 上限、10s 连接超时、60s 请求超时、
 * 最多 5 跳重定向、可信主机名单为空（默认拒绝本机/私网目标）。
 */
@Component
public class RemoteFetchProperties {

    private static final Pattern DNS_LABEL = Pattern.compile(
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern IPV4_LITERAL = Pattern.compile("\\d{1,3}(?:\\.\\d{1,3}){3}");

    /** 响应体最大字节数（Content-Length 与实际流均受此限制）。 */
    private final long maxBytes;
    /** TCP 连接超时秒数。 */
    private final int connectTimeoutSeconds;
    /** 单次请求（含读响应）超时秒数。 */
    private final int requestTimeoutSeconds;
    /** 手工重定向最大跳数。 */
    private final int maxRedirects;
    /** 显式可信主机精确名单（大小写规范化；仅精确匹配，不支持通配）。 */
    private final List<String> trustedHosts;

    public RemoteFetchProperties(
            @Value("${cms.remote-fetch.max-bytes:${CMS_REMOTE_FETCH_MAX_BYTES:26214400}}") long maxBytes,
            @Value("${cms.remote-fetch.connect-timeout-seconds:${CMS_REMOTE_FETCH_CONNECT_TIMEOUT_SECONDS:10}}") int connectTimeoutSeconds,
            @Value("${cms.remote-fetch.request-timeout-seconds:${CMS_REMOTE_FETCH_REQUEST_TIMEOUT_SECONDS:60}}") int requestTimeoutSeconds,
            @Value("${cms.remote-fetch.max-redirects:${CMS_REMOTE_FETCH_MAX_REDIRECTS:5}}") int maxRedirects,
            @Value("${cms.remote-fetch.trusted-hosts:${CMS_REMOTE_FETCH_TRUSTED_HOSTS:}}") String trustedHosts) {
        if (maxBytes < 1 || maxBytes > 1_073_741_824L) {
            throw new IllegalStateException("CMS_REMOTE_FETCH_MAX_BYTES 必须在 [1, 1073741824] 内: " + maxBytes);
        }
        if (connectTimeoutSeconds < 1 || connectTimeoutSeconds > 300) {
            throw new IllegalStateException("CMS_REMOTE_FETCH_CONNECT_TIMEOUT_SECONDS 必须在 [1, 300] 内: "
                    + connectTimeoutSeconds);
        }
        if (requestTimeoutSeconds < 1 || requestTimeoutSeconds > 3600) {
            throw new IllegalStateException("CMS_REMOTE_FETCH_REQUEST_TIMEOUT_SECONDS 必须在 [1, 3600] 内: "
                    + requestTimeoutSeconds);
        }
        if (maxRedirects < 0 || maxRedirects > 20) {
            throw new IllegalStateException("CMS_REMOTE_FETCH_MAX_REDIRECTS 必须在 [0, 20] 内: " + maxRedirects);
        }
        this.maxBytes = maxBytes;
        this.connectTimeoutSeconds = connectTimeoutSeconds;
        this.requestTimeoutSeconds = requestTimeoutSeconds;
        this.maxRedirects = maxRedirects;
        this.trustedHosts = parseTrustedHosts(trustedHosts);
    }

    /**
     * 解析可信主机名单：逗号分隔，逐项 trim、小写规范化。
     * 通配符（含 {@code *}）是配置错误 —— 内网放行必须是显式精确主机，模糊匹配
     * 会把整个私网暴露给远程下载，直接启动失败。
     */
    private static List<String> parseTrustedHosts(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new java.util.ArrayList<>();
        for (String item : raw.split(",", -1)) {
            String host = normalizeHost(item);
            if (!isValidExactHost(host)) {
                // 不回显原配置：配置值可能包含控制字符、userinfo 或其他敏感内容。
                throw new IllegalStateException(
                        "CMS_REMOTE_FETCH_TRUSTED_HOSTS 只接受逗号分隔的精确 hostname/IP");
            }
            if (!out.contains(host)) out.add(host);
        }
        return List.copyOf(out);
    }

    private static boolean isValidExactHost(String host) {
        if (host.isEmpty() || host.length() > 253) return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c == 0x7f) return false;
        }
        if (IPV4_LITERAL.matcher(host).matches()) {
            String[] octets = host.split("\\.");
            for (String octet : octets) {
                try {
                    if (Integer.parseInt(octet) > 255) return false;
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            return true;
        }
        if (host.indexOf(':') >= 0) {
            // 含冒号时只允许 IPv6 字面量；不会触发 DNS 查询。
            try {
                return InetAddress.getByName(host).getAddress().length == 16;
            } catch (Exception e) {
                return false;
            }
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (!DNS_LABEL.matcher(label).matches()) return false;
        }
        return true;
    }

    static String normalizeHost(String host) {
        if (host == null) return "";
        String normalized = host.strip().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]") && normalized.length() > 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if (normalized.endsWith(".") && normalized.indexOf(':') < 0) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public long maxBytes() { return maxBytes; }
    public int connectTimeoutSeconds() { return connectTimeoutSeconds; }
    public int requestTimeoutSeconds() { return requestTimeoutSeconds; }
    public int maxRedirects() { return maxRedirects; }
    /** 不可变、已小写规范化的精确可信主机名单（默认空）。 */
    public List<String> trustedHosts() { return trustedHosts; }

    /** 名单中是否包含该主机（大小写不敏感的精确匹配）。 */
    public boolean isTrustedHost(String host) {
        if (host == null || host.isBlank()) return false;
        return trustedHosts.contains(normalizeHost(host));
    }
}
