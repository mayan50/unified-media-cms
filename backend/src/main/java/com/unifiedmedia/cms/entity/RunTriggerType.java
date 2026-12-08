package com.unifiedmedia.cms.entity;

/**
 * Run 触发来源。
 * <p>
 * LEGACY 用于迁移脚本：为引入 PipelineRun 之前的历史 Task 补建归属 Run。
 */
public enum RunTriggerType {
    MANUAL,
    CRON,
    INTERVAL,
    WATCH,
    RECOVERY,
    LEGACY
}
