package com.unifiedmedia.cms.pipeline.core;

/**
 * 节点业务用途（PLUGIN-02A）— 稳定的业务/展示分类，封闭枚举。
 * <p>
 * <b>边界（重要）</b>：NodeKind 只表达节点的主要业务用途，供 UI 分类、能力摘要与
 * 注册期校验使用。<b>它不决定调度、重试、权限或任何运行时副作用</b> ——
 * 引擎不得出现 {@code if (kind == ...)} 的运行特例；仍参与运行语义的是遗留的

 * <p>
 * 与 {@link NodeType}（数据流角色：输入/处理/输出/流程控制）正交：
 * 例如一个 PROCESSING 节点可以是 PARSER、ENRICHER 或 TRANSFORMER。
 */
public enum NodeKind {

    /** 产生初始输入（如 FileSourceNode）。 */
    SOURCE("来源"),
    /** 从已有文件或内容解析结构与元数据（如 ChapterParserNode、EpubMetaParserNode）。 */
    PARSER("解析器"),
    /** 分析内容并生成推断结果；分类本身不提供或接入模型调用。 */
    ANALYZER("分析器"),
    /** 从外部数据源补充信息（如 JjwxcScraperNode、DoubanScraperNode）。 */
    ENRICHER("信息补全"),
    /** 把一种文件或数据转换成另一种（如 TxtToEpubNode）。 */
    TRANSFORMER("转换器"),
    /** 汇聚候选并形成确定资产（如 AssetAssemblerNode）。 */
    ASSEMBLER("资产组装"),
    /** 根据资产清单生成发布计划（如 PublicationPlannerNode）。 */
    PLANNER("发布规划"),
    /** 执行最终发布动作（如 AssetPublisherNode）。 */
    PUBLISHER("发布"),
    /** 流程控制、等待、路由等（如 RouterNode、WaitNode）。 */
    CONTROL("流程控制");

    private final String label;

    NodeKind(String label) {
        this.label = label;
    }

    /** 中文展示名（稳定文案；前端可用自身 i18n 覆盖，但不维护第二套语义）。 */
    public String getLabel() {
        return label;
    }
}
