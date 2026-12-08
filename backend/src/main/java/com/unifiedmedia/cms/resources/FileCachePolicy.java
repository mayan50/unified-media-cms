package com.unifiedmedia.cms.resources;

/** 容量约束缓存而不是工作空间；活动引用可临时超限，不谎称运行总量硬上限。 */
public record FileCachePolicy(boolean enabled, long maxBytes, boolean weeklyCleanupEnabled) {
    public static final long DEFAULT_MAX_BYTES = 1024L * 1024 * 1024;
    public static FileCachePolicy defaults() { return new FileCachePolicy(true, DEFAULT_MAX_BYTES, true); }
    public FileCachePolicy {
        if (maxBytes <= 0 || maxBytes > 1024L * DEFAULT_MAX_BYTES)
            throw new IllegalArgumentException("文件缓存容量必须大于零且不超过 1 TiB");
    }
}
