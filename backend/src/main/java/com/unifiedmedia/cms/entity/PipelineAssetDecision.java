package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 通用资产裁决持久化（PLUGIN-01C.1 硬化）— 取代 scraper 专属 {@code PipelineTask.arbitrationData}。
 * <p>
 * 一个 Task 可同时存在多个待裁决槽位；唯一约束
 * {@code ux_asset_decision(task_id, decision_id)} 保证幂等创建；
 * {@code @Version} 乐观锁保证并发重复裁决只有一方生效。
 * <p>
 * <b>硬ening（PLUGIN-01C.1）：</b>
 * <ul>
 *   <li>不再使用 Lombok {@code @Data} —— {@code toString()} 受控（只输出 ID/状态/计数），
 *       绝不回显候选摘要 JSON；equals/hashCode 只依赖稳定业务 ID 对；</li>
 *   <li>status / resolutionType / roleKind / slotCardinality 使用枚举 +
 *       {@code AttributeConverter} 映射（禁止任意字符串）；</li>
 *   <li>{@code slotCardinality} 是明确列（不再藏在首条候选摘要里）；</li>
 *   <li>候选摘要是类型化 DTO（{@link CandidateSummaryDto}）序列化；</li>
 *   <li>安全边界：候选摘要只存脱敏形态 —— 绝不保存完整
 *       {@code MediaSourceReference}、签名 URL、Cookie、认证头或存储凭据。</li>
 * </ul>
 */
@Entity
@Table(name = "pipeline_asset_decisions",
        indexes = {
                @Index(name = "ix_asset_decision_task_status", columnList = "task_id, status"),
                @Index(name = "ix_asset_decision_run_status", columnList = "run_id, status"),
        })
@Getter
@org.hibernate.annotations.SQLRestriction("input_retired = false")
@Setter
@NoArgsConstructor
public class PipelineAssetDecision {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    /** 稳定裁决 ID（name-based 摘要；不同 Task 同 slot 不同）。 */
    @Column(name = "decision_id", nullable = false, length = 64)
    private String decisionId;

    @Column(name = "slot_key", nullable = false, length = 64)
    private String slotKey;

    @Column(name = "role_name", nullable = false, length = 64)
    private String roleName;

    /** 角色种类（枚举映射，禁止任意字符串）。 */
    @Column(name = "role_kind", nullable = false, length = 16)
    @Convert(converter = RoleKindConverter.class)
    private RoleKind roleKind;

    /** 槽位基数（明确列 —— 前端单选/多选与 resolve 校验的权威来源）。 */
    @Column(name = "slot_cardinality", nullable = false, length = 20)
    @Convert(converter = SlotCardinalityConverter.class)
    private SlotCardinality slotCardinality;

    /** 状态（枚举映射）。 */
    @Column(name = "status", nullable = false, length = 16)
    @Convert(converter = DecisionStatusConverter.class)
    private DecisionStatus status = DecisionStatus.PENDING;

    /** 候选安全摘要 JSON（类型化 DTO 序列化；脱敏形态）。 */
    @Column(name = "safe_summaries_json", columnDefinition = "TEXT")
    private String safeSummariesJson;

    /** 采纳的候选 ID 列表 JSON（resolve 时写入；DISMISSED 为空数组）。 */
    @Column(name = "selected_candidate_ids_json", columnDefinition = "TEXT")
    private String selectedCandidateIdsJson;

    /** 决议类型（枚举映射）。 */
    @Column(name = "resolution_type", length = 24)
    @Convert(converter = ResolutionTypeConverter.class)
    private ResolutionType resolutionType;

    /** 是否必要槽位（必需槽位未解决时任务不能发布）。 */
    @Column(name = "required_slot", nullable = false)
    private boolean requiredSlot;

    /** 后端推荐候选 ID（adjustedScore 排序第一；前端预选唯一权威来源，可空）。 */
    @Column(name = "recommended_candidate_id", length = 128)
    private String recommendedCandidateId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    /** 乐观锁 —— 并发重复裁决只有一方生效。 */
    @Version
    @Column(name = "version")
    private Long version;

    // ==================== 枚举与转换器 ====================

    /** CANCELLED 是 Run 被取消后的终态；不再作为待裁决显示，也不可重新 resolve。 */
    public enum DecisionStatus { PENDING, RESOLVED, DISMISSED, CANCELLED }

    public enum ResolutionType { MANUAL_SELECT, DISMISS, CANCEL }

    public enum RoleKind { STANDARD, CUSTOM }

    /** 槽位基数（与 {@code PortCardinality} 同义，避免实体依赖 pipeline-core 类型漂移）。 */
    public enum SlotCardinality { ONE, OPTIONAL_ONE, MANY, NON_EMPTY_MANY }

    @Converter
    public static class DecisionStatusConverter implements AttributeConverter<DecisionStatus, String> {
        @Override public String convertToDatabaseColumn(DecisionStatus a) {
            return a == null ? DecisionStatus.PENDING.name() : a.name();
        }
        @Override public DecisionStatus convertToEntityAttribute(String db) {
            if (db == null) return DecisionStatus.PENDING;
            try { return DecisionStatus.valueOf(db); }
            catch (IllegalArgumentException e) {
                throw new IllegalStateException("decision status 非法（fail closed）");
            }
        }
    }

    @Converter
    public static class ResolutionTypeConverter implements AttributeConverter<ResolutionType, String> {
        @Override public String convertToDatabaseColumn(ResolutionType a) {
            return a == null ? null : a.name();
        }
        @Override public ResolutionType convertToEntityAttribute(String db) {
            if (db == null) return null;
            try { return ResolutionType.valueOf(db); }
            catch (IllegalArgumentException e) {
                throw new IllegalStateException("resolution type 非法（fail closed）");
            }
        }
    }

