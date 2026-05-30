package com.unifiedmedia.cms.enums;

/**
 * Mirrors {@link com.unifiedmedia.cms.pipeline.core.ScrapeStatus} for JPA entity use.
 * Stored alongside the general execution status to indicate data outcome of scraper nodes.
 */
public enum ScrapeStatus {
    PENDING,
    RUNNING,
    NO_DATA,
    SINGLE_RESULT,
    MULTI_RESULT,
    ARBITRATION_RESOLVED;

    public static ScrapeStatus fromString(String value) {
        if (value == null) return null;
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
