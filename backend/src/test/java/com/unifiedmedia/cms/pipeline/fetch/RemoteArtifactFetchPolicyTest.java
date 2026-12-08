package com.unifiedmedia.cms.pipeline.fetch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RemoteArtifactFetchPolicy 单元测试（REMOTE-01 十.1）。
 * DNS 全部经注入 resolver 固定映射，不依赖真实公网 DNS。
 */
class RemoteArtifactFetchPolicyTest {

    private static final String TOKEN = "secret-token-abcdef";

    private RemoteFetchProperties props;
    private RemoteArtifactFetchPolicy policy;

    /** 默认映射：公网地址 + 一个多地址主机（其中一个是私网）。 */
    @BeforeEach
    void setUp() {
        props = new RemoteFetchProperties(26_214_400L, 10, 60, 5, "");
        policy = new RemoteArtifactFetchPolicy(props, host -> {
            if (host.equals("multi.example.test")) {
                // 一个公网 + 一个私网 —— 任一禁止地址必须整体拒绝
                return List.of(
                        InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34}),
                        InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 5}));
            }
            if (host.equals("v6.example.test")) {
                return List.of(InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946"));
            }
            if (host.equals("mapped.example.test")) {
                // IPv4-mapped IPv6 伪装 loopback —— 必须解包后拒绝
                return List.of(InetAddress.getByName("::ffff:127.0.0.1"));
            }
            if (host.equals("unresolvable.example.test")) {
                throw new UnknownHostException(host);
            }
            return List.of(InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34}));
        });
    }

    private RemoteArtifactFetchPolicy policyWithTrustedHosts(String trusted) {
        return new RemoteArtifactFetchPolicy(
                new RemoteFetchProperties(26_214_400L, 10, 60, 5, trusted),
                host -> List.of(InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 9})));
    }

    // ── 正常公网 ──

    @Test
    @DisplayName("公网 HTTP/HTTPS 放行，返回不含 fragment 的 URI")
    void publicTargetsAllowed() {
        assertThat(policy.validate("https://cdn.example.test/img/cover.png?a=1").getHost())
                .isEqualTo("cdn.example.test");
        assertThat(policy.validate("http://cdn.example.test/").isAbsolute()).isTrue();
        assertThat(policy.validate("https://v6.example.test/").getHost()).isNotNull();
    }

    // ── URI 结构 ──

    @ParameterizedTest
    @ValueSource(strings = {
            "ftp://files.example.test/x",
            "file:///etc/passwd",
            "gopher://x.example.test/",
            "data:text/plain,hello",
            "/relative/path.png",
            "images/cover.png",
            "http://user:pass@public.example.test/img?token=" + TOKEN,
            "https://public.example.test/page#section-token",
            "http://public.example.test:99999/",
            "http://:8080/",
            "https://pub\u0007lic.example.test/",
            ""
    })
    @DisplayName("结构非法 URI 一律 INVALID_URI 且消息不含原 URL")
    void invalidUrisRejected(String raw) {
        assertThatThrownBy(() -> policy.validate(raw))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.INVALID_URI))
                .satisfies(e -> {
                    if (!raw.isBlank()) {
                        assertThat(e.getMessage()).doesNotContain(raw);
                    }
                })
                .hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining("user:pass");
    }

    // ── 禁止 IP 范围（v4 直连字面量与解析结果） ──

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1/cover.png",          // loopback
            "http://127.10.20.30/",                // 127/8 全段
            "http://0.0.0.0/",                     // any-local
            "http://10.1.2.3/img",                 // RFC1918
            "http://172.16.0.9/img",               // RFC1918
            "http://192.168.1.10/cover.png",       // RFC1918
            "http://169.254.169.254/latest/meta-data", // link-local（云元数据端点）
            "http://100.64.0.1/",                  // CGNAT
            "http://192.0.0.1/",                  // IETF 协议分配
            "http://192.88.99.1/",                // 已废弃 6to4
            "http://224.0.0.1/",                   // multicast
            "http://240.0.0.1/",                   // 保留
            "http://255.255.255.255/",             // 广播
            "http://192.0.2.1/",                   // TEST-NET-1
            "http://198.51.100.7/",                // TEST-NET-2
            "http://203.0.113.9/",                 // TEST-NET-3
            "http://198.18.0.5/",                  // 基准测试保留
            "http://[::1]/",                       // IPv6 loopback
            "http://[fe80::1]/",                   // IPv6 link-local
            "http://[fc00::1]/",                   // IPv6 unique-local
            "http://[fd12:3456::1]/",              // IPv6 unique-local
            "http://[::ffff:127.0.0.1]/",          // IPv4-mapped 伪装 loopback
            "http://[::ffff:10.0.0.5]/"            // IPv4-mapped 伪装私网
    })
    @DisplayName("loopback/私网/link-local/CGNAT/multicast/保留段/IPv6 全部 FORBIDDEN_TARGET")
    void forbiddenTargetsRejected(String raw) {
        assertThatThrownBy(() -> policy.validate(raw))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET))
                // 消息只允许 scheme://host[:port]/… 脱敏形态（host 是允许的）；
                // 不允许 path 后缀之外的 URL 细节 —— 这里断言不含 ?、=、user:pass
                .hasMessageNotContaining("?")
                .hasMessageNotContaining("=")
                .hasMessageNotContaining("@");
    }

    @Test
    @DisplayName("多地址主机：任一地址被禁止即整体拒绝（fail closed）")
    void multiAddressHostWithOneForbiddenRejected() {
        assertThatThrownBy(() -> policy.validate("http://multi.example.test/cover.png?token=" + TOKEN))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    @DisplayName("IPv4-mapped IPv6 解析结果伪装 loopback → 拒绝")
    void mappedV6Unwrapped() {
        assertThatThrownBy(() -> policy.validate("http://mapped.example.test/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
    }

    // ── DNS ──

    @Test
    @DisplayName("DNS 解析失败 fail closed（DNS_FAILURE）")
    void dnsFailureFailsClosed() {
        assertThatThrownBy(() -> policy.validate("http://unresolvable.example.test/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.DNS_FAILURE));
    }

    @Test
    @DisplayName("每次校验都解析 DNS（IP 检查基于当次解析，不缓存信任）")
    void dnsQueriedPerValidation() {
        AtomicInteger count = new AtomicInteger();
        RemoteArtifactFetchPolicy counting = new RemoteArtifactFetchPolicy(props, host -> {
            if (host.equals("count.example.test")) {
                count.incrementAndGet();
                return List.of(InetAddress.getByAddress(new byte[]{(byte) 93, 1, 2, 3}));
            }
            return List.of(InetAddress.getByAddress(new byte[]{(byte) 93, 1, 2, 3}));
        });
        counting.validate("http://count.example.test/a");
        counting.validate("http://count.example.test/b");
        assertThat(count.get()).isEqualTo(2);
    }

    // ── trusted hosts 精确语义 ──

    @Test
    @DisplayName("精确 trusted host 放行私网目标")
    void trustedHostBypassesPrivateBlock() {
        RemoteArtifactFetchPolicy trusted = policyWithTrustedHosts("intranet.example.test");
        // 大小写不敏感匹配放行（URI 保留原样大小写）
        assertThat(trusted.validate("http://INTRANET.example.test/cover.png").getHost())
                .isEqualTo("INTRANET.example.test");
        assertThat(trusted.validate("http://intranet.example.test/cover.png").getHost())
                .isEqualTo("intranet.example.test");
    }

    @Test
    @DisplayName("可信 hostname 仍逐次解析 DNS，只绕过私网地址范围限制")
    void trustedHostnameStillResolvesEveryTime() throws Exception {
        AtomicInteger count = new AtomicInteger();
        RemoteFetchProperties trustedProps =
                new RemoteFetchProperties(26_214_400L, 10, 60, 5, "intranet.example.test");
        RemoteArtifactFetchPolicy trusted = new RemoteArtifactFetchPolicy(trustedProps, host -> {
            count.incrementAndGet();
            return List.of(InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 9}));
        });
        trusted.validate("http://intranet.example.test/a");
        trusted.validate("http://intranet.example.test/b");
        assertThat(count).hasValue(2);
    }

    @Test
    @DisplayName("非名单私网仍拒绝；IP 字面量不享受 hostname 名单绕过")
    void untrustedPrivateStillRejected() {
        RemoteArtifactFetchPolicy trusted = policyWithTrustedHosts("intranet.example.test");
        // 其他私网主机（解析为 192.168.x.x 但不在名单）
        assertThatThrownBy(() -> trusted.validate("http://other.example.test/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
        // 名单里的字符串是 hostname，但目标是 IP 字面量 —— 必须仍走 IP 检查
        assertThatThrownBy(() -> trusted.validate("http://192.168.1.9/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
    }

    @Test
    @DisplayName("通配符 trusted hosts 配置启动失败（fail closed）")
    void wildcardTrustedHostConfigRejected() {
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 10, 60, 5, "*.example.test"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("精确");
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 10, 60, 5, "10.0.0.0/8"))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "example.test,,other.test",
            "https://example.test",
            "user@example.test",
            "example.test:8080",
            "bad host.example",
            "bad\n.example",
            "999.1.1.1"
    })
    @DisplayName("trusted hosts 只接受精确 hostname/IP，错误不回显原配置")
    void malformedTrustedHostConfigRejectedWithoutEcho(String raw) {
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 10, 60, 5, raw))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(raw);
    }

    @Test
    @DisplayName("配置边界校验：负数/荒谬值启动失败")
    void propertyBoundsEnforced() {
        assertThatThrownBy(() -> new RemoteFetchProperties(0, 10, 60, 5, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RemoteFetchProperties(2_000_000_000_000L, 10, 60, 5, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 0, 60, 5, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 10, 0, 5, ""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RemoteFetchProperties(26_214_400L, 10, 60, -1, ""))
                .isInstanceOf(IllegalStateException.class);
    }

    // ── 重定向 Location 校验 ──

    @Test
    @DisplayName("相对 Location 解析后重新走完整策略；目标被禁止 → REDIRECT_REJECTED 语义")
    void redirectLocationRevalidated() {
        // 相对 Location 指向私网 → validateRedirect 内部走 validate → FORBIDDEN_TARGET
        assertThatThrownBy(() -> policy.validateRedirect("http://multi.example.test/a", "/secret?token=" + TOKEN))
                .isInstanceOf(RemoteFetchException.class);
        // Location 缺失
        assertThatThrownBy(() -> policy.validateRedirect("http://public.example.test/a", null))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.REDIRECT_REJECTED))
                .hasMessageNotContaining("http://public.example.test/a");
        // Location 非法
        assertThatThrownBy(() -> policy.validateRedirect("http://public.example.test/a", "::::"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.REDIRECT_REJECTED));
    }

    @Test
    @DisplayName("重定向 Location 指向可信主机但目标是另一私网地址 → 不继承信任，拒绝")
    void redirectDoesNotInheritTrust() {
        RemoteArtifactFetchPolicy trusted = policyWithTrustedHosts("trusted.example.test");
        // 来源可信，但 Location 是相对路径 → 相对解析后主机不变（trusted），放行本身合法；
        // 这里验证的是"绝对 Location 指向未信任私网主机"被拒
        assertThatThrownBy(() -> trusted.validateRedirect(
                "http://trusted.example.test/a", "http://other.example.test/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
    }

    // ── 脱敏 ──

    @Test
    @DisplayName("所有异常消息只含 scheme://host[:port]/… 形态，不含 path/query/token")
    void allMessagesRedacted() {
        String url = "http://multi.example.test/a/b/cover.png?user=me&token=" + TOKEN;
        try {
            policy.validate(url);
            throw new AssertionError("应当被拒绝");
        } catch (RemoteFetchException e) {
            String all = e.getMessage() + " " + e.toString();
            assertThat(all).doesNotContain(TOKEN).doesNotContain("user=me").doesNotContain("/a/b");
            assertThat(all).contains("http://multi.example.test/…");
        }
        // toString 不含原 URL
        assertThat(new RemoteFetchException(RemoteFetchException.Code.DOWNLOAD_FAILED, "x").toString())
                .doesNotContain("http");
    }
}
