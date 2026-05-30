package com.unifiedmedia.cms.pipeline.core;

/**
 * Status of a Task entity in the pipeline execution lifecycle.
 */
public enum TaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    PENDING_ARBITRATION
}
