package com.unifiedmedia.cms.pipeline.core;

/**
 * 元数据合并策略 — 将 EnrichmentResult 合并到 AssetDraft / MediaDetailDraft。
 * <p>
 * AssetAssembler 消费显式 metadata_patches 端口时调用此接口。
 * <p>
 * 规则：
 * <ol>
 *   <li>confidence 低于阈值的字段丢弃（宁缺毋滥）</li>
 *   <li>Draft 中已有值的字段不覆盖（有值不覆盖）</li>
 *   <li>按 key 分发写入：通用字段 → AssetDraft，Book 字段 → BookDetailDraft</li>
 * </ol>
 *
 * @see EnrichmentResult
 * @see Confidence
 */
public interface MetadataMergeStrategy {

    /**
     * 将 EnrichmentResult 合并到 Draft。
     *
     * @param draft       资产草稿（通用字段写入目标）
     * @param detailDraft 媒体详情草稿（类型特有字段写入目标，如 BookDetailDraft）
     * @param result      元数据增强结果
     * @param threshold   置信度阈值，低于此值的字段丢弃
     */
    void merge(AssetDraft draft, MediaDetailDraft detailDraft,
               EnrichmentResult result, Confidence threshold);
}
