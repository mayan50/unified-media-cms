package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.FieldValue;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 显式汇聚元数据（PLUGIN-02D）— {@link com.unifiedmedia.cms.pipeline.core.DataTypeRef#RESOLVED_METADATA}
 * （{@code core:resolved-metadata@1}）的运行时载荷。
 *
 * <p>由 {@code MetadataResolverNode}（唯一显式汇聚点）经 {@code MetadataPatchMerger}
 * 统一规则决出：所有补丁竞争字段已按置信度/锁/先到序裁决，此处只承载<b>已决出</b>的
 * 字段 → {@link FieldValue} 映射。Converter、AssetAssembler 与最终持久化（Draft 应用）
 * 看到的是<b>同一份</b>结果 —— 元数据只决议一次。
 *
 * <p>纯 Java 内核对象：不依赖 Spring / JPA / PF4J。不包含正文、路径、Cookie、
 * URL 凭据或 secret；不另造第二套置信度/锁/来源模型（复用 {@link FieldValue} 与
 * {@link com.unifiedmedia.cms.pipeline.core.Confidence}）。
 *
 * <p><b>不可变性</b>：构造时防御性复制；字段值若为 List/Map 递归不可变化；
 * 调用方拿不到可修改的内部集合。
 *
 * <p><b>脱敏</b>：{@code toString()} 只输出字段数量与字段名，绝不输出字段值。
 */
public final class ResolvedMetadata {

    /** 受支持的可安全读取字段名（typed accessor 只覆盖这些）。 */
    private static final Set<String> KNOWN_FIELDS = Set.of(
            "title", "author", "summary", "tags", "categories",
            "language", "chapterCount", "wordCount", "completionStatus", "coverUrl");

    private final Map<String, FieldValue> fields;

    /** 规范构造：校验 + 深度防御性复制（集合/Map 值递归不可变化）。 */
    public ResolvedMetadata(Map<String, FieldValue> fields) {
        Objects.requireNonNull(fields, "fields 不能为 null");
        for (Map.Entry<String, FieldValue> e : fields.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank()) {
                throw new IllegalArgumentException("字段 key 不能为 null 或空白");
            }
            Objects.requireNonNull(e.getValue(), "字段 '" + e.getKey() + "' 的 FieldValue 不能为 null");
        }
        this.fields = deepCopy(fields);
    }

    /** 深度不可变化：只接受 JSON 型值，并把 List/Map 逐层复制为不可变结构。 */
    private static Map<String, FieldValue> deepCopy(Map<String, FieldValue> src) {
        var out = new java.util.LinkedHashMap<String, FieldValue>(src.size());
        for (Map.Entry<String, FieldValue> e : src.entrySet()) {
            out.put(e.getKey(), new FieldValue(freeze(e.getValue().value()), e.getValue().confidence(),
                    e.getValue().sourceUrl(), e.getValue().locked()));
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    /** 递归冻结 JSON 型结构；拒绝可变或无法跨边界稳定表达的任意对象。 */
    private static Object freeze(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("元数据字段值不能为 null");
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof List<?> list) {
            var out = new java.util.ArrayList<Object>(list.size());
            for (Object item : list) out.add(freeze(item));
            return java.util.Collections.unmodifiableList(out);
        }
        if (value instanceof Map<?, ?> map) {
            var out = new java.util.LinkedHashMap<String, Object>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key) || key.isBlank()) {
                    throw new IllegalArgumentException("嵌套元数据 Map 的 key 必须是非空字符串");
                }
                out.put(key, freeze(e.getValue()));
            }
            return java.util.Collections.unmodifiableMap(out);
        }
        throw new IllegalArgumentException("元数据字段值必须是 JSON 型标量、List 或 Map");
    }

    /** 工厂入口。 */
    public static ResolvedMetadata of(Map<String, FieldValue> fields) {
        return new ResolvedMetadata(fields);
    }

    /** 已决出字段集合（不可变；key 顺序 = 首次出现序）。 */
    public Map<String, FieldValue> fields() {
        return fields;
    }

    /** 是否包含某字段。 */
    public boolean has(String key) {
        return fields.containsKey(key);
    }

    /** 安全读取字段值（未决出或类型不符返回 null；typed accessor 均基于此）。 */
    @SuppressWarnings("unchecked")
    private <T> T value(String key, Class<T> type) {
        FieldValue fv = fields.get(key);
        if (fv == null) return null;
        Object v = fv.value();
        return type.isInstance(v) ? (T) v : null;
    }

    /** 标题（String）。 */
    public String title() {
        return value("title", String.class);
    }

    /** 作者（String；多作者由来源合并为单一字符串或列表，此处按 String 读取，列表返回 null）。 */
    public String author() {
        String direct = value("author", String.class);
        if (direct != null) return direct;
        List<?> list = value("author", List.class);
        return list == null || list.isEmpty() ? null : String.valueOf(list.get(0));
    }

    /** 简介（String）。 */
    public String summary() {
        return value("summary", String.class);
    }

    /** 标签（只读列表；未决出返回空列表）。 */
    public List<String> tags() {
        return stringList("tags");
    }

    /** 分类（只读列表；未决出返回空列表）。 */
    public List<String> categories() {
        return stringList("categories");
    }

    /** 语言（String）。 */
    public String language() {
        return value("language", String.class);
    }

    /** 章节数（Integer/Number）。 */
    public Integer chapterCount() {
        Number n = value("chapterCount", Number.class);
        return n == null ? null : n.intValue();
    }

    /** 字数（Long/Number）。 */
    public Long wordCount() {
        Number n = value("wordCount", Number.class);
        return n == null ? null : n.longValue();
    }

    private List<String> stringList(String key) {
        FieldValue fv = fields.get(key);
        if (fv == null) return List.of();
        if (fv.value() instanceof List<?> list) {
            var out = new java.util.ArrayList<String>(list.size());
            for (Object item : list) {
                if (item instanceof String text) out.add(text);
            }
            return java.util.Collections.unmodifiableList(out);
        }
        if (fv.value() instanceof String text) return List.of(text);
        return List.of();
    }

    /** 字段名集合是否含已知字段（供测试/校验参考；不影响任意扩展字段存储）。 */
    public static boolean isKnownField(String key) {
        return KNOWN_FIELDS.contains(key);
    }

    /** 脱敏摘要：只输出字段数量与字段名，绝不输出字段值。 */
    @Override
    public String toString() {
        return "ResolvedMetadata{count=" + fields.size()
                + ", fields=" + fields.keySet() + "}";
    }
}
