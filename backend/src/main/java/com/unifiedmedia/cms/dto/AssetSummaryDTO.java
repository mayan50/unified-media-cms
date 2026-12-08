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
    private String readingStatus;
    /** System creation time, not publication year or last metadata update. */
    private java.time.LocalDateTime createdAt;

    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverUrl;

    private String mediaType;
    private Integer publishYear;

    /** 作者姓名，逗号分隔 */
    private String authors;
    /** Separate names for exact author filters and related-work evidence. */
    private List<String> authorNames;
    private String seriesName;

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

    /** 书卡直达阅读所需的首选可读文件（按在线阅读格式集与上次阅读进度计算；无可读文件时为 null）。 */
    public record ReadableFile(UUID fileId, String format) {}
    private ReadableFile readableFile;
}
