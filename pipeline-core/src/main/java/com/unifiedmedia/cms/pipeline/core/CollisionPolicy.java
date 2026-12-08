package com.unifiedmedia.cms.pipeline.core;

/**
 * 碰撞策略 — 当同一资产下出现同角色的多个文件时，决定如何处理冲突。
 * <p>
 * 绑定在 {@link AssetRole} 枚举上，消灭 VfsSaveExecutor 中的硬编码 if/else。
 */
public enum CollisionPolicy {
    /** 严格覆盖（Last Write Wins）— 后执行的节点产出直接覆盖前者的文件和数据库记录 */
    OVERWRITE,
    /** 共存并降级 — 多份文件同时保留，最新产出标记为主文件(isPrimary=true)，历史产出降级为备用 */
    DEMOTE
}
