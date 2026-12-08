package com.unifiedmedia.cms.library.store;

import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 资源库可重建副本的系统回收入口（REQ-LIBRARY-01 2026-11-19）。
 *
 * <p>与文件缓存共用同一套系统缓存生命周期：保存策略后立即按容量/过期回收一次，
 * 之后由 {@code ResourceCacheLifecycle} 定时触发。容量额度是全部资源库合计的统一预算，
 * 由 {@link CollectionMetadataService#sweepAll} 一次性结算；保护判断复用既有淘汰口径
 * （使用中、未同步、无可验证正式副本），受保护数据超预算时保留并如实报告仍超限。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryMetadataCacheMaintenance {

    private final CollectionMetadataService metadata;
    private final LibraryMetadataCacheSettingsService settings;

    public record SweepReport(int libraries, int evictedGroups, long evictedBytes, int evictedFiles,
                              int protectedGroups, String state, String detail,
                              long budgetBytes, long remainingBytes, boolean overBudget,
                              long overBudgetBytes) {}

    /** 按当前系统策略回收全部资源库的可重建副本（统一预算，不逐库重复给额度）。 */
    public SweepReport sweep() {
        LibraryMetadataCachePolicy policy;
        try {
            policy = settings.get();
        } catch (RuntimeException failure) {
            log.warn("[LibraryCache] 系统缓存策略不可读，本次不回收: {}", failure.getMessage());
            return skipped("缓存策略不可读");
        }
        if (!policy.enabled() || !policy.autoCleanupEnabled()) {
            return skipped("系统缓存回收未启用");
        }
        long cutoff = policy.expiryCutoffMillis(System.currentTimeMillis());
        try {
            Map<String, Object> result = metadata.sweepAll(cutoff, policy.maxBytes());
            return new SweepReport(intOf(result.get("libraries")), intOf(result.get("evictedGroups")),
                    longOf(result.get("evictedBytes")), intOf(result.get("evicted")),
                    intOf(result.get("protected")), String.valueOf(result.get("state")),
                    result.get("detail") instanceof String d ? d : null,
                    longOf(result.get("budgetBytes")), longOf(result.get("remainingBytes")),
                    Boolean.TRUE.equals(result.get("overBudget")), longOf(result.get("overBudgetBytes")));
        } catch (RuntimeException failure) {
            log.warn("[LibraryCache] 系统缓存回收失败，副本保持原样: {}", failure.getMessage());
            return skipped("回收失败：" + failure.getMessage());
        }
    }

    private static SweepReport skipped(String detail) {
        return new SweepReport(0, 0, 0, 0, 0, "SKIPPED", detail, 0, 0, false, 0);
    }

    /**
     * 单个库的定向回收（诊断用）。额度仍按统一预算结算：本库只承担
     * 「全系统合计超出额度」中属于自己的那一份，不会因为单独调用而多拿一份额度。
     */
    public Map<String, Object> sweepLibrary(java.util.UUID libraryId) {
        LibraryMetadataCachePolicy policy = settings.get();
        if (!policy.enabled()) return Map.of("state", "SKIPPED", "detail", "系统缓存未启用");
        long cutoff = policy.expiryCutoffMillis(System.currentTimeMillis());
        long otherBytes = metadata.totalCacheBytesExcluding(libraryId);
        long effective = Math.max(0, policy.maxBytes() - otherBytes);
        return metadata.sweepCache(libraryId, cutoff, effective);
    }

    private static int intOf(Object value) { return value instanceof Number n ? n.intValue() : 0; }

    private static long longOf(Object value) { return value instanceof Number n ? n.longValue() : 0L; }

    /** 供管理页展示的当前策略快照。 */
    public Map<String, Object> describe() {
        LibraryMetadataCachePolicy policy = settings.get();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", policy.enabled());
        view.put("maxBytes", policy.maxBytes());
        view.put("retentionDays", policy.retentionDays());
        view.put("autoCleanupEnabled", policy.autoCleanupEnabled());
        return view;
    }
}
