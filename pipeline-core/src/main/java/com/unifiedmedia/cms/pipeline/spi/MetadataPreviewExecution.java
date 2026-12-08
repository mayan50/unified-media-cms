package com.unifiedmedia.cms.pipeline.spi;

/** Host-provided scope for explicit read-only extraction, without inventing a persisted run/task. */
public record MetadataPreviewExecution(AiCapability.Context context, AiMetadataMemo memo) {
    public MetadataPreviewExecution {
        if(context==null||context.runId()!=null||context.taskId()!=null||memo==null)
            throw new IllegalArgumentException("Invalid metadata preview scope");
    }
}
