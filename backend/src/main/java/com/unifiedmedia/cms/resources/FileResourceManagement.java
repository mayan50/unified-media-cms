package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.CleanupResult;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** 模块管理边界。页面、设置和调度不依赖文件系统登记或物理目录实现。 */
public interface FileResourceManagement {
    record CacheRecord(UUID id, String displayName, long byteSize, long lastUsedAt, boolean inUse, boolean invalidated) {}
    List<CacheRecord> cacheRecords();
    CleanupResult clearCache(Set<UUID> selected);
    FileCachePolicy policy();
    CleanupResult configure(FileCachePolicy policy);
    CleanupResult recover(Predicate<UUID> workspaceMayRelease);
    CleanupResult retryCleanup(Predicate<UUID> workspaceMayRelease);
}
