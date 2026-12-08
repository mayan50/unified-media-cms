package com.unifiedmedia.cms.pipeline.core;

/**
 * PLUGIN-03C 二.3：字段级合并裁决（可观测性）—— 安全说明某字段最终采用了哪个来源、
 * 优先级、置信度与裁决原因。绝不携带正文/Cookie/API Key/完整 URL/敏感配置。
 */
public record MetadataMergeDecision(
        String field,
        String adoptedSourceId,
        int adoptedSourcePriority,
        Confidence adoptedConfidence,
        Reason reason) {

    public enum Reason {
        /** 人工锁阻止：字段已锁，任何自动来源未写入。 */
        MANUAL_LOCK_BLOCKED,
        /** 覆盖：高优先级来源有效值压过低优先级。 */
        OVERRIDDEN_BY_PRIORITY,
        /** 补缺：高优先级无此字段/空值，低优先级补充。 */
        FILLED_BY_LOWER_PRIORITY,
        /** 同优先级按置信度胜出。 */
        WON_BY_CONFIDENCE,
        /** 同优先级同置信度：按稳定来源 ID 顺序决胜。 */
        WON_BY_SOURCE_ORDER,
        /** 唯一来源提供。 */
        SINGLE_SOURCE,
        /** 全部候选低于阈值，字段未采用。 */
        REJECTED_BELOW_THRESHOLD
    }
}
