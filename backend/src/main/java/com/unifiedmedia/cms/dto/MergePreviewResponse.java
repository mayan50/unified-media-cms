package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 合并预览 — 前端展示三栏对比所需的所有数据。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MergePreviewResponse {

    private UUID targetId;
    private List<UUID> sourceIds;

    /** 不冲突的字段 — 自动合并（取并集/有值优先） */
    private List<MergeField> autoMergedFields;

    /** 冲突的字段 — 需要用户决策 */
    private List<MergeField> conflictFields;

    /** 集合字段对比（分类、标签、创作者、外部ID）— 合并策略为取并集 */
    private List<MergeCollectionField> collectionFields;

    /** 所有文件的合并情况 */
    private List<MergeFileEntry> files;

    /** 是否可以自动合并（无冲突） */
    private boolean canAutoMerge;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MergeField {
        private String fieldName;
        private String fieldLabel;
        /** 目标资产的值（可能为 null） */
        private String targetValue;
        /** 各源资产的值：key = sourceAssetId, value = 值 */
        private List<SourceValue> sourceValues;
        /** 是否冲突 */
        private boolean conflict;
        /** 字段类型：scalar（标量） / collection（集合，取并集） */
        @Builder.Default
        private String fieldType = "scalar";
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SourceValue {
        private UUID assetId;
        private String value;
    }

    /**
     * 集合字段对比 — 展示各资产的集合内容差异。
     * 合并策略默认取并集，但用户可手动增删。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MergeCollectionField {
        private String fieldName;
        private String fieldLabel;
        /** 目标资产的值列表 */
        private List<String> targetValues;
        /** 各源资产的值列表 */
        private List<CollectionSourceValues> sourceValues;
        /** 仅目标有（保留） */
        private List<String> targetOnly;
        /** 仅源有（将新增到目标） */
        private List<String> sourceOnly;
        /** 共有 */
        private List<String> common;
        /** 合并结果预览（默认取并集），用户可在此基础上增删 */
        @Builder.Default
        private List<String> mergedValues = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CollectionSourceValues {
        private UUID assetId;
        private List<String> values;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MergeFileEntry {
        private UUID fileId;
        private UUID assetId; // 来自哪个资产
        private String fileName;
        private String mediaFormat;
        private Long fileSize;
        private String contentHash;
        private String attachmentRole; // 如果是附件
        private boolean markedForDelete; // 默认 false
    }
}
