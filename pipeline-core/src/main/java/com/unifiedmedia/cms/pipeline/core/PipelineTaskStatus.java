package com.unifiedmedia.cms.pipeline.core;

/**
 * Status of a PipelineTask entity in the pipeline execution lifecycle.
 */
public enum PipelineTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    SKIPPED,
    PENDING_ARBITRATION
}
