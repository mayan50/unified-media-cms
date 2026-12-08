package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * PipelineRun — PipelineJob 的一次具体执行（DEV-03）。
 * <p>
 * 关系：PipelineJob 1 ─── N PipelineRun 1 ─── N PipelineTask 1 ─── N PipelineTaskNodeLog。
 * <p>
 * 固定整理与独立操作分别冻结 bookPlan / bookOperation；此后设置修改不影响本次运行。
 * 旧执行配置由 V72 清空；历史任务及处理记录保留，不参与新执行与恢复。
 */
@Entity
@Table(name = "pipeline_runs", indexes = {
        @Index(name = "idx_pipeline_runs_job_created", columnList = "job_id, created_at DESC"),
        @Index(name = "idx_pipeline_runs_status", columnList = "status")
})
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineRun extends BaseTimedEntity {

    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    /** 权威执行状态（Job.status 仅是其兼容投影） */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    @Builder.Default
    private PipelineRunStatus status = PipelineRunStatus.QUEUED;

    /** Exclusive worker identity. A running status alone is not an execution lease. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "execution_owner")
    private UUID executionOwner;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20)
    @Builder.Default
    private RunTriggerType triggerType = RunTriggerType.MANUAL;

    // ==================== 启动时的配置快照（不可变） ====================

    @JdbcTypeCode(SqlTypes.JSON)
    // Retired column, cleared by V72; new runs must not write it.
    @Column(name = "graph_definition_snapshot", columnDefinition = "jsonb")
    private Map<String, Object> graphDefinitionSnapshot;

    // Retired compiled configuration, cleared by V72.
    @Column(name = "compiled_plan_snapshot", columnDefinition = "jsonb")
    private Map<String, Object> compiledPlanSnapshot;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name="book_plan",columnDefinition="jsonb")
    private Map<String,Object> bookPlan;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name="book_operation",columnDefinition="jsonb")
    private Map<String,Object> bookOperation;

    /** LIBRARY-01（V93）：库扫描请求快照（含 internalJobId），启动时从 Job 冻结，执行不可变。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name="library_scan_request_snapshot",columnDefinition="jsonb")
    private Map<String,Object> libraryScanRequestSnapshot;

    @Column(name = "input_storage_node_id_snapshot")
    private UUID inputStorageNodeIdSnapshot;

    @Column(name = "input_path_snapshot", columnDefinition = "text")
    private String inputPathSnapshot;

    @Column(name = "source_file_action_snapshot", length = 20)
    private String sourceFileActionSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "job_configs_snapshot", columnDefinition = "jsonb")
    private Map<String, Object> jobConfigsSnapshot;

    // ==================== 时间与结果 ====================

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    /** 取消请求时间（DEV-06A）：进入 CANCELLING 的时间点；无取消请求时为 NULL。
     *  列类型 timestamp 与 started_at/finished_at 一致。 */
    @Column(name = "cancel_requested_at")
    private LocalDateTime cancelRequestedAt;

    /** varchar(255)：与 DEV-03 迁移脚本列定义一致；长异常信息由失败路径截断 */
    @Column(name = "error_message", length = 255)
    private String errorMessage;

    /** 状态流转原因（如"服务重启中断"），供审计展示 */
    @Column(name = "status_message", columnDefinition = "TEXT")
    private String statusMessage;
}
