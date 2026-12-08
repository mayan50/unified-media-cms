package com.unifiedmedia.cms.pipeline.core;

/**
 * 目标路径同名文件冲突处理策略（参考 MoviePilot 覆盖模式并结合电子书场景）。
 * <ul>
 *   <li>{@link #ASK} — 默认：暂停在待确认状态，展示双方大小/修改时间/内容核对结果，由用户选择复用、覆盖、保留双方或跳过；</li>
 *   <li>{@link #SKIP} — 保留目标现有文件，不覆盖，不删除来源；</li>
 *   <li>{@link #OVERWRITE} — 直接用本次文件替换目标同名文件；</li>
 *   <li>{@link #LARGER} — 仅当本次文件体积大于目标文件时覆盖，否则跳过（无法获取目标大小时回退询问）；</li>
 *   <li>{@link #NEWER} — 仅当本次文件修改时间更新时覆盖，否则跳过（无法获取修改时间时回退询问）；</li>
 *   <li>{@link #LATEST} — 仅保留最新版本：覆盖目标同名文件，并清理同一作品/同卷的旧原件（不动封面、清单和其他分卷）。</li>
 * </ul>
 */
public enum TargetConflictPolicy {
    ASK,
    SKIP,
    OVERWRITE,
    LARGER,
    NEWER,
    LATEST;

    public static TargetConflictPolicy parseOrDefault(Object raw, TargetConflictPolicy fallback) {
        if (raw instanceof TargetConflictPolicy policy) return policy;
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return TargetConflictPolicy.valueOf(s.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
