package com.unifiedmedia.cms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

@Entity
@Table(name = "assets")
@Data
@EqualsAndHashCode(callSuper = true, exclude = {"tags", "categories"})
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Asset extends BaseTimedEntity {
    /** Manual system-owned reading flag; never an inferred reader progress or source metadata field. */
    @Column(name="reading_status",nullable=false,length=16)
    @Builder.Default
    private String readingStatus="none";

    @Column(name = "selected_content_version_id")
    private UUID selectedContentVersionId;

    @Column(name = "content_selection_manual", nullable = false)
    @Builder.Default
    private boolean contentSelectionManual = false;

    @Column(nullable = false, length = 500)
    private String title;

    /** Exact provenance of a newly created filename placeholder, not inferred from its text. */
    @Column(name = "title_provisional", nullable = false)
    @Builder.Default
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean titleProvisional = false;

    @Column(name = "media_type", nullable = false, length = 50)
    private String mediaType;

    @Column(name = "publish_year")
    private Integer publishYear;

    @JsonSerialize(using = VfsUriSerializer.class)
    @Column(name = "cover_url", columnDefinition = "text")
    private String coverUrl;

    @Transient
    private java.util.List<String> aliases;

    @Column(name = "original_title", length = 255)
    private String originalTitle;  // 原生外文名/英文名

    @Column(name = "tagline", columnDefinition = "TEXT")
    private String tagline;       // 一句话标语/经典名句（晋江组件用"一句话简介"填充此字段）

    @Column(columnDefinition = "TEXT")
    private String summary;

    @JsonIgnore
    @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @JoinTable(name = "asset_tags",
            joinColumns = @JoinColumn(name = "asset_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id"))
    @Builder.Default
    private Set<Tag> tags = new HashSet<>();

    @JsonIgnore
    @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @JoinTable(name = "asset_categories",
            joinColumns = @JoinColumn(name = "asset_id"),
            inverseJoinColumns = @JoinColumn(name = "category_id"))
    @Builder.Default
    private Set<Category> categories = new HashSet<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locked_fields", columnDefinition = "jsonb")
    @Builder.Default
    private Set<String> lockedFields = new HashSet<>();

    /** PLUGIN-03C 四.2：全本自动化锁 —— 开启后所有自动元数据更新（含自动封面替换）被阻止；人工不受限。 */
    @Column(name = "automation_locked", nullable = false)
    @Builder.Default
    private Boolean automationLocked = false;

    // ==================== Smart Setters (field-lock aware) ====================

    public void updateTitle(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("title"))) {
            this.title = v;
            this.titleProvisional = false;
        }
    }

    public void updateSummary(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("summary"))) this.summary = v;
    }

    public void updateCoverUrl(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("coverUrl"))) this.coverUrl = v;
    }

    /** 一句话标语/经典名句（晋江组件用"一句话简介"填充此字段） */
    public void updateTagline(String v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("tagline"))) this.tagline = v;
    }

    public void updatePublishYear(Integer v) {
        if (v != null && (lockedFields == null || !lockedFields.contains("publishYear"))) this.publishYear = v;
    }

    public boolean isFieldLocked(String fieldName) {
        return lockedFields != null && lockedFields.contains(fieldName);
    }
}
