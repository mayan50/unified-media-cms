package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "pipeline_jobs")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineJob extends BaseTimedEntity {

    @Column(length = 200)
    private String name;

    @Column(name = "template_id")
    private UUID templateId;

    @Column(nullable = false, length = 50)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @JdbcTypeCode(SqlTypes.JSON)
    // GRAPH-01B：Graph V2 快照（创建时独立副本；raw Map 仅持久化适配层）。
    @Column(name = "graph_definition", columnDefinition = "jsonb")
    private Map<String, Object> graphDefinition;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="book_request",columnDefinition="jsonb")
    private Map<String,Object> bookRequest;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name="book_operation",columnDefinition="jsonb")
    private Map<String,Object> bookOperation;

    /**
     * LIBRARY-01 作业整合（V93）：资源库扫描/整理的提交请求——提交时冻结，
     * 携带 internalJobId（library_scan_jobs 行，作为逐项处理检查点存储）。
     * 与 bookRequest/bookOperation 互斥；执行分支见 PipelineJobService.executeRunInternal。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name="library_scan_request",columnDefinition="jsonb")
    private Map<String,Object> libraryScanRequest;

    @Column(name = "input_storage_node_id")
    private UUID inputStorageNodeId;

    @Column(name = "input_path", columnDefinition = "text")
    private String inputPathText;

    @Column(name = "source_file_action", length = 20)
    @Builder.Default
    private String sourceFileAction = "NONE";

    // ==================== 触发器字段 ====================

    @Column(name = "trigger_mode", length = 20)
    @Builder.Default
    private String triggerMode = "MANUAL";

    @Column(name = "trigger_enabled")
    @Builder.Default
    private Boolean triggerEnabled = true;

    @Column(name = "cron_expression", length = 60)
    private String cronExpression;

    @Column(name = "interval_seconds")
    private Integer intervalSeconds;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "trigger_config", columnDefinition = "jsonb")
    private Map<String, Object> triggerConfig;

    @Column(name = "last_triggered_at")
    private Instant lastTriggeredAt;

    @Column(name = "next_triggered_at")
    private Instant nextTriggeredAt;

    // ==================== 作业级配置覆盖 ====================

    /**
     * ★ I-6：作业级配置覆盖。
     * <p>
     * 配置优先级：jobConfigs > 系统全局配置(settingsService) > 代码默认值。
     * 当前支持的配置项：
     * - executionMode: "serial" | "parallel"（覆盖系统级执行模式）
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "job_configs", columnDefinition = "jsonb")
    private Map<String, Object> jobConfigs;
}
