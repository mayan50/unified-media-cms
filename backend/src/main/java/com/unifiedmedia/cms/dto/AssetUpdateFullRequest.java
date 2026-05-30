package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

@Data
public class AssetUpdateFullRequest {
    // ── Asset fields ──
    private String title;
    private String originalTitle;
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
