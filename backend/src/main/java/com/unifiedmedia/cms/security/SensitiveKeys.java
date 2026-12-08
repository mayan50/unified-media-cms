package com.unifiedmedia.cms.security;

import java.util.Locale;
import java.util.Set;

/**
 * PLUGIN-03A.2 四：共享敏感键判定 — 唯一权威关键词表（原 SensitiveConfigSanitizer
 * 私有集合上移）；键名规范化（小写、去 _/-）与 {@code secretRef} 标记键豁免逻辑
 * 由此处单点维护，配置快照脱敏与诊断文本脱敏共用，禁止复制第二份会漂移的表。
 */
public final class SensitiveKeys {

    private SensitiveKeys() {}

    /** 敏感键名（小写、已规范化），用于未知图 / 未知插件的防御性兜底。 */
    public static final Set<String> DEFAULT = Set.of(
            "password", "passwd", "secret", "secretkey", "token",
            "apikey", "authorization", "credential",
            "cookie", "accesstoken", "refreshtoken"
    );

    /** 键名规范化：小写 + 去下划线/连字符（api_key → apikey）。 */
    public static String normalize(String key) {
        if (key == null) return "";
        return key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    }

    /** 是否敏感键：规范化后命中关键词表即敏感；secretRef 标记键本身不敏感。 */
    public static boolean isSensitive(String key, Set<String> allowed) {
        if (key == null) return false;
        String lower = key.toLowerCase(Locale.ROOT);
        if (com.unifiedmedia.cms.pipeline.core.SecretRef.REF_KEY.equals(lower)) return false;
        return allowed.contains(normalize(key));
    }

    /** 默认表判定。 */
    public static boolean isSensitive(String key) {
        return isSensitive(key, DEFAULT);
    }
}
