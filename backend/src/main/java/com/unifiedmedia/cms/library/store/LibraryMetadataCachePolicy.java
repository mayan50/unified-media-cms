package com.unifiedmedia.cms.library.store;

/**
 * 资源库可重建副本的系统缓存策略（REQ-LIBRARY-01 2026-11-19）。
 *
 * <p>位置、容量、过期与自动清理均由系统负责；资源库自身不提供缓存设置。
 * 容量约束只作用于可重建副本，正式资料、原书与正文不在统计和清理范围内；
 * 受保护副本计入占用但不计入可释放空间。
 *
 * @param enabled              是否启用系统缓存（关闭只停止自动回收，不删除既有副本）
 * @param maxBytes             可重建副本的目标容量上限（字节）
 * @param retentionDays        未被使用的副本保留天数；小于等于 0 表示不按时间过期
 * @param autoCleanupEnabled   定时清理与保存策略后的即时回收是否执行
 */
public record LibraryMetadataCachePolicy(boolean enabled, long maxBytes, int retentionDays,
                                         boolean autoCleanupEnabled) {

    public static final long DEFAULT_MAX_BYTES = 256L * 1024 * 1024;
    public static final int DEFAULT_RETENTION_DAYS = 30;

    public static LibraryMetadataCachePolicy defaults() {
        return new LibraryMetadataCachePolicy(true, DEFAULT_MAX_BYTES, DEFAULT_RETENTION_DAYS, true);
    }

    public LibraryMetadataCachePolicy {
        if (maxBytes <= 0 || maxBytes > 1024L * 1024 * 1024 * 1024)
            throw new IllegalArgumentException("资源库资料缓存容量必须大于零且不超过 1 TiB");
        if (retentionDays < 0 || retentionDays > 3650)
            throw new IllegalArgumentException("资源库资料缓存保留天数必须在 0 到 3650 之间");
    }

    /**
     * 过期判定边界：最近使用时间早于该值才视为过期（{@code lastUsed < cutoff}）。
     * 不按时间过期（保留天数为 0）时返回 {@link Long#MIN_VALUE}——任何真实的最近使用时间
     * 都不会早于该边界，即没有任何副本因时间过期，只按容量回收。此前误返回
     * {@link Long#MAX_VALUE} 会让全部正常副本满足 {@code lastUsed < cutoff} 而被整批回收。
     */
    public long expiryCutoffMillis(long nowMillis) {
        if (retentionDays <= 0) return Long.MIN_VALUE;
        return nowMillis - retentionDays * 24L * 60 * 60 * 1000;
    }
}
