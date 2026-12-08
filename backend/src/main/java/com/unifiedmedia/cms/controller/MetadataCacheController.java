package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.metadata.cache.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
public class MetadataCacheController {
    private final RedisMetadataLookupCache cache;
    private final MetadataCacheSettingsService settings;
    public MetadataCacheController(RedisMetadataLookupCache cache, MetadataCacheSettingsService settings) { this.cache = cache; this.settings = settings; }
    public record Settings(MetadataCachePolicy policy, String connectionStatus) {}
    @GetMapping("/api/settings/cache/metadata") public Settings get() { return new Settings(settings.get(), cache.status()); }
    public record SettingsRequest(Boolean enabled, Long ttlSeconds) {
        MetadataCachePolicy policy() {
            if (enabled == null || ttlSeconds == null) throw new IllegalArgumentException("缓存设置需要完整参数");
            return new MetadataCachePolicy(enabled, ttlSeconds);
        }
    }
    @org.springframework.beans.factory.annotation.Autowired private com.unifiedmedia.cms.plugin.InternetEvidenceCache internet;
    @GetMapping("/api/settings/cache/internet") public java.util.Map<String,Object> internetSummary(){return internet.summary();}
    @PutMapping("/api/settings/cache/metadata") public Settings save(@RequestBody SettingsRequest value) {
        return new Settings(settings.save(value.policy()), cache.status());
    }
    public record Page(List<RedisMetadataLookupCache.CacheRecord> items, long total, int page, int pageSize, String connectionStatus, List<String> sources) {}
    @GetMapping("/api/cache/metadata") public Page list(@RequestParam(defaultValue="") String search,
            @RequestParam(defaultValue="all") String kind, @RequestParam(defaultValue="") String source,
            @RequestParam(defaultValue="recent") String sort, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int pageSize) {
        if (search.length() > 255 || source.length() > 64 || page < 1 || pageSize < 1 || pageSize > 100
                || !Set.of("all", "search", "detail").contains(kind)) throw new IllegalArgumentException("缓存查询不合法");
        String status = cache.status();
        if (!"available".equals(status)) return new Page(List.of(), 0, page, pageSize, status, List.of());
        Comparator<RedisMetadataLookupCache.CacheRecord> comparator = switch(sort) {
            case "recent" -> Comparator.comparingLong(RedisMetadataLookupCache.CacheRecord::createdAt).reversed();
            case "oldest" -> Comparator.comparingLong(RedisMetadataLookupCache.CacheRecord::createdAt);
            case "name" -> Comparator.comparing(RedisMetadataLookupCache.CacheRecord::label, String.CASE_INSENSITIVE_ORDER);
            default -> throw new IllegalArgumentException("缓存排序不合法");
        };
        String query = search.trim().toLowerCase(Locale.ROOT);
        var all = cache.records();
        // 来源 facet 取自真实记录，供前端筛选下拉；无记录则为空，不伪造来源。
        var sources = all.stream().map(RedisMetadataLookupCache.CacheRecord::source).distinct().sorted().toList();
        var records = all.stream().filter(r -> "all".equals(kind) || kind.equals(r.kind()))
                .filter(r -> source.isBlank() || source.equals(r.source()))
                .filter(r -> r.label().toLowerCase(Locale.ROOT).contains(query))
                .sorted(comparator.thenComparing(RedisMetadataLookupCache.CacheRecord::id)).toList();
        long start = (long)(page - 1) * pageSize;
        return new Page(start >= records.size() ? List.of() : records.subList((int)start, (int)Math.min(start + pageSize, records.size())), records.size(), page, pageSize, status, sources);
    }
    public record ClearRequest(boolean all, Set<String> ids, String source) {
        public ClearRequest {
            if (all ? ids != null && !ids.isEmpty() : ids == null || ids.isEmpty()) throw new IllegalArgumentException("清理范围不合法");
            if (source != null && source.length() > 64) throw new IllegalArgumentException("清理范围不合法");
        }
    }
    @PostMapping("/api/cache/metadata/clear") public RedisMetadataLookupCache.Cleanup clear(@RequestBody ClearRequest value) {
        if (!value.all()) return cache.clear(value.ids());
        // 按来源筛选后的“清理全部”只清该来源，作用范围与显示一致；未筛选才清整个命名空间。
        if (value.source() != null && !value.source().isBlank()) return cache.clearSource(value.source());
        return cache.clear(null);
    }
    @GetMapping("/api/cache/metadata/{id}/diagnosis") public RedisMetadataLookupCache.Diagnosis diagnosis(@PathVariable String id) {
        if (!"available".equals(cache.status())) throw new IllegalStateException("元数据缓存暂不可用");
        return cache.diagnose(id);
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Map<String,String>> invalid() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_METADATA_CACHE_REQUEST", "message", "元数据缓存请求不合法，请检查配置或选择范围"));
    }
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<Map<String,String>> unavailable() {
        return ResponseEntity.status(503).body(Map.of("code", "METADATA_CACHE_UNAVAILABLE", "message", "元数据缓存暂不可用，检索仍将直接读取来源"));
    }
}
