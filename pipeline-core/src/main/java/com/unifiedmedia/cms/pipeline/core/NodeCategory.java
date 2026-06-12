package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 节点分类 — 标识节点的业务角色，供引擎调度逻辑判断。
 *
 * <p>GENERAL 为默认值，SCRAPER 标识刮削类节点。
 * 引擎根据此分类决定特殊处理逻辑（如手动覆盖跳过、单结果短路等）。
 */
@Getter
public enum NodeCategory {

    /** 通用节点（默认） */
    GENERAL("通用"),

    /** 刮削节点 — 从外部数据源获取元数据 */
    SCRAPER("刮削");

    private final String label;

    NodeCategory(String label) {
        this.label = label;
    }
}
