package com.unifiedmedia.cms.pipeline.payload;

/**
 * 管道键值契约 — 仅保留节点间有明确读写配对的临时数据总线键。
 */
public final class PipelineKeys {
    private PipelineKeys() {}

    public static final String TARGET_PATH = "targetPath";
    public static final String EXTRACTED_TEXT = "extractedText";
    public static final String CONVERTED_EPUB = "convertedEpubBytes";
    public static final String SELECTED_RESULT = "selectedResult";
    public static final String ROUTER_CONDITION = "routerCondition";
    public static final String ROUTER_BRANCH = "routerBranch";
}
