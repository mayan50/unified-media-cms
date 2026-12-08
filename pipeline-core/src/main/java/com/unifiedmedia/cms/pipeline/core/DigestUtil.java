package com.unifiedmedia.cms.pipeline.core;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;

/** 完整原文件字节 SHA-256。采样不能证明相同内容，路径不能证明相同作品。 */
public final class DigestUtil {
    private DigestUtil() {}

    /** Same raw-byte identity for a Reader's already bounded, actually consumed bytes. */
    public static String computeBytesHash(byte[] bytes) {
        Objects.requireNonNull(bytes, "内容字节不能为空");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("内容身份算法不可用");
        }
    }

    /** 不可读或读取期间变化时无有效指纹；调用方不得用 null 进行复用。 */
    public static String computeContentHash(Path path) {
        if (path == null) return null;
        try {
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class);
            if (!before.isRegularFile()) return null;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bytes = 0;
            try (InputStream input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                    bytes += read;
                }
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
            if (bytes != before.size() || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) return null;
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            // 不泄露用户路径或底层异常；缺少指纹只能禁用复用，不能猜测内容相同。
            return null;
        }
    }
}
