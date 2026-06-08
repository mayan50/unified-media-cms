package com.unifiedmedia.cms.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * VFS URI → HTTP 代理 URL 转换工具。
 * <p>
 * 供 Map 拼装、Service 层等不走 Jackson 序列化的场景使用。
 * Jackson 序列化场景请用 {@link VfsUriSerializer}。
 * <p>
 * 构造时同步将代理前缀写入 {@link VfsUriSerializer}，
 * 确保序列化器在应用启动后就持有正确的配置值。
 */
@Component
public class VfsUriConverter {

    private final String proxyBaseUrl;

    public VfsUriConverter(@Value("${app.vfs.proxy-base-url:/api/vfs/proxy?uri=}") String proxyBaseUrl) {
        this.proxyBaseUrl = proxyBaseUrl;
        // 同步给 VfsUriSerializer，确保 Jackson 序列化器使用相同的配置
        VfsUriSerializer.setProxyBaseUrl(proxyBaseUrl);
    }

    /**
     * 将 VFS URI 转换为 HTTP 代理 URL。
     * 如果不是 VFS URI（如普通 HTTP 外链），原样返回。
     * 兼容新旧数据：新数据 local://，旧数据可能 LOCAL://
     */
    public String toProxyUrl(String uri) {
        if (uri == null || uri.isBlank()) return uri;
        if (uri.toLowerCase().startsWith("local://")) {
            return proxyBaseUrl + URLEncoder.encode(uri, StandardCharsets.UTF_8);
        }
        return uri;
    }
}
