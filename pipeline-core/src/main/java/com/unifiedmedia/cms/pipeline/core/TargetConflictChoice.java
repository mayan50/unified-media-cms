package com.unifiedmedia.cms.pipeline.core;

/** 用户在「目标同名文件冲突」待确认界面作出的显式决定。 */
public enum TargetConflictChoice {
    REUSE_EXISTING,
    OVERWRITE,
    KEEP_BOTH,
    SKIP;

    public static TargetConflictChoice parse(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("请选择冲突处理方式");
        try {
            return TargetConflictChoice.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("不支持的冲突处理方式: " + raw);
        }
    }
}
