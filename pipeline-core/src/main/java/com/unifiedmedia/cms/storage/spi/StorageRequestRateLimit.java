package com.unifiedmedia.cms.storage.spi;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Common connection settings for storage adapters that schedule requests against a remote quota. */
public record StorageRequestRateLimit(String mode, int spacingMillis, int windowSeconds,
                                      int windowMaxRequests, int maxInFlight) {
    public static final String MODE = "rateLimitMode";
    public static final String SPACING = "rateLimitSpacingMillis";
    public static final String WINDOW = "rateLimitWindowSeconds";
    public static final String REQUESTS = "rateLimitWindowMaxRequests";
    public static final String IN_FLIGHT = "rateLimitMaxInFlight";
    /** 单调递增的配置版本号（由存储节点保存时写入），防止旧在途操作把新限频策略回写为旧值。 */
    public static final String REVISION = "rateLimitRevision";
    public static final String FIXED = "fixed";
    public static final String SLIDING = "sliding";
    public static final Set<String> KEYS = Set.of(MODE, SPACING, WINDOW, REQUESTS, IN_FLIGHT);
    public static final StorageRequestRateLimit DEFAULT = new StorageRequestRateLimit(FIXED, 2000, 10, 5, 2);

    public List<ConfigFieldDef> fields() {
        return List.of(
                ConfigFieldDef.select(MODE, "限频方式", mode, List.of(FIXED, SLIDING)),
                ConfigFieldDef.number(SPACING, "请求间隔（毫秒）", Integer.toString(Math.max(1, spacingMillis))),
                ConfigFieldDef.number(WINDOW, "请求窗口（秒）", Integer.toString(windowSeconds)),
                ConfigFieldDef.number(REQUESTS, "窗口内最多请求", Integer.toString(windowMaxRequests)),
                ConfigFieldDef.number(IN_FLIGHT, "同时执行的最多请求", Integer.toString(maxInFlight)));
    }

    public static long revisionOf(Map<String, Object> config) {
        if (config == null) return 0L;
        Object raw = config.get(REVISION);
        return raw instanceof Number number ? Math.max(0L, number.longValue()) : 0L;
    }

    public static StorageRequestRateLimit from(Map<String, Object> config, StorageRequestRateLimit fallback) {
        Map<String, Object> safe = config == null ? Map.of() : config;
        Object rawMode = safe.get(MODE);
        Object mode = rawMode == null ? fallback.mode() : rawMode;
        if (!FIXED.equals(mode) && !SLIDING.equals(mode)) throw new IllegalArgumentException("请选择有效的限频方式");
        return new StorageRequestRateLimit(mode.toString(),
                integer(safe, SPACING, Math.max(1, fallback.spacingMillis()), "请求间隔", 1),
                integer(safe, WINDOW, fallback.windowSeconds(), "请求窗口", 1),
                integer(safe, REQUESTS, fallback.windowMaxRequests(), "窗口内最多请求", 1),
                integer(safe, IN_FLIGHT, fallback.maxInFlight(), "同时执行的最多请求", 1));
    }

    private static int integer(Map<String, Object> config, String key, int fallback, String label, int minimum) {
        Object raw = config.get(key);
        Object value = raw == null ? fallback : raw;
        if (value instanceof Number number) {
            int integer = number.intValue();
            if (number.doubleValue() == integer && integer >= minimum) return integer;
        }
        throw new IllegalArgumentException(label + "须为不小于 " + minimum + " 的整数");
    }
}