    @Converter
    public static class RoleKindConverter implements AttributeConverter<RoleKind, String> {
        @Override public String convertToDatabaseColumn(RoleKind a) {
            return a == null ? RoleKind.STANDARD.name() : a.name();
        }
        @Override public RoleKind convertToEntityAttribute(String db) {
            if (db == null) return RoleKind.STANDARD;
            try { return RoleKind.valueOf(db); }
            catch (IllegalArgumentException e) {
                throw new IllegalStateException("role kind 非法（fail closed）");
            }
        }
    }

    @Converter
    public static class SlotCardinalityConverter implements AttributeConverter<SlotCardinality, String> {
        @Override public String convertToDatabaseColumn(SlotCardinality a) {
            return a == null ? SlotCardinality.ONE.name() : a.name();
        }
        @Override public SlotCardinality convertToEntityAttribute(String db) {
            if (db == null) return SlotCardinality.ONE;
            try { return SlotCardinality.valueOf(db); }
            catch (IllegalArgumentException e) {
                throw new IllegalStateException("slot cardinality 非法（fail closed）");
            }
        }
    }

    /** 类型化候选安全摘要（领域 DTO；脱敏形态）。 */
    public record CandidateSummaryDto(
            String candidateId,
            String source,
            String role,
            String slot,
            String mediaFormat,
            String logicalName,
            double baseScore,
            double adjustedScore,
            /** 脱敏展示（如 "https://img.example.com/…"）；绝不含 query/token。 */
            String sourceReferenceDisplay
    ) {
    }

    @Override
    public String toString() {
        // 受控：只输出 ID、状态与计数，绝不回显候选摘要内容
        int summaryCount = 0;
        if (safeSummariesJson != null) {
            summaryCount = countTopLevelObjects(safeSummariesJson);
        }
        return "PipelineAssetDecision{id=" + id + ", taskId=" + taskId + ", runId=" + runId
                + ", decisionId=" + decisionId + ", slot=" + slotKey
                + ", status=" + status + ", summaries=" + summaryCount
                + ", required=" + requiredSlot + "}";
    }

    private static int countTopLevelObjects(String json) {
        if (json == null || json.isBlank()) return 0;
        int count = 0, depth = 0;
        boolean inString = false, escaped = false;
        for (char ch : json.toCharArray()) {
            if (escaped) { escaped = false; continue; }
            if (ch == '\\') { escaped = true; continue; }
            if (ch == '"') inString = !inString;
            if (inString) continue;
            if (ch == '{') { if (depth == 1) count++; depth++; }
            else if (ch == '}') depth--;
        }
        return count;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PipelineAssetDecision that)) return false;
        return id != null && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id == null ? 0 : id.hashCode();
    }

    /** 建造器（显式字段，替代 @Builder 生成物）。 */
    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private UUID id;
        private UUID taskId;
        private UUID runId;
        private String decisionId;
        private String slotKey;
        private String roleName;
        private RoleKind roleKind = RoleKind.STANDARD;
        private SlotCardinality slotCardinality = SlotCardinality.ONE;
        private DecisionStatus status = DecisionStatus.PENDING;
        private String safeSummariesJson;
        private String selectedCandidateIdsJson;
        private ResolutionType resolutionType;
        private boolean requiredSlot;
        private String recommendedCandidateId;
        private LocalDateTime createdAt = LocalDateTime.now();
        private LocalDateTime resolvedAt;

        public Builder id(UUID v) { this.id = v; return this; }
        public Builder taskId(UUID v) { this.taskId = v; return this; }
        public Builder runId(UUID v) { this.runId = v; return this; }
        public Builder decisionId(String v) { this.decisionId = v; return this; }
        public Builder slotKey(String v) { this.slotKey = v; return this; }
        public Builder roleName(String v) { this.roleName = v; return this; }
        public Builder roleKind(RoleKind v) { this.roleKind = v; return this; }
        public Builder slotCardinality(SlotCardinality v) { this.slotCardinality = v; return this; }
        public Builder status(DecisionStatus v) { this.status = v; return this; }
        public Builder safeSummariesJson(String v) { this.safeSummariesJson = v; return this; }
        public Builder selectedCandidateIdsJson(String v) { this.selectedCandidateIdsJson = v; return this; }
        public Builder resolutionType(ResolutionType v) { this.resolutionType = v; return this; }
        public Builder requiredSlot(boolean v) { this.requiredSlot = v; return this; }
        public Builder recommendedCandidateId(String v) { this.recommendedCandidateId = v; return this; }
        public Builder createdAt(LocalDateTime v) { this.createdAt = v; return this; }
        public Builder resolvedAt(LocalDateTime v) { this.resolvedAt = v; return this; }

        public PipelineAssetDecision build() {
            PipelineAssetDecision d = new PipelineAssetDecision();
            d.id = id;
            d.taskId = taskId;
            d.runId = runId;
            d.decisionId = decisionId;
            d.slotKey = slotKey;
            d.roleName = roleName;
            d.roleKind = roleKind;
            d.slotCardinality = slotCardinality;
            d.status = status;
            d.safeSummariesJson = safeSummariesJson;
            d.selectedCandidateIdsJson = selectedCandidateIdsJson;
            d.resolutionType = resolutionType;
            d.requiredSlot = requiredSlot;
            d.recommendedCandidateId = recommendedCandidateId;
            d.createdAt = createdAt == null ? LocalDateTime.now() : createdAt;
            d.resolvedAt = resolvedAt;
            return d;
        }
    }
}
