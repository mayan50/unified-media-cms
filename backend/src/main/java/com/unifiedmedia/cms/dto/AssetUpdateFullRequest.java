package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
public class AssetUpdateFullRequest {
    /** Captured when opening the editor; selection changes must not retarget an edit. */
    private java.util.UUID contentVersionId;
    private Long expectedRowVersion;
    private java.util.UUID taskId;
    // ── Asset fields ──
    private String title;
    private String originalTitle;
    private java.util.List<String> aliases;
    private String tagline;
    private String summary;
    private String coverUrl;
    private String mediaType;
    private Integer publishYear;

    // ── BookDetail fields ──
    private String subtitle;
    private String publisher;
    private String publishedDate;
    private String language;
    private String translator;
    private String isbn;
    private Integer pages;
    private Long wordCount;
    private Integer chapterCount;
    private String seriesName;
    private BigDecimal seriesNumber;
    private Integer totalBooks;
    private String completionStatus;
    private BigDecimal rating;

    // ── Relations ──
    private List<String> tagIds;
    private List<String> categoryIds;
    /** 按 name 匹配标签：已存在则关联，不存在则自动创建 */
    private List<String> tagNames;
    /** 按 name 匹配分类：已存在则关联，不存在则自动创建。格式: "分类名" 或 "分类名|mediaType" */
    private List<String> categoryNames;
    private List<CreatorRef> creators;
    private List<ExternalIdRef> externalIds;

    // ── Locked fields (JSON string from frontend) ──
    private String lockedFields;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreatorRef {
        private String name;
        private String role;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExternalIdRef {
        private String source;
        private String identifier;
    }
}
