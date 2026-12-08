package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.*;

/** One bibliographic authority per independently managed work, never per body. */
@Entity @Table(name="book_work_metadata")
@Getter @Setter @NoArgsConstructor
public class BookWorkMetadata implements BookMetadataAccess {
    @Id @Column(name="asset_id") private UUID assetId;
    @Version @Column(name="row_version",nullable=false) private long rowVersion;
    @Column(columnDefinition="text") private String title;
    @Column(columnDefinition="text") private String summary;
    @Column(name="original_title",columnDefinition="text") private String originalTitle;
    @Column(name="original_summary",columnDefinition="text") private String originalSummary;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="countries",columnDefinition="jsonb",nullable=false)
    private List<String> countries=new ArrayList<>();
    @Column(name="age_rating",columnDefinition="text") private String ageRating;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="publishers",columnDefinition="jsonb",nullable=false)
    private List<String> publishers=new ArrayList<>();
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="aliases",columnDefinition="jsonb",nullable=false)
    private List<String> aliases=new ArrayList<>();
    @Column(columnDefinition="text") private String tagline;
    @Column(name="publish_year") private Integer publishYear;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition="jsonb",nullable=false)
    private List<String> authors=new ArrayList<>();
    @Column(columnDefinition="text") private String subtitle;
    @Column(name="series_name",columnDefinition="text") private String seriesName;
    @Column(name="series_number",columnDefinition="numeric") private java.math.BigDecimal seriesNumber;
    @Column(name="total_books") private Integer totalBooks;
    @Column(columnDefinition="numeric") private java.math.BigDecimal rating;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="extra_data",columnDefinition="jsonb",nullable=false)
    private Map<String,Object> extraData=new LinkedHashMap<>();
    @ManyToMany @JoinTable(name="book_work_tags",joinColumns=@JoinColumn(name="asset_id"),inverseJoinColumns=@JoinColumn(name="tag_id"))
    private Set<Tag> tags=new LinkedHashSet<>();
    @ManyToMany @JoinTable(name="book_work_categories",joinColumns=@JoinColumn(name="asset_id"),inverseJoinColumns=@JoinColumn(name="category_id"))
    private Set<Category> categories=new LinkedHashSet<>();
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition="jsonb",nullable=false)
    private List<AssetContentVersion.Contributor> contributors=new ArrayList<>();
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="external_identifiers",columnDefinition="jsonb",nullable=false)
    private List<AssetContentVersion.Identifier> externalIdentifiers=new ArrayList<>();
    @Column(name="cover_attachment_id") private UUID coverAttachmentId;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name="locked_fields",columnDefinition="jsonb",nullable=false)
    private Set<String> lockedFields=new LinkedHashSet<>();
    @Column(columnDefinition="text") private String publisher;
    @Column(columnDefinition="text") private String language;
    @Column(columnDefinition="text") private String translator;
    @Column(columnDefinition="text") private String isbn;
    @Column(name="published_date",columnDefinition="text") private String publishedDate;
    private Integer pages;
    @Column(name="completion_status",columnDefinition="text") private String completionStatus;
    public String getTitleOverride() { return title; }
    public void setTitleOverride(String value) { title=value; }
    public String getSummaryOverride() { return summary; }
    public void setSummaryOverride(String value) { summary=value; }
    @Override public String toString() { return "BookWorkMetadata{metadata=***}"; }
}
