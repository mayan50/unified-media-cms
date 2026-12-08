package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 图书详情草稿 — 纯内存 POJO，与 {@code BookDetail} 实体字段一一对应。
 * <p>
 * 仅包含当前 BookDetail 实体已有的业务字段，不含 id/assetId/createdAt/updatedAt/lockedFields
 * 等系统管理字段。后续实体字段扩展时同步增加。
 * <p>
 * <b>Smart Setter 规则（REQ-202606-L）：</b>
 * <ul>
 *   <li>标量字段 setXxx()：锁了不写 + 有值不覆盖</li>
 *   <li>标量字段 setXxxLock()：强制写 + 加锁（高可信度数据用）</li>
 *   <li>extraData 不参与锁机制（JSONB 特殊处理）</li>
 * </ul>
 */
@Getter
public class BookDetailDraft implements MediaDetailDraft {

    private String subtitle;
    private String publisher;
    /** 出版日期，格式为 ISO 日期字符串（如 "2026-05"），合并时由 Mapper 解析为 LocalDate */
    private String publishedDate;
    private String language;
    private Integer pages;
    private Long wordCount;
    private Integer chapterCount;
    private String seriesName;
    private BigDecimal seriesNumber;
    private Integer totalBooks;
    /** 连载状态：ongoing / completed */
    private String completionStatus;
    /** 评分，Decimal(3,1) */
    private BigDecimal rating;
    /** 源站特色字段，写入 BookDetail.extraData (JSONB) */
    private Map<String, Object> extraData;

    // ── 字段锁 ──
    private Set<String> lockedFields = new HashSet<>();

    public boolean isFieldLocked(String fieldName) {
        return lockedFields != null && lockedFields.contains(fieldName);
    }

    // ═══════════════════════════════════════
    //  Smart Setter — 标量字段
    // ═══════════════════════════════════════

    /** 普通赋值：锁了不写，有值不覆盖（字符串） */
    public void setSubtitle(String subtitle) {
        if (isFieldLocked("subtitle")) return;
        if (this.subtitle != null && !this.subtitle.isBlank()) return;
        this.subtitle = subtitle;
    }
    public void setSubtitleLock(String subtitle) {
        this.subtitle = subtitle;
        this.lockedFields.add("subtitle");
    }

    public void setPublisher(String publisher) {
        if (isFieldLocked("publisher")) return;
        if (this.publisher != null && !this.publisher.isBlank()) return;
        this.publisher = publisher;
    }
    public void setPublisherLock(String publisher) {
        this.publisher = publisher;
        this.lockedFields.add("publisher");
    }

    public void setPublishedDate(String publishedDate) {
        if (isFieldLocked("publishedDate")) return;
        if (this.publishedDate != null && !this.publishedDate.isBlank()) return;
        this.publishedDate = publishedDate;
    }
    public void setPublishedDateLock(String publishedDate) {
        this.publishedDate = publishedDate;
        this.lockedFields.add("publishedDate");
    }

    public void setLanguage(String language) {
        if (isFieldLocked("language")) return;
        if (this.language != null && !this.language.isBlank()) return;
        this.language = language;
    }
    public void setLanguageLock(String language) {
        this.language = language;
        this.lockedFields.add("language");
    }

    /** 普通赋值：锁了不写，有值不覆盖（Integer） */
    public void setPages(Integer pages) {
        if (isFieldLocked("pages")) return;
        if (this.pages != null) return;
        this.pages = pages;
    }
    public void setPagesLock(Integer pages) {
        this.pages = pages;
        this.lockedFields.add("pages");
    }

    public void setWordCount(Long wordCount) {
        if (isFieldLocked("wordCount")) return;
        if (this.wordCount != null) return;
        this.wordCount = wordCount;
    }
    public void setWordCountLock(Long wordCount) {
        this.wordCount = wordCount;
        this.lockedFields.add("wordCount");
    }

    public void setChapterCount(Integer chapterCount) {
        if (isFieldLocked("chapterCount")) return;
        if (this.chapterCount != null) return;
        this.chapterCount = chapterCount;
    }
    public void setChapterCountLock(Integer chapterCount) {
        this.chapterCount = chapterCount;
        this.lockedFields.add("chapterCount");
    }

    public void setSeriesName(String seriesName) {
        if (isFieldLocked("seriesName")) return;
        if (this.seriesName != null && !this.seriesName.isBlank()) return;
        this.seriesName = seriesName;
    }
    public void setSeriesNameLock(String seriesName) {
        this.seriesName = seriesName;
        this.lockedFields.add("seriesName");
    }

    public void setSeriesNumber(BigDecimal seriesNumber) {
        if (isFieldLocked("seriesNumber")) return;
        if (this.seriesNumber != null) return;
        this.seriesNumber = seriesNumber;
    }
    public void setSeriesNumberLock(BigDecimal seriesNumber) {
        this.seriesNumber = seriesNumber;
        this.lockedFields.add("seriesNumber");
    }

    public void setTotalBooks(Integer totalBooks) {
        if (isFieldLocked("totalBooks")) return;
        if (this.totalBooks != null) return;
        this.totalBooks = totalBooks;
    }
    public void setTotalBooksLock(Integer totalBooks) {
        this.totalBooks = totalBooks;
        this.lockedFields.add("totalBooks");
    }

    public void setCompletionStatus(String completionStatus) {
        if (isFieldLocked("completionStatus")) return;
        if (this.completionStatus != null && !this.completionStatus.isBlank()) return;
        this.completionStatus = completionStatus;
    }
    public void setCompletionStatusLock(String completionStatus) {
        this.completionStatus = completionStatus;
        this.lockedFields.add("completionStatus");
    }

    public void setRating(BigDecimal rating) {
        if (isFieldLocked("rating")) return;
        if (this.rating != null) return;
        this.rating = rating;
    }
    public void setRatingLock(BigDecimal rating) {
        this.rating = rating;
        this.lockedFields.add("rating");
    }

    /** extraData 不参与锁机制（JSONB 特殊处理） */
    public void setExtraData(Map<String, Object> extraData) {
        this.extraData = extraData;
    }

    // ═══════════════════════════════════════
    //  Direct setter — 绕过 Smart Setter，Mapper 用
    // ═══════════════════════════════════════

    public void setLockedFields(Set<String> lockedFields) {
        this.lockedFields = lockedFields;
    }

    public void setSubtitleDirect(String subtitle) { this.subtitle = subtitle; }
    public void setPublisherDirect(String publisher) { this.publisher = publisher; }
    public void setPublishedDateDirect(String publishedDate) { this.publishedDate = publishedDate; }
    public void setLanguageDirect(String language) { this.language = language; }
    public void setPagesDirect(Integer pages) { this.pages = pages; }
    public void setWordCountDirect(Long wordCount) { this.wordCount = wordCount; }
    public void setChapterCountDirect(Integer chapterCount) { this.chapterCount = chapterCount; }
    public void setSeriesNameDirect(String seriesName) { this.seriesName = seriesName; }
    public void setSeriesNumberDirect(BigDecimal seriesNumber) { this.seriesNumber = seriesNumber; }
    public void setTotalBooksDirect(Integer totalBooks) { this.totalBooks = totalBooks; }
    public void setCompletionStatusDirect(String completionStatus) { this.completionStatus = completionStatus; }
    public void setRatingDirect(BigDecimal rating) { this.rating = rating; }
}
