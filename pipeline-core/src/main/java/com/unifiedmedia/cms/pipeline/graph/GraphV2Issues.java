package com.unifiedmedia.cms.pipeline.graph;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Graph V2 编译问题集合工具（GRAPH-01A 九）— 稳定排序（code → path → nodeId → edgeId
 * 全字典序，null 排前），保证同一图 + 同一 Registry 快照产出顺序可复现。
 */
public final class GraphV2Issues {

    private GraphV2Issues() {
    }

    private static final Comparator<GraphV2Issue> STABLE_ORDER =
            Comparator.comparing(GraphV2Issue::code)
                    .thenComparing(GraphV2Issue::path)
                    .thenComparing(i -> i.nodeId() == null ? "" : i.nodeId())
                    .thenComparing(i -> i.edgeId() == null ? "" : i.edgeId());

    /** 返回按稳定顺序排列的新列表（不修改输入）。 */
    public static List<GraphV2Issue> sorted(List<GraphV2Issue> issues) {
        List<GraphV2Issue> copy = new ArrayList<>(issues);
        copy.sort(STABLE_ORDER);
        return List.copyOf(copy);
    }
}
