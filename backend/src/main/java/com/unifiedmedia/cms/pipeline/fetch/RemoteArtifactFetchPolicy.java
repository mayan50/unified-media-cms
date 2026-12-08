package com.unifiedmedia.cms.pipeline.fetch;

import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 远程下载 URI / SSRF 策略（REMOTE-01 第四、五节）— 每一跳目标独立校验。
 * <p>
 * 生产 Bean：唯一构造器接收 {@link RemoteFetchProperties}，DNS 使用系统解析器
 * （{@link InetAddress#getAllByName}）；测试可注入固定 resolver。
 * <p>
 * 规则（fail closed）：
 * <ul>
 *   <li>只允许 http/https 绝对地址；host 必须存在；拒绝 userinfo、控制字符、
 *       空白/非法端口；fragment 直接拒绝（不参与请求就不携带）；</li>
 *   <li>主机经 DNS 解析后对<b>全部</b>地址逐一检查 —— 任一地址落入禁止范围即整体拒绝，
 *       绝不"取第一个可用地址继续"；解析失败/为空 fail closed；</li>
 *   <li>默认禁止：0.0.0.0/8、127.0.0.0/8、RFC1918、169.254/16、100.64/10、
 *       multicast、loopback、any-local、IPv6 ::1 / fe80::/10 / fc00::/7、
 *       IPv4-mapped IPv6（解包后按 v4 规则）、及 {@link InetAddress#isSiteLocalAddress} 等
 *       JDK 保留地址判定；</li>
 *   <li>{@code RemoteFetchProperties#trustedHosts()} 精确名单是唯一例外 —— 只有名单中的
 *       hostname/IP 可绕过 private/loopback 拒绝；重定向目标不因来源可信而自动可信，
 *       每一跳重新走完整校验。</li>
 * </ul>
 * <p>
 * 下载建连使用本策略返回的完整已核验地址集合，不在 HTTP 客户端内再次解析。
 * URI 主机名保留用于 Host/SNI/证书校验，每次重定向独立核验且使用新的连接管理器。
 */
@Component
public class RemoteArtifactFetchPolicy {

    private static final RemoteArtifactFetchPolicy.DnsResolver SYSTEM_DNS =
            host -> List.of(InetAddress.getAllByName(host));

    private final RemoteFetchProperties properties;
    private final DnsResolver resolver;

    /** 可注入 DNS 解析器 — 生产用系统 DNS，测试注入固定映射（不依赖真实公网 DNS）。 */
    @FunctionalInterface
    public interface DnsResolver {
        List<InetAddress> resolve(String host) throws Exception;
    }

    /** 生产构造（Spring 唯一候选）：系统 DNS。多构造器场景显式指定，避免歧义。 */
    @org.springframework.beans.factory.annotation.Autowired
    public RemoteArtifactFetchPolicy(RemoteFetchProperties properties) {
        this(properties, SYSTEM_DNS);
    }

    /** 测试构造：注入固定 resolver。 */
    public RemoteArtifactFetchPolicy(RemoteFetchProperties properties, DnsResolver resolver) {
        this.properties = properties;
        this.resolver = resolver;
    }

    /**
     * 校验 URI 并返回规范化后的请求目标（fragment 已确保移除）。
     * 违规抛 {@link RemoteFetchException}（detail 只含 {@code scheme://host[:port]} 脱敏形态）。
     */
    public URI validate(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) {
            throw RemoteFetchException.invalidUri("远程地址为空");
        }
        for (int i = 0; i < rawUri.length(); i++) {
            char c = rawUri.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw RemoteFetchException.invalidUri("远程地址含控制字符");
            }
        }
        URI uri;
        try {
            uri = new URI(rawUri);
        } catch (Exception e) {
            throw RemoteFetchException.invalidUri("远程地址无法解析为 URI");
        }
        if (!uri.isAbsolute()) {
            throw RemoteFetchException.invalidUri("远程地址必须是绝对地址");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw RemoteFetchException.invalidUri("远程地址只允许 http/https");
        }
        if (uri.getUserInfo() != null) {
            throw RemoteFetchException.invalidUri("远程地址不允许携带 userinfo");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw RemoteFetchException.invalidUri("远程地址缺少主机");
        }
        if (uri.getRawFragment() != null) {
            // fragment 不参与 HTTP 请求，但携带它只会制造混淆 —— 直接拒绝（规范化移除亦可，拒绝更严格）
            throw RemoteFetchException.invalidUri("远程地址不允许携带 fragment");
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw RemoteFetchException.invalidUri("远程地址端口非法");
        }
        validateHost(uri.getHost(), uri);
        // fragment 已拒绝；此处再做一次净化（幂等），确保返回的 URI 不含 fragment
        return uri;
    }

    /** 校验重定向 Location —— 同样的完整 URI + 主机/IP 校验（不继承上一跳信任）。 */
    public URI validateRedirect(String baseUri, String location) {
        if (location == null || location.isBlank()) {
            throw new RemoteFetchException(RemoteFetchException.Code.REDIRECT_REJECTED,
                    "重定向缺少 Location");
        }
        URI base = URI.create(baseUri);
        URI resolved;
        try {
            resolved = base.resolve(location);
        } catch (IllegalArgumentException e) {
            throw new RemoteFetchException(RemoteFetchException.Code.REDIRECT_REJECTED,
                    "重定向 Location 无法解析");
        }
        return validate(resolved.toString());
    }

    /**
     * 主机校验：精确可信 hostname/IP 名单放行；
     * 否则解析 DNS 并对全部地址逐一检查。
     */
    /** Only accepts an already URI-validated target; all returned addresses are range-checked. */
    List<InetAddress> verifiedAddresses(URI uri) {return validateHost(uri.getHost(),uri);}

    private List<InetAddress> validateHost(String host, URI uri) {
        String normalized = RemoteFetchProperties.normalizeHost(host);
        boolean trusted = properties.isTrustedHost(normalized);
        if (isIpLiteral(normalized)) {
            // IP 字面量不走 DNS —— 直接按地址检查（IP 字面量不在名单时同样拒绝私网/本机）
            InetAddress literal;
            try {
                literal = InetAddress.getByName(normalized);
            } catch (Exception e) {
                throw new RemoteFetchException(RemoteFetchException.Code.INVALID_URI,
                        "远程地址 IP 非法: " + safeHostPort(uri));
            }
            if (!trusted && isForbidden(literal)) {
                throw RemoteFetchException.forbiddenTarget(
                        "远程目标被禁止（本机/私网/保留地址）: " + safeHostPort(uri));
            }
            return List.of(literal);
        }
        List<InetAddress> addresses;
        try {
            addresses = resolver.resolve(normalized);
        } catch (Exception e) {
            // fail closed：解析失败不继续请求（detail 不含主机名以外信息，也不含原始 URL）
            throw new RemoteFetchException(RemoteFetchException.Code.DNS_FAILURE,
                    "远程主机 DNS 解析失败: " + safeHostPort(uri));
        }
        if (addresses == null || addresses.isEmpty()) {
            throw new RemoteFetchException(RemoteFetchException.Code.DNS_FAILURE,
                    "远程主机 DNS 解析结果为空: " + safeHostPort(uri));
        }
        // 可信 hostname 仍必须在每一跳实际解析；名单只绕过地址范围拒绝，不绕过 DNS 有效性。
        for (InetAddress address : addresses) {
            if(address==null)throw new RemoteFetchException(RemoteFetchException.Code.DNS_FAILURE,"远程主机 DNS 解析含无效地址");
            if (!trusted && isForbidden(address)) {
                throw RemoteFetchException.forbiddenTarget(
                        "远程目标被禁止（本机/私网/保留地址）: " + safeHostPort(uri));
            }
        }
        return List.copyOf(addresses);
    }

    /** IP 字面量（IPv4 点分或含冒号）不做 DNS，直接按地址检查。 */
    private static boolean isIpLiteral(String host) {
        return host.chars().anyMatch(c -> c == ':' ) || host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    /**
     * 地址禁止判定。注意 IPv4-mapped IPv6（::ffff:x.y.z.w）解包后按 v4 规则判定，
     * 否则 {@code ::ffff:127.0.0.1} 会伪装成公网 IPv6。
     */
    static boolean isForbidden(InetAddress address) {
        InetAddress target = unmmap(address);
        if (target.isAnyLocalAddress()) return true;          // 0.0.0.0 / ::
        if (target.isLoopbackAddress()) return true;          // 127/8, ::1
        if (target.isLinkLocalAddress()) return true;         // 169.254/16, fe80::/10
        if (target.isSiteLocalAddress()) return true;         // RFC1918, fec0::/10（JDK 旧站点本地）
        if (target.isMulticastAddress()) return true;         // 224/4, ff00::/8
        byte[] bytes = target.getAddress();
        if (bytes.length == 16) {
            // IPv6 unique-local fc00::/7 —— JDK isSiteLocalAddress 只覆盖 fec0::/10（已废弃），
            // ULA 必须显式检查（首字节 0xfc/0xfd）
            if ((bytes[0] & 0xff) == 0xfc || (bytes[0] & 0xff) == 0xfd) return true;
        }
        if (bytes.length == 4) {
            int o1 = bytes[0] & 0xff, o2 = bytes[1] & 0xff;
            if (o1 == 0) return true;                          // 0.0.0.0/8（any-local 已覆盖，防御性重复）
            if (o1 == 100 && (o2 & 0xc0) == 64) return true;   // 100.64.0.0/10 CGNAT
            if (o1 == 192 && o2 == 0 && (bytes[2] & 0xff) == 0) return true;  // 192.0.0.0/24 IETF 协议分配
            if (o1 == 192 && o2 == 0 && (bytes[2] & 0xff) == 2) return true;  // 192.0.2.0/24 TEST-NET-1
            if (o1 == 192 && o2 == 88 && (bytes[2] & 0xff) == 99) return true; // 192.88.99.0/24 已废弃 6to4
            if (o1 == 198 && (o2 == 18 || o2 == 19)) return true;             // 198.18.0.0/15 基准测试保留
            if (o1 == 198 && o2 == 51 && (bytes[2] & 0xff) == 100) return true; // 198.51.100.0/24 TEST-NET-2
            if (o1 == 203 && o2 == 0 && (bytes[2] & 0xff) == 113) return true;  // 203.0.113.0/24 TEST-NET-3
            if (o1 >= 240) return true;                        // 240.0.0.0/4 保留 + 255.255.255.255 广播
        }
        return false;
    }

    /** IPv4-mapped IPv6 → 对应 IPv4；其余原样。 */
    private static InetAddress unmmap(InetAddress address) {
        if (address.getAddress().length == 16) {
            byte[] b = address.getAddress();
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { mapped = false; break; }
            if (mapped && b[10] == (byte) 0xff && b[11] == (byte) 0xff) {
                try {
                    return InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]});
                } catch (Exception ignored) {
                    // 理论不可达（4 字节地址构造恒成功）；保持原地址继续判定
                }
            }
        }
        return address;
    }

    /** 脱敏 host:port（scheme://host[:port]，无 path/query/userinfo）。 */
    static String safeHostPort(URI uri) {
        int port = uri.getPort();
        boolean defaultPort = ("https".equalsIgnoreCase(uri.getScheme()) && port == 443)
                || ("http".equalsIgnoreCase(uri.getScheme()) && port == 80);
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (port != -1 && !defaultPort ? ":" + port : "") + "/…";
    }
}
