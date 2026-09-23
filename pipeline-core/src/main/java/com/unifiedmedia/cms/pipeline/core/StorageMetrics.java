package com.unifiedmedia.cms.pipeline.core;

/**
 * 存储节点容量指标 — 严禁持久化到数据库。
 * <p>
 * 真相源是文件系统（FileStore / Admin API），此对象仅作为运行时快照。
 */
public record StorageMetrics(
        long totalCapacity,       // 总容量（字节）
        long usedCapacity,        // 已用容量（字节）
        long availableCapacity    // 可用容量（字节）
) {
    /** 可用容量百分比（0~100） */
    public double availablePercent() {
        return totalCapacity > 0 ? (availableCapacity * 100.0 / totalCapacity) : 0;
    }

    /** 已用容量百分比（0~100） */
    public double usedPercent() {
        return totalCapacity > 0 ? (usedCapacity * 100.0 / totalCapacity) : 0;
    }
}
