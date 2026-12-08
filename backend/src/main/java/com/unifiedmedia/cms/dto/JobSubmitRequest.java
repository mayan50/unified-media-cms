package com.unifiedmedia.cms.dto;

import lombok.Data;
import java.util.Map;
import java.util.UUID;

@Data
public class JobSubmitRequest {
    private String name;
    private UUID templateId;
    private Map<String, Object> inputPath;
    /** 源文件处理方式: NONE, COPY, MOVE, HARDLINK, SYMLINK */
    private String sourceFileAction;
    /** 触发模式: MANUAL, CRON, INTERVAL, WATCH */
    private String triggerMode;
    /** CRON 表达式（triggerMode=CRON 时必填） */
    private String cronExpression;
    /** 间隔秒数（triggerMode=INTERVAL 或 WATCH 时必填） */
    private Integer intervalSeconds;
    /** 触发器专用配置（WATCH 模式的 watchMode/debounceSeconds/includePattern 等） */
    private Map<String, Object> triggerConfig;
    /** ★ I-6：作业级配置覆盖，优先级高于系统全局配置 */
    private Map<String, Object> jobConfigs;
}
