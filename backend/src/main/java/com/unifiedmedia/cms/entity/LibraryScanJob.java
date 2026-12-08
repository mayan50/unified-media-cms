package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.*;

/** 按库执行的扫描/入库/恢复任务记账，复用既有任务状态口径，不另建消息平台。 */
@Entity
@Table(name = "library_scan_jobs")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LibraryScanJob extends BaseTimedEntity {

    @Column(name = "library_id", nullable = false)
    private UUID libraryId;

    /** MANUAL / RESCAN / RESTORE。 */
    @Column(name = "trigger_kind", nullable = false, length = 24)
    private String triggerKind;

    @Column(name = "source_node_id")
    private UUID sourceNodeId;

    @Column(name = "source_root", columnDefinition = "text")
    private String sourceRoot;

    @Column(name = "target_node_id")
    private UUID targetNodeId;

    @Column(name = "target_root", columnDefinition = "text")
    private String targetRoot;

    /** IN_PLACE / COPY / MOVE / RESTORE。 */
    @Column(name = "ingest_mode", nullable = false, length = 24)
    private String ingestMode;

    /** PENDING / RUNNING / SUCCESS / PARTIAL / FAILED / CANCELLED。 */
    @Column(nullable = false, length = 24)
    private String status;

    /** LIBRARY（库内任务）/ CROSS_LIBRARY（显式跨库整理，来源目录归属另一个库）。 */
    @Column(name = "scope_mode", nullable = false, length = 16)
    @Builder.Default
    private String scopeMode = "LIBRARY";

    /** 跨库整理时来源目录所属库；库内任务等于 libraryId。 */
    @Column(name = "source_library_id")
    private UUID sourceLibraryId;

    /** 整理目标所属库；IN_PLACE 时与来源库一致。 */
    @Column(name = "target_library_id")
    private UUID targetLibraryId;

    /** 取消请求落账时间（DB 权威，不用内存中断位）。 */
    @Column(name = "cancel_requested_at")
    private LocalDateTime cancelRequestedAt;

    /**
     * LIBRARY-01（V93）作业整合：承载本扫描的原任务 Job／Run。
     * 非空＝由 PipelineJob/Run/Task 调度（原任务记录可追踪、取消、重试），
     * 本表降级为逐项处理检查点存储；NULL＝旧体系独立调度的历史作业，
     * 启动恢复与旧 cancel/retry 接口只作用于这类遗留作业。
     */
    @Column(name = "pipeline_job_id")
    private UUID pipelineJobId;

    /** null denotes an already-frozen pre-rule job; do not reinterpret its historical layout. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "path_rules", columnDefinition = "jsonb")
    private java.util.List<com.unifiedmedia.cms.library.model.StoragePathRule> pathRules;

    @Column(name = "pipeline_run_id")
    private UUID pipelineRunId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "summary", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> summary = new HashMap<>();

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
