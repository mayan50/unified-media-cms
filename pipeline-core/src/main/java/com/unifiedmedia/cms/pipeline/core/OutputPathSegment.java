package com.unifiedmedia.cms.pipeline.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** A generated path segment, not a restriction on stored metadata length. */
public final class OutputPathSegment {
    public static final int MAX_UTF8_BYTES = 240;
    private OutputPathSegment() {}

    public static String sanitize(String value, String fallback) {
        String safe = value == null ? "" : value.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "-").trim();
        if (safe.isBlank() || safe.equals(".") || safe.equals("..")) safe = fallback;
        return bound(safe);
    }

    /** Truncate by code point/UTF-8 bytes, retaining a stable fingerprint of the full name. */
    public static String bound(String value) {
        return bound(value, MAX_UTF8_BYTES);
    }

    public static String fileName(String base, String extension) {
        if (extension == null || !extension.matches("[a-z0-9]{1,12}"))
            throw new IllegalArgumentException("输出文件扩展名无效");
        return bound(base, MAX_UTF8_BYTES - extension.length() - 1) + "." + extension;
    }

    private static String bound(String value, int budget) {
        if (value.getBytes(StandardCharsets.UTF_8).length <= budget) return value;
        String suffix;
        try {
            suffix = "-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 12);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("路径名称摘要算法不可用");
        }
        int limit = budget - suffix.length();
        StringBuilder prefix = new StringBuilder();
        int bytes = 0;
        for (int offset = 0; offset < value.length();) {
            int cp = value.codePointAt(offset);
            int length = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (bytes + length > limit) break;
            prefix.appendCodePoint(cp);
            bytes += length;
            offset += Character.charCount(cp);
        }
        return prefix + suffix;
    }
}
