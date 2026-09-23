package com.unifiedmedia.cms.pipeline.core;

/**
 * Marker interface for pipeline nodes that write/convert data to the system.
 * Used by the resume logic to determine whether the pipeline needs to re-run
 * after a manual scrape operation.
 *
 * Examples: ArchiveNode (writes files to storage), FormatConverterNode (converts formats then archives).
 */
public interface DataWriterNode {
}
