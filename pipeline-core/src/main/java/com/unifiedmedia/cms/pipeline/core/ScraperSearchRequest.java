package com.unifiedmedia.cms.pipeline.core;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

/**
 * Base search request with common fields.
 * Plugins that need additional search parameters (e.g. ISBN for Douban,
 * jjwxcBookId for Jinjiang) should extend this class.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@SuperBuilder
public class ScraperSearchRequest {

    /** Free-text query for fuzzy search (fallback when structured fields are empty) */
    private String query;

    /** Asset title for precise matching */
    private String title;

    /** Author name */
    private String author;

    /** Publication year */
    private Integer year;

    /** Explicit external item ID for direct lookup on a bound source */
    private String externalId;
}
