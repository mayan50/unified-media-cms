package com.unifiedmedia.cms.pipeline.graph;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Graph V2 边（GRAPH-01A）— 显式端口级连线，无 default 广播、无端口省略。
 * <p>
 * 结构不变量：五字段全部非空白且合法；保留历史连线而不再提供编译执行能力。
 * 无 sourceHandle/targetHandle 同义字段（模型只有 sourcePortId/targetPortId 一套）。
 * 本类仅用于历史读取，不查询插件或验证执行连线。
 * {@code toString()} 只输出五个标识字段。
 */
public final class GraphEdgeV2 {

    /** 边 ID 规则：与节点实例 ID 同风格。 */
    public static final Pattern EDGE_ID_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    /** 端口 ID 规则：与 PortDef 一致（小写开头，小写/数字/下划线，2–64）。 */
    public static final Pattern PORT_ID_PATTERN = Pattern.compile("[a-z][a-z0-9_]{1,63}");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");

    private final String id;
    private final String sourceNodeId;
    private final String sourcePortId;
    private final String targetNodeId;
    private final String targetPortId;

    public GraphEdgeV2(String id, String sourceNodeId, String sourcePortId,
                       String targetNodeId, String targetPortId) {
        this.id = validate(id, "edge ID", EDGE_ID_PATTERN);
        this.sourceNodeId = validate(sourceNodeId, "sourceNodeId", GraphNodeV2.NODE_ID_PATTERN);
        this.sourcePortId = validate(sourcePortId, "sourcePortId", PORT_ID_PATTERN);
        this.targetNodeId = validate(targetNodeId, "targetNodeId", GraphNodeV2.NODE_ID_PATTERN);
        this.targetPortId = validate(targetPortId, "targetPortId", PORT_ID_PATTERN);
    }

    private static String validate(String value, String field, Pattern pattern) {
        if (value == null || !pattern.matcher(value).matches() || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException(
                    "图边 " + field + " 非法：空白/格式不符/含控制字符（规则: " + pattern.pattern() + "）");
        }
        return value;
    }

    public String id() { return id; }
    public String sourceNodeId() { return sourceNodeId; }
    public String sourcePortId() { return sourcePortId; }
    public String targetNodeId() { return targetNodeId; }
    public String targetPortId() { return targetPortId; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GraphEdgeV2 e)) return false;
        return id.equals(e.id) && sourceNodeId.equals(e.sourceNodeId)
                && sourcePortId.equals(e.sourcePortId)
                && targetNodeId.equals(e.targetNodeId)
                && targetPortId.equals(e.targetPortId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, sourceNodeId, sourcePortId, targetNodeId, targetPortId);
    }

    @Override
    public String toString() {
        return "GraphEdgeV2{id=" + id + ", " + sourceNodeId + "." + sourcePortId
                + " -> " + targetNodeId + "." + targetPortId + "}";
    }
}
