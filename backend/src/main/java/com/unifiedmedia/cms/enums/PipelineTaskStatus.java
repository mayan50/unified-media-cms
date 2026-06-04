package com.unifiedmedia.cms.enums;

/**
 * Mirrors {@link com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus} for JPA entity use.
 */
public enum PipelineTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    PENDING_ARBITRATION;

    public static PipelineTaskStatus fromString(String value) {
        if (value == null) return null;
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
