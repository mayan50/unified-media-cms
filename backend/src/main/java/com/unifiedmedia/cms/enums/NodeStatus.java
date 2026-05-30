package com.unifiedmedia.cms.enums;

/**
 * Mirrors {@link com.unifiedmedia.cms.pipeline.core.NodeStatus} for JPA entity use.
 */
public enum NodeStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    PENDING_ARBITRATION;

    public static NodeStatus fromString(String value) {
        if (value == null) return null;
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
