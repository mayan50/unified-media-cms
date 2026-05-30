package com.unifiedmedia.cms.pipeline.core;

/**
 * Status of an individual pipeline node execution.
 */
public enum NodeStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    NO_DATA
}
