package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 资产合并请求 — 用户指定所有决策。
 */
@Data
public class MergeRequest {

    /** 保留的目标资产 ID */
    private UUID targetAssetId;

    /** 被吸收的源资产 ID 列表（合并后删除） */
    private List<UUID> sourceAssetIds;

    /**
     * 冲突字段解决方案：key = 字段名，value = 以哪个资产 ID 为准。
     * 仅对冲突字段需要填写（title, summary, coverUrl, originalTitle, tagline, publishYear,
     * 以及 BookDetail 的各字段）。
     * 不冲突的字段自动合并（取并集/有值优先），不需要指定。
     */
    private Map<String, UUID> conflictResolutions;

    /** 要删除的文件 ID（AssetFile + AssetAttachment） — 默认全部保留 */
    private Set<UUID> filesToDelete;

    /**
     * 集合字段的最终值 — key = 字段名（categories/tags/creators/externalIds），
     * value = 用户确认后的值列表。
     * 如果不传，默认取并集。
     */
    private Map<String, List<String>> collectionResolutions;
}
