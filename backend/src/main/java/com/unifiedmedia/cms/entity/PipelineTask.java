package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

@Entity
@Table(name = "pipeline_tasks", uniqueConstraints = {
        @UniqueConstraint(name = "uk_task_job_filepath", columnNames = {"job_id", "file_path"})
})
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineTask extends BaseTimedEntity {

    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    @Column(name = "file_path")
    private String filePath;

    @Column(name = "asset_id")
    private UUID assetId;

    @Column(nullable = false, length = 50)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "scrape_status", length = 20)
    private String scrapeStatus;

    @Column(columnDefinition = "TEXT")
    private String arbitrationData;

    /** 是否手动覆盖刮削结果 */
    private Boolean manualOverride = false;

    /** 仲裁跳过时是否请求 AI 补全元数据（skip=false, ai=true） */
    @Column(name = "ai_requested")
    @Builder.Default
    private Boolean aiRequested = false;

    @Column(name = "last_completed_node", length = 100)
    private String lastCompletedNode;

    @Column(name = "error_message")
    private String errorMessage;
}
