package com.unifiedmedia.cms.pipeline.core;

/**
 * 后置数据库写库策略 — 物理落盘后写入对应的数据库表。
 * <p>
 * 实现类由 Spring 自动收集，VfsSaveExecutor 通过 {@link #supports(TargetEntityType)} 路由。
 * <p>
 * 新增数据库表只需新增实现类，核心代码零改动。
 */
public interface VfsDbHandler {

    /**
     * 判断本处理器是否支持给定的目标实体类型。
     *
     * @param targetEntity 指令中的目标实体类型
     * @return true 表示本处理器可以处理
     */
    boolean supports(TargetEntityType targetEntity);

    /**
     * 将物理落盘后的文件信息写入数据库。
     *
     * @param cmd                原始落盘指令
     * @param savedPhysicalFile 物理落盘后的文件信息
     * @param context           任务上下文（提供 assetId 等元数据）
     */
    void saveRecord(VfsSaveCommand cmd, VfsFile savedPhysicalFile, TaskContext context);
}
