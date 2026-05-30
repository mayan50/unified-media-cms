package com.unifiedmedia.cms.pipeline.core;

/**
 * Scrape-specific status indicating the data outcome of a scraper node.
 * Stored alongside the general node execution status (NodeStatus).
 */
public enum ScrapeStatus {
    /** Scrape not yet started */
    PENDING,
    /** Scrape in progress */
    RUNNING,
    /** No matching results found */
    NO_DATA,
    /** Exactly one result found, auto-applied */
    SINGLE_RESULT,
    /** Multiple results found, requires human arbitration */
    MULTI_RESULT,
    /** User has manually selected a result from candidates */
    ARBITRATION_RESOLVED
}
