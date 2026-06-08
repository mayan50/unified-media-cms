package com.unifiedmedia.cms.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.springframework.boot.jackson.JsonComponent;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * VFS URI 自动转 HTTP 代理 URL 的序列化器。
 * <p>
 * 在 Jackson 序列化时，自动将内部 VFS 协议（如 local://nodeId/path）
 * 转换为前端可直接访问的 HTTP 代理 URL（如 /api/vfs/proxy?uri=...）。
 * <p>
 * 使用方式：在 DTO 字段上加 {@code @JsonSerialize(using = VfsUriSerializer.class)}
 * <p>
 * 代理前缀由 {@code app.vfs.proxy-base-url} 配置，生产环境可替换为 CDN 或 Nginx 路径。
 */
@JsonComponent
public class VfsUriSerializer extends StdSerializer<String> {

    /** 代理前缀，由 Spring 注入 VfsUriConverter 时同步设置 */
    private static volatile String proxyBaseUrl = "/api/vfs/proxy?uri=";

    public VfsUriSerializer() {
        super(String.class);
    }

    /**
     * 供 VfsUriConverter 构造时同步设置代理前缀。
     * VfsUriConverter 是 @Component，由 Spring 容器在应用启动时创建，
     * 早于任何 HTTP 请求，因此能保证序列化器使用前 proxyBaseUrl 已就绪。
     */
    public static void setProxyBaseUrl(String url) {
        proxyBaseUrl = url;
    }

    @Override
    public void serialize(String value, JsonGenerator gen, SerializerProvider provider) throws IOException {
        if (value == null || value.isBlank()) {
            gen.writeNull();
            return;
        }

        // 拦截内部 VFS 协议并转换为 HTTP 代理 URL
        // 新数据统一小写 local://，旧数据可能为 LOCAL://，兼容处理
        if (value.toLowerCase().startsWith("local://")) {
            String encodedUri = URLEncoder.encode(value, StandardCharsets.UTF_8);
            gen.writeString(proxyBaseUrl + encodedUri);
        } else {
            // 普通 HTTP 外链或其他值直接放行
            gen.writeString(value);
        }
    }
}
