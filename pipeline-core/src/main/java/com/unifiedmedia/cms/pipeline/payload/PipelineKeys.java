package com.unifiedmedia.cms.pipeline.payload;

/**
 * 管道键值契约 — 仅保留节点间有明确读写配对的临时数据总线键。
 */
public final class PipelineKeys {
    private PipelineKeys() {}

    /** @deprecated 使用沙盒文件 + VfsSaveCommand 替代 byte[] 传递 */
    @Deprecated
    public static final String CONVERTED_EPUB = "convertedEpubBytes";

    /** 沙盒中的 EPUB 文件（替代 CONVERTED_EPUB byte[] 传递，避免 OOM） */
    public static final String CONVERTED_EPUB_SANDBOX = "convertedEpubSandbox";

    /** @deprecated 使用 StorageRoutingService 动态路由替代硬编码路径 */
    @Deprecated
    public static final String TARGET_PATH = "targetPath";

    public static final String EXTRACTED_TEXT = "extractedText";
    public static final String SELECTED_RESULT = "selectedResult";
    public static final String ROUTER_CONDITION = "routerCondition";
    public static final String ROUTER_BRANCH = "routerBranch";

    /** 仲裁恢复模式：true=让 AI 处理元数据, false=跳过不补 */
    public static final String AI_REQUESTED = "aiRequested";
}
