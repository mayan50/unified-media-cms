package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

@Entity
// Flyway owns uk_task_run_filepath: hashes the complete path to support long resource addresses.
@Table(name = "pipeline_tasks")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineTask extends BaseTimedEntity {
    /** Fixed workflow facts, recorded at actual domain completion boundaries. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="organization_outcome",columnDefinition="jsonb")
    private java.util.Map<String,Object> organizationOutcome;
    /** Presentation only; never changes the actual input locator or frozen configuration. */
    @Transient
    private String displayFileName;
    /** Current arbitration step, not the last successfully completed sibling. */
    @Transient
    private String pendingNodeLabel;
    /** User confirmation belongs to this exact attempt/outcome, never the mutable work. */
    @Transient
    private Warning warning;
    public record Warning(String fingerprint, java.time.LocalDateTime acknowledgedAt) {}

    /** Safe observed bibliography per attempt; not the mutable work or execution context. */
    @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="result_snapshots",columnDefinition="jsonb")
    private java.util.Map<String,java.util.Map<String,Object>> resultSnapshots;

    @com.fasterxml.jackson.annotation.JsonProperty("resultSummary")
    public java.util.Map<String,Object> getResultSummary() {
        return resultSnapshots == null || currentAttemptNo == null ? null
                : resultSnapshots.get(String.valueOf(currentAttemptNo));
    }

    /**
     * 兼容保留：Job 归属仍用于旧查询与 WS 事件；
     * 执行归属的权威字段是 {@link #runId}（DEV-03）。
     */
    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    /**
     * 所属 Run（DEV-03）— 执行归属的权威字段。
     * 同一 Job 的不同 Run 允许相同路径；同一 Run 内 (run_id, file_path) 唯一。
     * DB-01 后不兼容旧 Task；新记录必须始终归属一个 Run。
     */
    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "file_path", columnDefinition = "text")
    private String filePath;

    @Column(name = "asset_id")
    private UUID assetId;

    /** Live owned version; deletion clears this pointer but retains its safe identity snapshot. */
    @Column(name="content_version_id")
    private UUID contentVersionId;

    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="content_version_snapshot",columnDefinition="jsonb")
    private java.util.Map<String,Object> contentVersionSnapshot;

    /** Mutable, task-owned bibliography staging before an edition exists. Never body/credentials. */
    @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="working_metadata",columnDefinition="jsonb")
    private java.util.Map<String,Object> workingMetadata;

    /** Complete bytes consumed by the current organization input, not work identity. */
    @Column(name="input_content_hash",length=64)
    private String inputContentHash;

    /** Prior input ownership remains diagnostic history when this task reads new bytes. */
    @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="input_history",columnDefinition="jsonb")
    private java.util.List<java.util.Map<String,Object>> inputHistory;

    @Column(nullable = false, length = 50)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "scrape_status", length = 20)
    private String scrapeStatus;

    /**
     * 续跑凭据：只有"用户提交了当前等待阶段的裁决"才写入（{@code {"id","waitingKind"}}），
     * 执行接管时消费、进入下一等待阶段时失效。它回答的是"这一次等待被确认了吗、被领走了吗"，
     * 而不是"任务行看起来变没变" —— 因此不参与任何基于时间戳/尝试号的推断。
     * 生命周期由 {@link com.unifiedmedia.cms.service.ResumeCredential} 独占维护。
     * 属于服务端执行授权，不进入任何对外 JSON（前端只看得到状态与等待阶段）。
     */
    @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="resume_request",columnDefinition="jsonb")
    private java.util.Map<String,Object> resumeRequest;

    /** 只读投影：当前待裁决阶段的用户选择已保存，正等待同 Run 在途任务结束后自动续跑。 */
    @com.fasterxml.jackson.annotation.JsonProperty("resumeQueued")
    public boolean isResumeQueued() {
        return com.unifiedmedia.cms.service.RunResumeHandover.awaitsResume(this);
    }

    /** 仲裁跳过时是否请求 AI 补全元数据（skip=false, ai=true） */
    @Column(name = "ai_requested")
    @Builder.Default
    private Boolean aiRequested = false;

    @Column(name = "last_completed_node", length = 100)
    private String lastCompletedNode;

    /**
     * 实例级完成检查点（DEV-05）：最后完成的 DAG 图节点实例 ID。
     * 仅 SUCCESS/WARN 节点更新；resume / node retry 优先按此定位继续点，
     * LEGACY 旧数据回退 lastCompletedNode（同名多实例时拒绝猜测）。
     */
    @Column(name = "last_completed_node_id", length = 100)
    private String lastCompletedNodeId;

    /**
     * 当前执行轮次号（DEV-05.1 持久化）：初始执行 = 1；Task retry / resume /
     * node retry 在持有 Task 行锁的事务内递增。此前该值经由内存 Map 在
     * activate 与 worker 线程间交接（竞态 + 进程重启丢失），现持久化到 Task 行，
     * worker 直接读取。正数由数据库 CHECK 约束兜底。
     */
    @Column(name = "current_attempt_no", nullable = false)
    @Builder.Default
    private Integer currentAttemptNo = 1;

    /** varchar(255)：与 DEV-03 迁移脚本列定义一致；长异常信息由失败路径截断 */
    @Column(name = "error_message", length = 255)
    private String errorMessage;

    /** Historical rows also cross the same safe diagnostic boundary on reads. */
    public String getErrorMessage() {
        return com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(errorMessage);
    }

    /** PLUGIN-03B 五：任务级来源裁决模式（NONE / SKIP_ALL 显式枚举，不靠空值猜测） */
    @Column(name = "source_arbitration_mode", nullable = false, length = 16)
    @Builder.Default
    private String sourceArbitrationMode = "NONE";
}
