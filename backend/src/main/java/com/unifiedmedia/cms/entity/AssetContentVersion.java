package com.unifiedmedia.cms.entity;

import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.UUID;

/** Owns one normalized document and its hash-bound chapters; never stores body text. */
@Entity
@Table(name="asset_content_versions")
@Getter @Setter @SuperBuilder @NoArgsConstructor @AllArgsConstructor
public class AssetContentVersion extends BaseTimedEntity implements BookMetadataAccess {
    @Column(name="asset_id", nullable=false) private UUID assetId;
    @Version @Column(name="row_version") private long rowVersion;
    @Column(name="document_file_id", nullable=false) private UUID documentFileId;
    @Column(name="content_hash", length=64, nullable=false) private String contentHash;
    /** Immutable first-registration evidence; manual metadata updates never change it. */
    @Column(name="registration_hash", length=64, updatable=false) private String registrationHash;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="registration_identity", columnDefinition="jsonb", updatable=false)
    private java.util.Map<String,Object> registrationIdentity;
    @Column(name="logical_name", columnDefinition="text", nullable=false) private String logicalName;
    @Column(name="edition", columnDefinition="text") private String edition;
    @Column(name="source_format", length=50, nullable=false) private String sourceFormat;
    @Column(name="charset_name", length=100, nullable=false) private String charsetName;
    @Column(name="line_count", nullable=false) private int lineCount;
    @Column(name="non_whitespace_char_count", nullable=false) private int nonWhitespaceCharCount;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="chapter_catalog", columnDefinition="jsonb", nullable=false)
    private ChapterCatalog chapterCatalog;
    /** A body belongs to exactly one work; all its bibliographic data lives there. */
    @ManyToOne(fetch=FetchType.EAGER)
    @JoinColumn(name="asset_id",referencedColumnName="asset_id",insertable=false,updatable=false,nullable=false)
    private BookWorkMetadata metadata;

    /** Optimistic token covers both immutable-body ownership and shared metadata changes. */
    public long getRowVersion() { return Math.addExact(rowVersion,metadata==null?0:metadata.getRowVersion()); }
    public long getBodyRowVersion() { return rowVersion; }
    private BookWorkMetadata metadataForWrite() {
        if(metadata==null) { metadata=new BookWorkMetadata();metadata.setAssetId(assetId); }
        return metadata;
    }
    public java.util.List<String> getAliases() { return metadata==null?java.util.List.of():metadata.getAliases(); }
    public void setAliases(java.util.List<String> value) { metadataForWrite().setAliases(value); }
    public String getTitleOverride() { return metadata==null?null:metadata.getTitle(); }
    public void setTitleOverride(String value) { metadataForWrite().setTitle(value); }
    public String getSummaryOverride() { return metadata==null?null:metadata.getSummary(); }
    public void setSummaryOverride(String value) { metadataForWrite().setSummary(value); }
    public String getOriginalTitle() { return metadata==null?null:metadata.getOriginalTitle(); }
    public void setOriginalTitle(String value) { metadataForWrite().setOriginalTitle(value); }
    public String getOriginalSummary() { return metadata==null?null:metadata.getOriginalSummary(); }
    public void setOriginalSummary(String value) { metadataForWrite().setOriginalSummary(value); }
    public java.util.List<String> getCountries() { return metadata==null?java.util.List.of():metadata.getCountries(); }
    public void setCountries(java.util.List<String> value) { metadataForWrite().setCountries(value); }
    public String getAgeRating() { return metadata==null?null:metadata.getAgeRating(); }
    public void setAgeRating(String value) { metadataForWrite().setAgeRating(value); }
    public java.util.List<String> getPublishers() { return metadata==null?java.util.List.of():metadata.getPublishers(); }
    public void setPublishers(java.util.List<String> value) { metadataForWrite().setPublishers(value); }
    public String getTagline() { return metadata==null?null:metadata.getTagline(); }
    public void setTagline(String value) { metadataForWrite().setTagline(value); }
    public Integer getPublishYear() { return metadata==null?null:metadata.getPublishYear(); }
    public void setPublishYear(Integer value) { metadataForWrite().setPublishYear(value); }
    public java.util.List<String> getAuthors() { return metadata==null?java.util.List.of():metadata.getAuthors(); }
    public void setAuthors(java.util.List<String> value) { metadataForWrite().setAuthors(value); }
    public String getSubtitle() { return metadata==null?null:metadata.getSubtitle(); }
    public void setSubtitle(String value) { metadataForWrite().setSubtitle(value); }
    public String getSeriesName() { return metadata==null?null:metadata.getSeriesName(); }
    public void setSeriesName(String value) { metadataForWrite().setSeriesName(value); }
    public java.math.BigDecimal getSeriesNumber() { return metadata==null?null:metadata.getSeriesNumber(); }
    public void setSeriesNumber(java.math.BigDecimal value) { metadataForWrite().setSeriesNumber(value); }
    public Integer getTotalBooks() { return metadata==null?null:metadata.getTotalBooks(); }
    public void setTotalBooks(Integer value) { metadataForWrite().setTotalBooks(value); }
    public java.math.BigDecimal getRating() { return metadata==null?null:metadata.getRating(); }
    public void setRating(java.math.BigDecimal value) { metadataForWrite().setRating(value); }
    public java.util.Map<String,Object> getExtraData() { return metadata==null?java.util.Map.of():metadata.getExtraData(); }
    public void setExtraData(java.util.Map<String,Object> value) { metadataForWrite().setExtraData(value); }
    public java.util.Set<Tag> getTags() { return metadata==null?java.util.Set.of():metadata.getTags(); }
    public void setTags(java.util.Set<Tag> value) { metadataForWrite().setTags(value); }
    public java.util.Set<Category> getCategories() { return metadata==null?java.util.Set.of():metadata.getCategories(); }
    public void setCategories(java.util.Set<Category> value) { metadataForWrite().setCategories(value); }
    public java.util.List<Contributor> getContributors() { return metadata==null?java.util.List.of():metadata.getContributors(); }
    public void setContributors(java.util.List<Contributor> value) { metadataForWrite().setContributors(value); }
    public java.util.List<Identifier> getExternalIdentifiers() { return metadata==null?java.util.List.of():metadata.getExternalIdentifiers(); }
    public void setExternalIdentifiers(java.util.List<Identifier> value) { metadataForWrite().setExternalIdentifiers(value); }
    public UUID getCoverAttachmentId() { return metadata==null?null:metadata.getCoverAttachmentId(); }
    public void setCoverAttachmentId(UUID value) { metadataForWrite().setCoverAttachmentId(value); }
    public java.util.Set<String> getLockedFields() { return metadata==null?java.util.Set.of():metadata.getLockedFields(); }
    public void setLockedFields(java.util.Set<String> value) { metadataForWrite().setLockedFields(value); }
    public String getPublisher() { return metadata==null?null:metadata.getPublisher(); }
    public void setPublisher(String value) { metadataForWrite().setPublisher(value); }
    public String getLanguage() { return metadata==null?null:metadata.getLanguage(); }
    public void setLanguage(String value) { metadataForWrite().setLanguage(value); }
    public String getTranslator() { return metadata==null?null:metadata.getTranslator(); }
    public void setTranslator(String value) { metadataForWrite().setTranslator(value); }
    public String getIsbn() { return metadata==null?null:metadata.getIsbn(); }
    public void setIsbn(String value) { metadataForWrite().setIsbn(value); }
    public String getPublishedDate() { return metadata==null?null:metadata.getPublishedDate(); }
    public void setPublishedDate(String value) { metadataForWrite().setPublishedDate(value); }
    public Integer getPages() { return metadata==null?null:metadata.getPages(); }
    public void setPages(Integer value) { metadataForWrite().setPages(value); }
    public String getCompletionStatus() { return metadata==null?null:metadata.getCompletionStatus(); }
    public void setCompletionStatus(String value) { metadataForWrite().setCompletionStatus(value); }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Contributor(
            String name,
            String role,
            String character,
            java.util.Map<String, String> externalIds,
            String avatar,
            String profileUrl) {
        public Contributor(String name, String role) {
            this(name, role, null, null, null, null);
        }
        @Override public String toString() { return "VersionContributor{metadata=***}"; }
    }
    public record Identifier(String source, String identifier, String url, java.util.Map<String,Object> metadata) {
        @Override public String toString() { return "VersionIdentifier{metadata=***}"; }
    }
    @Override public String toString() { return "AssetContentVersion{body=***, chapters=***, metadata=shared}"; }
}
