package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * PLUGIN-03C 三.2：统一必需字段完整性检查（纯内核；唯一权威实现）。
 * 字段缺失定义统一：null / 空串 / 纯空白 / 空集合 / 无有效元素的结构化集合 /
 * cover 被选择但无可发布候选。禁止在各 scraper 插件内各自实现。
 */
public final class MetadataCompletenessChecker {

    private MetadataCompletenessChecker() {}

    /** PLUGIN-03C 三.1：默认必需字段 = title（rating 默认不要求）。 */
    public static final Set<String> DEFAULT_REQUIRED_FIELDS = Set.of("title");

    /** 后端权威字段定义 DTO（前端多选用；不用自由字符串猜字段名）。 */
    public record MetadataFieldDef(String key, String label, boolean coverSlot) {}

    public static final List<MetadataFieldDef> KNOWN_FIELDS = List.of(
            new MetadataFieldDef("title", "标题", false),
            new MetadataFieldDef("author", "作者", false),
            new MetadataFieldDef("summary", "简介", false),
            new MetadataFieldDef("tagline", "标语", false),
            new MetadataFieldDef("categories", "分类", false),
            new MetadataFieldDef("tags", "标签", false),
            new MetadataFieldDef("language", "语言", false),
            new MetadataFieldDef("publisher", "出版社", false),
            new MetadataFieldDef("publishedDate", "出版时间", false),
            new MetadataFieldDef("completionStatus", "完结状态", false),
            new MetadataFieldDef("coverUrl", "封面", true),
            new MetadataFieldDef("rating", "评分", false));

    /** 解析用户配置（List<String> → 校验后的必需字段集；非法字段忽略；空 → 默认 title）。 */
    public static Set<String> parseRequiredFields(List<String> configured) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (configured != null) {
            for (String f : configured) {
                if (f == null) continue;
                String key = f.trim();
                if (KNOWN_FIELDS.stream().anyMatch(d -> d.key().equals(key))) {
                    out.add(key);
                }
            }
        }
        // PLUGIN-03C：默认必需字段=title —— 仅当 configured == null（未配置）时采用。
        // 显式配置为空列表（config 中 requiredMetadataFields 为空串/空）表示用户显式
        // 关闭必需字段检查（合法；如来源仲裁闭环等与完整性无关的流程）。
        if (configured == null) return DEFAULT_REQUIRED_FIELDS;
        return out;
    }

    /** 缺失字段裁决（类型化）。 */
    public record MetadataCompletenessDecision(
            List<MissingMetadataField> missingFields) {}

    /** 单个缺失字段。 */
    public record MissingMetadataField(String field, String label) {}

    /**
     * 统一缺失检查：values = 字段 → 已合并值（ResolvedMetadata 语义）。
     * coverHasPublishableCandidate=true 表示封面槽位有可发布候选。
     */
    public static MetadataCompletenessDecision check(Set<String> requiredFields,
                                                     Map<String, Object> values,
                                                     boolean coverHasPublishableCandidate) {
        List<MissingMetadataField> missing = new ArrayList<>();
        for (String field : new TreeMap<>(requiredFields.stream()
                .collect(java.util.stream.Collectors.toMap(k -> k, k -> k))).keySet()) {
            Object v = values.get(field);
            if ("coverUrl".equals(field)) {
                if (isMissing(v) && !coverHasPublishableCandidate) {
                    missing.add(new MissingMetadataField(field, labelOf(field)));
                }
                continue;
            }
            if (isMissing(v)) {
                missing.add(new MissingMetadataField(field, labelOf(field)));
            }
        }
        return new MetadataCompletenessDecision(List.copyOf(missing));
    }

    /** 统一缺失定义。 */
    public static boolean isMissing(Object v) {
        if (v == null) return true;
        if (v instanceof String s) return s.isBlank();
        if (v instanceof Map<?, ?> m) {
            return m.isEmpty() || m.values().stream().allMatch(MetadataCompletenessChecker::isMissing);
        }
        if (v instanceof Iterable<?> it) {
            var iter = it.iterator();
            if (!iter.hasNext()) return true;
            for (Object o : it) {
                if (!isMissing(o)) return false;
            }
            return true;
        }
        return false;
    }

    private static String labelOf(String key) {
        return KNOWN_FIELDS.stream().filter(d -> d.key().equals(key))
                .findFirst().map(MetadataFieldDef::label).orElse(key);
    }
}
