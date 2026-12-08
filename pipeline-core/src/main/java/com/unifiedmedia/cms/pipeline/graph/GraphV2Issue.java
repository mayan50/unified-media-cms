package com.unifiedmedia.cms.pipeline.graph;

import java.util.Objects;

/**
 * Graph V2 结构化编译问题（GRAPH-01A 九）— 稳定错误码 + 精确路径 + 用户可读消息。
 * <p>
 * 约束：message 面向前端用户（不含堆栈、不含配置原值/secret/完整 URL 查询）；
 * path 使用 {@code nodes[2].config.sourcePriority} / {@code edges[1].targetPortId} 风格；
 * 排序由 {@link GraphV2Issues} 统一（code → path 字典序，稳定可复现）。
 * 不可变值对象；不依赖 Spring/JPA/PF4J。
 */
public record GraphV2Issue(String code, Severity severity, String path, String message,
                           String nodeId, String edgeId) {

    public enum Severity { ERROR, WARNING }

    public GraphV2Issue {
        Objects.requireNonNull(code, "code 不能为 null");
        Objects.requireNonNull(severity, "severity 不能为 null");
        Objects.requireNonNull(path, "path 不能为 null");
        Objects.requireNonNull(message, "message 不能为 null");
    }

    /** 静态工厂：无节点/边关联。 */
    public static GraphV2Issue of(String code, Severity severity, String path, String message) {
        return new GraphV2Issue(code, severity, path, message, null, null);
    }

    /** 静态工厂：关联节点。 */
    public static GraphV2Issue node(String code, String path, String nodeId, String message) {
        return new GraphV2Issue(code, Severity.ERROR, path, message, nodeId, null);
    }

    /** 静态工厂：关联边。 */
    public static GraphV2Issue edge(String code, String path, String edgeId, String message) {
        return new GraphV2Issue(code, Severity.ERROR, path, message, null, edgeId);
    }
}
