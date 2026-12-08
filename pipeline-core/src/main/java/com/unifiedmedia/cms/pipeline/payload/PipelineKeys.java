package com.unifiedmedia.cms.pipeline.payload;

/**
 * 管道键值契约 — 仅保留节点间有明确读写配对的临时数据总线键。
 * <p>
 * 三轨制规约：此处的 key 仅用于第三轨（控制总线），
 * 即引擎策略配置和流控信号。文件产物走第二轨（端口），元数据走第一轨（AssetDraft 白板）。
 */
public final class PipelineKeys {
    /** Explicit formal-content jobs do not identify work by reading an original source. */
    public static final String INPUT_MODE = "pipeline.inputMode";
    public static final String INPUT_MODE_MANAGED_CONTENT = "MANAGED_CONTENT";
    private PipelineKeys() {}

    public static final String EXTRACTED_TEXT = "extractedText";

    public static final String SELECTED_RESULT = "selectedResult";
    public static final String ROUTER_CONDITION = "routerCondition";
    public static final String ROUTER_BRANCH = "routerBranch";

    /** 仲裁恢复模式：true=让 AI 处理元数据, false=跳过不补 */
    public static final String AI_REQUESTED = "aiRequested";

    /** 产品层来源标识；只用于运行记录/展示，不参与节点业务判断。 */
    public static final String PRODUCT_ID = "product.id";
    /** Product processing isolates pending metadata per task until formal ownership exists. */
    public static final String METADATA_PERSISTENCE_SCOPE = "metadata.persistenceScope";

    /** 成品公开配置快照。 */
    public static final String PRODUCT_OPTIONS = "product.options";
    /** A bound version metadata task, with no source file I/O. */
    public static final String INPUT_MODE_VERSION_METADATA = "VERSION_METADATA";
    public static final String INPUT_MODE_WORK_METADATA = "WORK_METADATA";

    /** 用户显式选择的输出存储节点；缺失表示继续使用 StorageRouting 自动路由。 */
    public static final String PREFERRED_OUTPUT_STORAGE_NODE_ID = "product.outputStorageNodeId";
    public static final String PREFERRED_OUTPUT_DIRECTORY = "product.outputDirectory";
    /** Explicit managed-resource destination frozen for an ordinary product run, not an input root. */
    public static final String MANAGED_RESOURCE_LOCATION = "resource.location";

    /** PLUGIN-01C：资产组装结果（AssetAssemblyOutcome；AssemblerNode → 执行层）。 */
    public static final String ASSEMBLY_OUTCOME = "assemblyOutcome";
}
