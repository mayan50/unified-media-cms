package com.unifiedmedia.cms.pipeline.core;

/**
 * 源协议枚举 — 统一 source 字符串的协议识别，取代散落各处的 startsWith 判断。
 * <p>
 * 三种协议：
 * <ul>
 *   <li>{@link #VFS} — VFS URI，格式 {providerType}://{nodeId}/{path}，如 local://、minio://</li>
 *   <li>{@link #HTTP} — HTTP/HTTPS URL</li>
 *   <li>{@link #SANDBOX} — 操作系统本地绝对路径（沙盒临时文件）</li>
 * </ul>
 */
public enum SourceScheme {
    VFS,
    HTTP,
    SANDBOX;

    /**
     * 从 source 字符串推断协议类型。
     *
     * @param source VfsSaveCommand 的 source 字段
     * @return 协议枚举
     * @throws IllegalArgumentException 无法识别的协议
     */
    public static SourceScheme from(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source 不能为空");
        }
        String lower = source.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")) return HTTP;
        if (lower.contains("://")) return VFS;
        // Unix 绝对路径 或 Windows 盘符
        if (source.startsWith("/") || isWindowsDrive(source)) return SANDBOX;
        throw new IllegalArgumentException("无法识别的 source 协议: " + source);
    }

    private static boolean isWindowsDrive(String s) {
        return s.length() >= 2 && s.charAt(1) == ':' && Character.isLetter(s.charAt(0));
    }
}
