package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache.ContentIdentity;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 范围隔离只输出不透明摘要，不保存来源路径、连接配置或凭据材料。 */
public final class SourceFileCacheIdentity {
    private SourceFileCacheIdentity() {}
    public static ContentIdentity forVersion(StorageConnection node, String resource, String revision, String name) {
        if (node.getId() == null || resource == null || revision == null || revision.isBlank())
            throw new IllegalArgumentException("来源文件缺少可靠版本标识");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[]{node.getId().toString(), node.getProviderType(), node.getConnectionConfig(),
                    resource, revision}) {
                byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array()); digest.update(bytes);
            }
            String label = name;
            if (label == null || label.isBlank() || label.equals(".") || label.equals("..")
                    || label.length() > 255 || label.contains("/") || label.contains("\\")
                    || label.chars().anyMatch(c -> c < 32 || c == 127)) label = "远端文件";
            return new ContentIdentity(HexFormat.of().formatHex(digest.digest()), label);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("Required digest unavailable"); }
    }
    public static boolean isStrongEtag(String etag) {
        return etag != null && etag.length() >= 2 && etag.length() <= 4096 && etag.startsWith("\"")
                && etag.endsWith("\"") && etag.substring(1, etag.length() - 1).chars()
                .noneMatch(c -> c < 33 || c == 34 || c == 127);
    }
}
