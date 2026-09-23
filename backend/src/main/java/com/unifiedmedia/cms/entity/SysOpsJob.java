package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 通用运维任务批次（Job）。
 * 与 Pipeline 的 pipeline_jobs 完全独立——Pipeline 是 DAG 流水线编排，Ops 是幂等状态机。
 */
@Entity
@Table(name = "sys_ops_jobs")
@Getter
@Setter
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class SysOpsJob extends BaseEntity {

    /**
     * 任务类型：STORAGE_MIGRATE, LEGACY_COVER_MIGRATION, IMAGE_COMPRESS 等。
     */
    @Column(name = "job_type", nullable = false, length = 50)
    private String jobType;

    /**
     * 任务状态：PENDING, RUNNING, COMPLETED, COMPLETED_WITH_ERRORS, FAILED。
     */
    @Column(nullable = false, length = 30)
    @Builder.Default
    private String status = "PENDING";

    /**
     * 子任务总数。
     */
    @Column(name = "total_count")
    @Builder.Default
    private Integer totalCount = 0;

    /**
     * 成功数。
     */
    @Column(name = "success_count")
    @Builder.Default
    private Integer successCount = 0;

    /**
     * 失败数。
     */
    @Column(name = "failed_count")
    @Builder.Default
    private Integer failedCount = 0;

    /**
     * 任务参数（JSONB）。
     */
    @Column(columnDefinition = "jsonb")
    private java.util.Map<String, Object> payload;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
