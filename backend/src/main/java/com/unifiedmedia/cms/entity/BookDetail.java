package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Entity
@Table(name = "book_details")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class BookDetail extends BaseTimedEntity implements MediaDetail {

    @Column(name = "asset_id", unique = true)
    private UUID assetId;

    private String subtitle;
    private String publisher;

    @Column(name = "published_date", columnDefinition = "DATE")
    private LocalDate publishedDate;

    private String language;

    private Integer pages;

    @Column(name = "series_name")
    private String seriesName;

    @Column(name = "series_number")
    private BigDecimal seriesNumber;

    @Column(name = "total_books")
    private Integer totalBooks;

    @Column(name = "word_count")
    private Long wordCount;

    @Column(name = "chapter_count")
    private Integer chapterCount;

    @Column(name = "completion_status", length = 20)
    private String completionStatus;

    @Column(columnDefinition = "DECIMAL(3,1)")
    private BigDecimal rating;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locked_fields", columnDefinition = "jsonb")
    @Builder.Default
    private Set<String> lockedFields = new HashSet<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "extra_data", columnDefinition = "jsonb")
    @Builder.Default
    private Map<String, Object> extraData = new HashMap<>();

    // ==================== Smart Setters ====================

    public void updateSubtitle(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("subtitle"))) this.subtitle = v;
    }

    public void updatePublisher(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("publisher"))) this.publisher = v;
    }

    public void updateLanguage(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("language"))) this.language = v;
    }

    public void updateCompletionStatus(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("completionStatus"))) this.completionStatus = v;
    }

    public void updateSeriesName(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("seriesName"))) this.seriesName = v;
    }

    public void updatePages(Integer v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("pages"))) this.pages = v;
    }

    public void updateWordCount(Long v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("wordCount"))) this.wordCount = v;
    }

    public void updateChapterCount(Integer v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("chapterCount"))) this.chapterCount = v;
    }

    public void updateSeriesNumber(BigDecimal v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("seriesNumber"))) this.seriesNumber = v;
    }

    public void updateTotalBooks(Integer v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("totalBooks"))) this.totalBooks = v;
    }

    public void updateRating(BigDecimal v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("rating"))) this.rating = v;
    }

    public void updatePublishedDate(LocalDate v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("publishedDate"))) this.publishedDate = v;
    }

    public boolean isFieldLocked(String fieldName) {
        return lockedFields != null && lockedFields.contains(fieldName);
    }
}
