package com.unifiedmedia.cms.pipeline.graph;

import java.util.List;
import java.util.Objects;

/**
 * 退役编排的只读历史数据模型；新运行使用固定业务计划，不再编译或执行图。
 * <p>
 * 外部 JSON 语义（严格反序列化见 {@link GraphCodecs}）：
 * <pre>{@code
 * {
 *   "schemaVersion": 2,
 *   "nodes": [ { "id": "reader", "typeId": "TxtDocumentReaderNode", "config": {} } ],
 *   "edges": [ { "id": "reader-to-parser", "sourceNodeId": "reader",
 *                "sourcePortId": "out_document", "targetNodeId": "parser",
 *                "targetPortId": "in_document" } ]
 * }
 * }</pre>
 * 结构不变量：schemaVersion 严格为 2；nodes/edges 非 null、无 null 元素。
 * 保留历史图的原始结构，仅用于历史读取和敏感字段清理，不赋予执行能力。
 * 防御性复制：输入集合复制，输出不可变视图。
 * {@code toString()} 只输出版本/节点数/边数，绝不输出 config。
 * 不依赖 Spring/JPA/PF4J。
 */
public final class GraphDefinitionV2 {

    /** 当前唯一受支持的 schema 版本。 */
    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_NODES = 2_048;
    public static final int MAX_EDGES = 16_384;

    private final int schemaVersion;
    private final List<GraphNodeV2> nodes;
    private final List<GraphEdgeV2> edges;

    public GraphDefinitionV2(int schemaVersion, List<GraphNodeV2> nodes, List<GraphEdgeV2> edges) {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "schemaVersion 必须严格为 " + SCHEMA_VERSION + "（收到: " + schemaVersion + "）");
        }
        Objects.requireNonNull(nodes, "nodes 不得为 null");
        Objects.requireNonNull(edges, "edges 不得为 null");
        if (nodes.size() > MAX_NODES || edges.size() > MAX_EDGES) {
            throw new IllegalArgumentException("图规模超过安全上限");
        }
        for (Object n : nodes) {
            Objects.requireNonNull(n, "nodes 不允许 null 元素");
        }
        for (Object e : edges) {
            Objects.requireNonNull(e, "edges 不允许 null 元素");
        }
        this.schemaVersion = schemaVersion;
        this.nodes = List.copyOf(nodes);
        this.edges = List.copyOf(edges);
    }

    public int schemaVersion() { return schemaVersion; }
    /** 不可变节点列表（保持构造顺序；顺序不影响编译确定性 —— 编译器按 ID 排序）。 */
    public List<GraphNodeV2> nodes() { return nodes; }
    public List<GraphEdgeV2> edges() { return edges; }

    /** 按 ID 查节点（线性；图规模小，无需索引）。 */
    public GraphNodeV2 nodeById(String nodeId) {
        for (GraphNodeV2 n : nodes) {
            if (n.id().equals(nodeId)) return n;
        }
        return null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GraphDefinitionV2 g)) return false;
        return schemaVersion == g.schemaVersion && nodes.equals(g.nodes) && edges.equals(g.edges);
    }

    @Override
    public int hashCode() {
        return Objects.hash(schemaVersion, nodes, edges);
    }

    @Override
    public String toString() {
        return "GraphDefinitionV2{schemaVersion=" + schemaVersion
                + ", nodeCount=" + nodes.size() + ", edgeCount=" + edges.size() + "}";
    }
}
