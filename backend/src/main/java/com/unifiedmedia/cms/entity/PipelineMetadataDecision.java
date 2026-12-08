package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * PLUGIN-03C 三.3：元数据完整性裁决（类型化状态机）。
 * <ul>
 *   <li>{@code PENDING} — 缺必需字段待裁决（missing_fields_json 记录全部缺失项）；</li>
 *   <li>{@code RESOLVED} — 人工补充字段后解决（supplied_values_json 记录安全摘要）；</li>
 *   <li>{@code WAIVED} — 本次允许缺失并继续（仅对当前 Task/Run 裁决有效，不改模板）。</li>
 * </ul>
 * 唯一约束 (task_id)：一个 Task 至多一条裁决。乐观锁 row_version 保证并发提交只一次生效。
 */
@Entity
@Table(name = "pipeline_metadata_decisions")
@org.hibernate.annotations.SQLRestriction("input_retired = false")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineMetadataDecision extends BaseTimedEntity {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RESOLVED = "RESOLVED";
    public static final String STATUS_WAIVED = "WAIVED";

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(nullable = false, length = 16)
    private String status;

    /** 缺失必需字段列表（jsonb；字段名数组） */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "missing_fields_json", nullable = false, columnDefinition = "jsonb")
    private String missingFieldsJson;

    /** 人工补充值安全摘要 / WAIVED 说明（jsonb） */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "supplied_values_json", columnDefinition = "jsonb")
    private String suppliedValuesJson;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;
}
