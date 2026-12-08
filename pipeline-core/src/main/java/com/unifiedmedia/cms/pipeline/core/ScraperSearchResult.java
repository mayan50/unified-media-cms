package com.unifiedmedia.cms.pipeline.core;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Unified search result matching the asset data model.
 * Contains source metadata plus AssetDraft and MediaDetailDraft so
 * results can be rendered with existing UI components and applied
 * through the Synchronizer chain without additional field mapping.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ScraperSearchResult {

    /** Source identifier (e.g. "jjwxc", "douban") */
    private String source;

    /** External ID from the source site (e.g. douban subject ID, jjwxc book ID) */
    private String externalId;

    /** URL to the source page */
    private String externalUrl;

    /** Core asset data — title, summary, coverUrl, creators, tags, etc. */
    private AssetDraft assetDraft;

    /** Type-specific detail — BookDetailDraft for books, etc. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "@type", defaultImpl = BookDetailDraft.class)
    @JsonSubTypes({
        @JsonSubTypes.Type(value = BookDetailDraft.class, name = "book")
    })
    private MediaDetailDraft detailDraft;

    /** Additional source-specific data not captured by standard drafts */
    private Map<String, String> extraData;
    /** Safe provider diagnostics, not metadata to adopt into the work. */
    private List<String> warnings = List.of();

    public ScraperSearchResult(String source,String externalId,String externalUrl,AssetDraft assetDraft,
                               MediaDetailDraft detailDraft,Map<String,String> extraData) {
        this.source=source;this.externalId=externalId;this.externalUrl=externalUrl;
        this.assetDraft=assetDraft;this.detailDraft=detailDraft;this.extraData=extraData;
    }
}
