package com.unifiedmedia.cms.pipeline.core;

/**
 * 元数据增强结果中单个字段的值。
 * <p>
 * 每个字段携带：
 * <ul>
 *   <li>{@link #value()} — 实际值（String、Integer、List 等任意类型）</li>
 *   <li>{@link #confidence()} — 置信度等级，显式元数据合并器按阈值过滤</li>
 *   <li>{@link #sourceUrl()} — 数据来源 URL，可追溯（可为 null）</li>
 *   <li>{@link #locked()} — 是否锁字段（高可信度数据由节点声明锁）</li>
 * </ul>
 *
 * @see EnrichmentResult
 * @see Confidence
 */
public record FieldValue(
    Object value,
    Confidence confidence,
    String sourceUrl,
    boolean locked
) {
    /** 向后兼容的工厂方法（不锁） */
    public static FieldValue of(Object value, Confidence confidence) {
        return new FieldValue(value, confidence, null, false);
    }

    /** 锁定工厂方法 — 高可信度数据用 */
    public static FieldValue locked(Object value, Confidence confidence) {
        return new FieldValue(value, confidence, null, true);
    }

    /** 向后兼容的工厂方法（带 sourceUrl，不锁） */
    public static FieldValue of(Object value, Confidence confidence, String sourceUrl) {
        return new FieldValue(value, confidence, sourceUrl, false);
    }

    /** 锁定工厂方法（带 sourceUrl） */
    public static FieldValue locked(Object value, Confidence confidence, String sourceUrl) {
        return new FieldValue(value, confidence, sourceUrl, true);
    }
}
