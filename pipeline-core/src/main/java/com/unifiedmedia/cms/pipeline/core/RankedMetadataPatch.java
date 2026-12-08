package com.unifiedmedia.cms.pipeline.core;

import java.util.Map;
import java.util.Objects;

/**
 * PLUGIN-03C 二：带来源排名的类型化元数据补丁（不可变、纯内核）。
 * 由 MetadataResolverNode 从端口汇聚的 {@link EnrichmentResult}（已含节点实例级
 * {@code sourcePriority}）包装而来 —— 优先级随类型化补丁传递，绝不放入无类型
 * PipelineData。
 *
 * @param sourceId       来源标识（稳定、可复现的冲突决胜键）
 * @param sourcePriority 来源优先级（越大越优先；-1000..1000）
 * @param fields         字段 → 带置信度的值（不可变视图）
 */
public record RankedMetadataPatch(String sourceId, int sourcePriority, Map<String, FieldValue> fields) {

    public RankedMetadataPatch {
        Objects.requireNonNull(sourceId, "sourceId 不能为空");
        if (sourcePriority < -1000 || sourcePriority > 1000) {
            throw new IllegalArgumentException("sourcePriority 超出合法范围（-1000..1000）");
        }
        fields = fields == null ? Map.of() : Map.copyOf(fields);
    }

    /** 从类型化补丁包装。 */
    public static RankedMetadataPatch of(EnrichmentResult result) {
        return new RankedMetadataPatch(result.source(), result.sourcePriority(), result.fields());
    }
}
