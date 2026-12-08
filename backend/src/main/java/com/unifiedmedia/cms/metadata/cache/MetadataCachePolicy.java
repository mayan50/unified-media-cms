package com.unifiedmedia.cms.metadata.cache;

public record MetadataCachePolicy(boolean enabled, long ttlSeconds) {
    public MetadataCachePolicy {
        if (ttlSeconds < 60 || ttlSeconds > 2592000) throw new IllegalArgumentException("缓存时间需为 1 分钟至 30 天");
    }
}
