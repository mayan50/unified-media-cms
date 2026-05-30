package com.unifiedmedia.cms.enums;

/**
 * Mirrors {@link com.unifiedmedia.cms.pipeline.core.TaskStatus} for JPA entity use.
 */
public enum TaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    PENDING_ARBITRATION;

    public static TaskStatus fromString(String value) {
        if (value == null) return null;
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
