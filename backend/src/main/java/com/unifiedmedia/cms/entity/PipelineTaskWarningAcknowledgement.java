package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;
import java.util.UUID;

/** Read mapping for status filtering. Writes are conditional and owned by the warning service. */
@Entity @Table(name="pipeline_task_warning_acknowledgements") @Getter @NoArgsConstructor
public class PipelineTaskWarningAcknowledgement {
    @Id private UUID id;
    @Column(name="task_id",nullable=false) private UUID taskId;
    @Column(nullable=false,length=32) private String fingerprint;
    @Column(name="acknowledged_at",nullable=false) private LocalDateTime acknowledgedAt;
}
