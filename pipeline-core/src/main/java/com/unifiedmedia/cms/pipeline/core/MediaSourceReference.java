package com.unifiedmedia.cms.pipeline.core;

import java.io.Serializable;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 媒体候选来源引用（PLUGIN-01B.1 收紧）— 只表达"候选从哪里来"，不执行任何访问。
 * <p>
 * <b>解析方式：</b>HTTP(S) 使用标准 {@link java.net.URI} 解析（不再手写正则/截取）：
 * scheme 仅 http/https、host 必须存在、userInfo 必须为空、port 合法、
 * 拒绝控制字符与裸空格。query 允许存在（签名图片 URL）；fragment 策略：<b>拒绝</b>。
 * VFS/Sandbox 引用校验路径安全：拒绝 {@code ..}/{@code .} 段、反斜杠、编码穿越
 * （{@code %2e%2e}）、绝对路径注入、NUL/控制字符、空路径段。
 * <p>
 * <b>展示脱敏：</b>{@code toDisplayString()}/{@code toString()} 固定输出
 * {@code https://host/…} 形态（规范化默认端口、host 小写），绝不输出
 * path/query/fragment/userinfo —— {@code token}、密钥、路径都不会泄漏。
 * <p>
 * <b>规范化去重：</b>{@code normalizedForDedup()} — HTTP：scheme+host 小写、
 * 默认端口去除、<b>保留 query</b>（签名 query 不同的资源不合并）、fragment 已拒绝；
 * VFS/Sandbox：小写 scheme，路径原样（语义不同不合并）。幂等。
 * <p>不可变值对象；异常消息不回显原始 URL。
 */
public final class MediaSourceReference implements Serializable {

    /** 引用字符串最大长度。 */
    public static final int MAX_LENGTH = 2048;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");
    private static final Pattern VFS_SHAPE = Pattern.compile("^vfs://[a-z0-9-]{1,32}/[^/]+/\\S{1,1900}$");
    private static final Pattern SANDBOX_SHAPE = Pattern.compile("^sandbox://[A-Za-z0-9_-]{1,64}/\\S{1,1900}$");

    /** 引用 scheme（封闭集合，PLUGIN-01C 下载器据此分发）。 */
    public enum Scheme { HTTPS, HTTP, VFS, SANDBOX }

    private final Scheme scheme;
    private final String reference;

    private MediaSourceReference(Scheme scheme, String reference) {
        this.scheme = scheme;
        this.reference = reference;
    }

    /** 解析并校验引用字符串，非法即抛异常（消息不回显原文）。 */
    public static MediaSourceReference parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("来源引用不能为 null 或空白");
        }
        if (raw.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("来源引用超长（>" + MAX_LENGTH + "）");
        }
        if (CONTROL_CHARS.matcher(raw).find()) {
            throw new IllegalArgumentException("来源引用含控制字符");
        }
        if (raw.contains(" ")) {
            throw new IllegalArgumentException("来源引用含裸空格（应使用百分号编码）");
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return parseHttp(raw, lower.startsWith("https://") ? Scheme.HTTPS : Scheme.HTTP);
        }
        if (lower.startsWith("vfs://")) {
            if (!VFS_SHAPE.matcher(raw).matches()) {
                throw new IllegalArgumentException("VFS 引用畸形：必须形如 vfs://<providerType>/<storageNodeId>/<path>");
            }
            validateVfsStorageNodeId(raw);
            validateVfsPath(raw, "vfs://".length());
            return new MediaSourceReference(Scheme.VFS, raw);
        }
        if (lower.startsWith("sandbox://")) {
            if (!SANDBOX_SHAPE.matcher(raw).matches()) {
                throw new IllegalArgumentException("沙盒引用畸形：必须形如 sandbox://<taskScope>/<relativePath>");
            }
            validateSandboxPath(raw);
            return new MediaSourceReference(Scheme.SANDBOX, raw);
        }
        throw new IllegalArgumentException("来源引用 scheme 不受支持（仅 https/http/vfs/sandbox）");
    }

    private static void validateVfsStorageNodeId(String raw) {
        int providerEnd = raw.indexOf('/', "vfs://".length());
        int idEnd = providerEnd < 0 ? -1 : raw.indexOf('/', providerEnd + 1);
        if (providerEnd < 0 || idEnd < 0) {
            throw new IllegalArgumentException("VFS 引用缺少存储节点或路径");
        }
        String rawId = raw.substring(providerEnd + 1, idEnd);
        try {
            UUID id = UUID.fromString(rawId);
            if (!id.toString().equals(rawId.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("VFS storageNodeId 必须是规范 UUID");
        }
    }

    private static MediaSourceReference parseHttp(String raw, Scheme scheme) {
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("URL 引用无法解析（语法非法）");
        }
        String schemeStr = uri.getScheme();
        if (schemeStr == null || (!schemeStr.equalsIgnoreCase("http") && !schemeStr.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("URL scheme 仅允许 http/https");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL 引用缺少 host");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) {
            throw new IllegalArgumentException("URL 引用禁止内嵌用户名密码（userinfo）");
        }
        int port = uri.getPort();
        if (port < -1 || port > 65535) {
            throw new IllegalArgumentException("URL 端口非法");
        }
        if (uri.getFragment() != null) {
            throw new IllegalArgumentException("URL 引用不允许 fragment（请预先剥离 # 片段）");
        }
        // 编码穿越检测（query 中亦不允许 %2e%2e 逃逸出根）
        String eff = (uri.getRawPath() == null ? "" : uri.getRawPath())
                + (uri.getRawQuery() == null ? "" : uri.getRawQuery());
        if (eff.toLowerCase(Locale.ROOT).contains("%2e%2e") || eff.contains("..")) {
            throw new IllegalArgumentException("URL 引用含路径穿越片段");
        }
        return new MediaSourceReference(scheme, raw);
    }

    private static void validateVfsPath(String raw, int prefixLen) {
        // storageNodeId 已由 VFS_SHAPE 校验（UUID 形态）；此处校验路径段
        String path = raw.substring(prefixLen);
        int firstSlash = path.indexOf('/');
        if (firstSlash < 0) return;
        validatePathSegments(path.substring(firstSlash + 1), "VFS");
    }

    private static void validateSandboxPath(String raw) {
        String prefix = "sandbox://";
        String scopeAndPath = raw.substring(prefix.length());
        int firstSlash = scopeAndPath.indexOf('/');
        String path = firstSlash < 0 ? "" : scopeAndPath.substring(firstSlash + 1);
        validatePathSegments(path, "沙盒");
    }

    private static void validatePathSegments(String path, String kind) {
        if (path.isEmpty()) {
            throw new IllegalArgumentException(kind + " 引用路径不能为空");
        }
        if (path.contains("\\") || path.contains("%2e%2e") || path.contains("%2E%2E")
                || path.toLowerCase(Locale.ROOT).contains("%2e%2e")) {
            throw new IllegalArgumentException(kind + " 引用含反斜杠或编码穿越片段");
        }
        String decoded = path.toLowerCase(Locale.ROOT);
        for (String seg : path.split("/")) {
            if (seg.isEmpty() && path.split("/").length > 1) {
                throw new IllegalArgumentException(kind + " 引用含空路径段");
            }
            if (seg.equals("..") || seg.equals(".") || decoded.contains("%2e")) {
                throw new IllegalArgumentException(kind + " 引用含相对路径片段（.. / . / 编码点）");
            }
        }
    }

    public Scheme getScheme() {
        return scheme;
    }

    /** 完整引用（仅限运行时下载器内部使用；禁止写入日志/DTO/前端）。 */
    public String getReference() {
        return reference;
    }

    /**
     * 规范化形态 — 用于多值候选去重：
     * HTTP：scheme+host 小写、默认端口（80/443）去除、保留 query、fragment 已拒绝；
     * VFS/Sandbox：原样（路径语义敏感，不合并不同资源）。幂等。
     */
    public String normalizedForDedup() {
        if (scheme == Scheme.HTTP || scheme == Scheme.HTTPS) {
            try {
                URI uri = new URI(reference);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                int port = uri.getPort();
                boolean defaultPort = (scheme == Scheme.HTTPS && port == 443)
                        || (scheme == Scheme.HTTP && port == 80);
                String portPart = (port == -1 || defaultPort) ? "" : ":" + port;
                String path = uri.getRawPath() == null ? "" : uri.getRawPath();
                String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
                return scheme.name().toLowerCase(Locale.ROOT) + "://" + host + portPart + path + query;
            } catch (URISyntaxException e) {
                // parse() 已保证可解析；防御兜底
                return reference;
            }
        }
        return reference;
    }

    /**
     * 脱敏展示形态：固定 {@code <scheme>://<host>/…}（host 小写、默认端口去除）。
     * 不含 path/query/fragment/userinfo。可安全用于日志与 UI。
     */
    public String toDisplayString() {
        if (scheme == Scheme.HTTP || scheme == Scheme.HTTPS) {
            try {
                URI uri = new URI(reference);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                int port = uri.getPort();
                boolean defaultPort = (scheme == Scheme.HTTPS && port == 443)
                        || (scheme == Scheme.HTTP && port == 80);
                String portPart = (port == -1 || defaultPort) ? "" : ":" + port;
                return scheme.name().toLowerCase(Locale.ROOT) + "://" + host + portPart + "/…";
            } catch (URISyntaxException e) {
                return scheme.name().toLowerCase(Locale.ROOT) + "://…";
            }
        }
        if (scheme == Scheme.VFS) {
            return "vfs://" + reference.substring("vfs://".length(),
                    reference.indexOf('/', "vfs://".length())) + "/…";
        }
        String scopeAndPath = reference.substring("sandbox://".length());
        String scope = scopeAndPath.contains("/")
                ? scopeAndPath.substring(0, scopeAndPath.indexOf('/')) : scopeAndPath;
        return "sandbox://" + scope + "/…";
    }

    /** 等同于 {@link #toDisplayString()} — toString 永不输出完整引用。 */
    @Override
    public String toString() {
        return toDisplayString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MediaSourceReference that)) return false;
        return scheme == that.scheme && reference.equals(that.reference);
    }

    @Override
    public int hashCode() {
        return Objects.hash(scheme, reference);
    }
}
