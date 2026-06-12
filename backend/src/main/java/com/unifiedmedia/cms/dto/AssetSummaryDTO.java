package com.unifiedmedia.cms.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * 资产列表摘要 DTO — 用于 LibraryView 卡片展示
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetSummaryDTO {
    private UUID id;
    private String title;

    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverUrl;

    private String mediaType;
    private Integer publishYear;

    /** 作者姓名，逗号分隔 */
    private String authors;

    /** 字数（如 185107） */
    private Long wordCount;

    /** 连载状态：ongoing / completed */
    private String completionStatus;

    /** 题材分类标签 */
    private List<String> categoryNames;

    /** 标签 */
    private List<String> tagNames;

    /** 封面代理 URL（优先于 coverUrl，走 VFS 代理体系） */
    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverProxyUrl;
}
