package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 通用运维任务子项（Task）。
 * 每个 SysOpsTask 是一个原子操作，支持幂等重试。
 */
@Entity
@Table(name = "sys_ops_tasks", indexes = {
        @Index(name = "idx_ops_task_job_id", columnList = "job_id"),
        @Index(name = "idx_ops_task_key", columnList = "task_key", unique = true)
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysOpsTask {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /**
     * 所属批次。
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_id", nullable = false, foreignKey = @ForeignKey(name = "fk_ops_task_job"))
    private SysOpsJob job;

    /**
     * 任务唯一键（如 attachmentId、assetId），用于幂等校验。
     * 同一 Job 下同一 taskKey 只能出现一次。
     */
    @Column(name = "task_key", nullable = false, length = 100)
    private String taskKey;

    /**
     * 任务执行参数（JSONB）。
     * 如：{"attachmentId": "xxx", "sourceNodeId": "A", "targetNodeId": "B"}
     */
    @Column(columnDefinition = "jsonb")
    private java.util.Map<String, Object> payload;

    /**
     * 任务状态：PENDING, RUNNING, COMPLETED, FAILED。
     */
    @Column(nullable = false, length = 30)
    @Builder.Default
    private String status = "PENDING";

    /**
     * 错误信息。
     */
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /**
     * 重试次数。
     */
    @Column(name = "retry_count")
    @Builder.Default
    private Integer retryCount = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
