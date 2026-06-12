package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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
    @Column(name = "execution_graph", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> executionGraph;

    @Column(name = "input_storage_node_id")
    private UUID inputStorageNodeId;

    @Column(name = "input_path")
    private String inputPathText;

    @Column(name = "output_storage_node_id")
    private UUID outputStorageNodeId;

    @Column(name = "output_path")
    private String outputPathText;

    @Column(name = "source_file_action", length = 20)
    @Builder.Default
    private String sourceFileAction = "NONE";
}
