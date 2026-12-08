package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.resources.FileCachePolicy;
import com.unifiedmedia.cms.resources.FileCacheSettingsService;
import com.unifiedmedia.cms.resources.FileResourceManagement;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.CleanupResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** 只管理已有文件缓存；不触发远端搜索或删除工作空间/最终文件。 */
@RestController
public class FileCacheController {
    private final FileResourceManagement resources;
    private final FileCacheSettingsService settings;
    public FileCacheController(FileResourceManagement resources, FileCacheSettingsService settings) {
        this.resources = resources; this.settings = settings;
    }
    @GetMapping("/api/settings/cache/files") public FileCachePolicy getSettings() { return settings.get(); }
    public record SettingsRequest(Boolean enabled, Long maxBytes, Boolean weeklyCleanupEnabled) {
        public SettingsRequest {
            if (enabled == null || maxBytes == null || weeklyCleanupEnabled == null)
                throw new IllegalArgumentException("文件缓存设置需要完整参数");
        }
        FileCachePolicy policy() { return new FileCachePolicy(enabled, maxBytes, weeklyCleanupEnabled); }
    }
    @PutMapping("/api/settings/cache/files") public FileCachePolicy saveSettings(@RequestBody SettingsRequest request) {
        return settings.save(request.policy());
    }
    public record CacheSummary(long count, long byteSize, long inUse, long pending) {}
    public record CachePage(List<FileResourceManagement.CacheRecord> items, long total, int page, int pageSize, CacheSummary summary) {
        public CachePage { items = List.copyOf(items); }
    }
    @GetMapping("/api/cache/files") public CachePage list(@RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "all") String status, @RequestParam(defaultValue = "recent") String sort) {
        if (page < 1 || pageSize < 1 || pageSize > 100 || search.length() > 255)
            throw new IllegalArgumentException("缓存查询参数不合法");
        String query = search.trim().toLowerCase(Locale.ROOT);
        java.util.function.Predicate<FileResourceManagement.CacheRecord> filter = switch (status) {
            case "all" -> r -> true;
            case "available" -> r -> !r.inUse() && !r.invalidated();
            case "inUse" -> FileResourceManagement.CacheRecord::inUse;
            case "pending" -> FileResourceManagement.CacheRecord::invalidated;
            default -> throw new IllegalArgumentException("缓存状态不合法");
        };
        Comparator<FileResourceManagement.CacheRecord> order = switch (sort) {
            case "recent" -> Comparator.comparingLong(FileResourceManagement.CacheRecord::lastUsedAt).reversed();
            case "oldest" -> Comparator.comparingLong(FileResourceManagement.CacheRecord::lastUsedAt);
            case "name" -> Comparator.comparing(FileResourceManagement.CacheRecord::displayName, String.CASE_INSENSITIVE_ORDER);
            case "size" -> Comparator.comparingLong(FileResourceManagement.CacheRecord::byteSize).reversed();
            default -> throw new IllegalArgumentException("缓存排序不合法");
        };
        var all = resources.cacheRecords();
        CacheSummary summary = new CacheSummary(all.size(), all.stream().mapToLong(FileResourceManagement.CacheRecord::byteSize).sum(),
                all.stream().filter(FileResourceManagement.CacheRecord::inUse).count(),
                all.stream().filter(FileResourceManagement.CacheRecord::invalidated).count());
        var records = all.stream().filter(filter)
                .filter(r -> r.displayName().toLowerCase(Locale.ROOT).contains(query))
                .sorted(order.thenComparing(FileResourceManagement.CacheRecord::id)).toList();
        long start = (long) (page - 1) * pageSize;
        return new CachePage(start >= records.size() ? List.of() : records.subList((int) start,
                (int) Math.min(start + pageSize, records.size())), records.size(), page, pageSize, summary);
    }
    public record ClearRequest(boolean all, Set<UUID> ids) {
        public ClearRequest {
            if (all ? ids != null && !ids.isEmpty() : ids == null || ids.isEmpty() || ids.size() > 500 || ids.contains(null))
                throw new IllegalArgumentException("请选择明确的缓存清理范围");
            ids = ids == null ? Set.of() : Set.copyOf(ids);
        }
    }
    @PostMapping("/api/cache/files/clear") public CleanupResult clear(@RequestBody ClearRequest request) {
        return resources.clearCache(request.all() ? null : request.ids());
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidRequest() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_CACHE_REQUEST", "message", "缓存请求不合法，请检查设置或选择范围"));
    }
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(503).body(Map.of("code", "CACHE_UNAVAILABLE", "message", "缓存服务暂不可用，请检查资源目录或设置"));
    }
}
