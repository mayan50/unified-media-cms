package com.unifiedmedia.cms.pipeline.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 资产自动选择与人工裁决引擎（PLUGIN-01B.1 收紧）— 纯领域内核，不依赖
 * Spring / JPA / Controller / HTTP / PF4J / StorageAdapter / LLM / TaskContext。
 *
 * <p><b>最终决策分（唯一公式，仅在本类实现）：</b>
 * <pre>
 * evidenceScore = max(evidence.matchStrength × evidence.sourceReliability)
 * baseScore     = max(candidate.confidenceScore, evidenceScore)
 * adjustedScore = baseScore × policy.sourceReliability[candidate.source]
 * </pre>
 * 排序、autoSelectThreshold、minimumLeadMargin、推荐候选顺序<b>全部</b>使用 adjustedScore。
 *
 * <p><b>封闭输出</b>：{@link DecisionStatus} — AUTO_SELECTED（单值自动选择）/
 * AUTO_ACCEPTED（多值自动接收）/ MANUAL_SELECTION_REQUIRED / SKIPPED / WARN / FAILED。
 * 不返回 null/boolean，不用异常表达正常分支。
 *
 * <p><b>槽位一致性（2.3）：</b>候选必须属于目标槽位 —— candidate.role 与 slot.role 一致；
 * candidate.slot 必须与 slot.slotKey 一致（正常候选 slot 必填）；错配按"非法候选"进入
 * InvalidCandidatePolicy；同一请求内 candidateId 重复（内容不同）直接失败。
 *
 * <p><b>批量异常（八）：</b>只捕获受控 {@link AssetDecisionInputException}（业务输入错误
 * → 该 Task 单一 FAILED）；IllegalStateException/NullPointerException 等程序错误向外传播。
 *
 * <p><b>确定性：</b>同输入同策略必产出同结果；decisionId 由
 * taskCorrelationKey+slotKey 的 SHA-256 name-based 摘要生成（不同 Task 同 slot 唯一，
 * 不暴露明文 correlationKey，不含 URL/路径/正文）。
 */
public final class AssetDecisionEngine {

    private static final Pattern TASK_KEY_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:._-]{0,127}");
    private static final Pattern DECISION_ID_PATTERN = Pattern.compile("dec-[0-9a-f]{24}");
    private static final Pattern SUMMARY_ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9:._-]{0,127}");
    private static final Pattern SUMMARY_SOURCE_PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SUMMARY_ROLE_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern SUMMARY_RECORD_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Pattern SUMMARY_HASH_PATTERN = Pattern.compile("[0-9a-f]{8,128}");
    private static final Pattern SAFE_REFERENCE_DISPLAY_PATTERN = Pattern.compile(
            "(?:https?|vfs|sandbox)://[^/?#@\\\\\\x00-\\x20]+/…");

    private AssetDecisionEngine() {
    }

    // ==================== 受控异常（批量隔离唯一捕获类型） ====================

    /** 受控业务输入错误（如 candidateId 重复）— 批量入口唯一捕获的异常类型。 */
    public static final class AssetDecisionInputException extends RuntimeException {
        public AssetDecisionInputException(String message) {
            super(message);
        }
    }

    // ==================== 决策状态（封闭集合） ====================

    public enum DecisionStatus {
        /** 单值槽位自动选择（单值决策专用）。 */
        AUTO_SELECTED,
        /** 多值槽位自动接收（多值决策专用；干净或仅正常去重）。 */
        AUTO_ACCEPTED,
        MANUAL_SELECTION_REQUIRED,
        SKIPPED,
        /** 有产出但带警告（如 DISCARD_WITH_WARN 丢弃了非法项、missingPolicy=WARN）。 */
        WARN,
        FAILED
    }

    // ==================== 槽位与策略 ====================

    /** 资产槽位 — 描述"要装填什么"（单值/多值由 cardinality 表达）。 */
    public record AssetSlot(String slotKey, AssetRoleRef role, PortCardinality cardinality, boolean required) {
        static final Pattern SLOT_KEY_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

        public AssetSlot {
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
            Objects.requireNonNull(role, "role 不能为 null");
            Objects.requireNonNull(cardinality, "cardinality 不能为 null");
            if (slotKey.isBlank() || !SLOT_KEY_PATTERN.matcher(slotKey).matches()) {
                throw new IllegalArgumentException("slotKey 非法：须为 1-64 个 [a-z0-9_-] 字符");
            }
            if (cardinality.requiresAtLeastOne() != required) {
                throw new IllegalArgumentException("槽位 required 与 cardinality 的非空语义矛盾");
            }
        }

        public boolean isMultiValue() {
            return cardinality.allowsMultiple();
        }
    }

    /** 无候选时的处理策略。 */
    public enum MissingPolicy {
        SKIP,
        WARN,
        FAIL
    }

    /** 非法候选的处理策略（2.4：删除语义别名，三者语义互异）。 */
    public enum InvalidCandidatePolicy {
        /** 静默丢弃非法项，剩余合法项正常处理 → 干净状态（AUTO_SELECTED/AUTO_ACCEPTED）。 */
        DISCARD,
        /** 保留合法项但状态为 WARN（丢弃事实可见）。 */
        DISCARD_WITH_WARN,
        /** 存在非法项即整体 FAILED。 */
        FAIL
    }

    /**
     * 选择策略 — 全部显式配置；sourceReliability <b>构造期</b>验证
     * （key 非空白/≤64/无控制字符，value 非 null/NaN/Infinity 且在 [0,1]）；
     * 错误消息不回显来源原文。
     */
    public record AssetSelectionPolicy(
            double autoSelectThreshold,
            double minimumLeadMargin,
            MissingPolicy missingPolicy,
            InvalidCandidatePolicy invalidCandidatePolicy,
            Map<String, Double> sourceReliability
    ) {
        public static final double DEFAULT_AUTO_SELECT_THRESHOLD = 0.6;
        public static final double DEFAULT_MINIMUM_LEAD_MARGIN = 0.2;
        private static final Pattern SOURCE_KEY_PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,63}");

        public AssetSelectionPolicy {
            Objects.requireNonNull(missingPolicy, "missingPolicy 不能为 null");
            Objects.requireNonNull(invalidCandidatePolicy, "invalidCandidatePolicy 不能为 null");
            if (Double.isNaN(autoSelectThreshold) || Double.isInfinite(autoSelectThreshold)
                    || autoSelectThreshold < 0 || autoSelectThreshold > 1) {
                throw new IllegalArgumentException("autoSelectThreshold 必须在 [0,1] 内");
            }
            if (Double.isNaN(minimumLeadMargin) || Double.isInfinite(minimumLeadMargin)
                    || minimumLeadMargin < 0 || minimumLeadMargin > 1) {
                throw new IllegalArgumentException("minimumLeadMargin 必须在 [0,1] 内");
            }
            sourceReliability = validateReliability(sourceReliability);
        }

        private static Map<String, Double> validateReliability(Map<String, Double> input) {
            if (input == null || input.isEmpty()) return Map.of();
            Map<String, Double> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Double> e : input.entrySet()) {
                String key = e.getKey();
                if (key == null || key.isBlank() || key.length() > 64
                        || !SOURCE_KEY_PATTERN.matcher(key).matches()) {
                    throw new IllegalArgumentException("sourceReliability key 非法（空白/超长/非法字符）");
                }
                Double v = e.getValue();
                if (v == null || Double.isNaN(v) || Double.isInfinite(v) || v < 0 || v > 1) {
                    throw new IllegalArgumentException("sourceReliability value 必须在 [0,1] 内且非 NaN/Infinity");
                }
                copy.put(key, v);
            }
            return Map.copyOf(copy);
        }

        public static AssetSelectionPolicy defaults() {
            return new AssetSelectionPolicy(DEFAULT_AUTO_SELECT_THRESHOLD, DEFAULT_MINIMUM_LEAD_MARGIN,
                    MissingPolicy.WARN, InvalidCandidatePolicy.DISCARD, Map.of());
        }

        /** 来源可靠度：未配置的来源默认 1.0（不惩罚）。 */
        public double reliabilityOf(String source) {
            Double v = sourceReliability.get(source);
            return v == null ? 1.0 : v;
        }
    }

    // ==================== 结果模型（canonical 校验见 SlotDecision） ====================

    /** 单槽位决策结果（封闭状态 + 不变量在 canonical constructor 校验）。 */
    public record SlotDecision(
            DecisionStatus status,
            String slotKey,
            AssetRoleRef role,
            MediaArtifactCandidate selected,
            List<MediaArtifactCandidate> accepted,
            ManualDecisionRequest manualRequest,
            ReasonCode reasonCode,
            String detail
    ) {
        public SlotDecision {
            Objects.requireNonNull(status, "status 不能为 null");
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
            if (slotKey.isBlank()) {
                throw new IllegalArgumentException("slotKey 不能为空白");
            }
            Objects.requireNonNull(role, "role 不能为 null");
            Objects.requireNonNull(reasonCode, "reasonCode 不能为 null");
            accepted = accepted == null ? List.of() : List.copyOf(accepted);
            validateCandidateSlot(selected, slotKey, role);
            Set<String> acceptedIds = new HashSet<>();
            for (MediaArtifactCandidate candidate : accepted) {
                Objects.requireNonNull(candidate, "accepted 不得含 null");
                validateCandidateSlot(candidate, slotKey, role);
                if (!acceptedIds.add(candidate.candidateId())) {
                    throw new IllegalArgumentException("accepted 不得含重复 candidateId");
                }
            }
            switch (status) {
                case AUTO_SELECTED -> {
                    Objects.requireNonNull(selected, "AUTO_SELECTED 必须 selected 非 null");
                    if (accepted.size() != 1 || !accepted.get(0).equals(selected)) {
                        throw new IllegalArgumentException("AUTO_SELECTED 的 accepted 必须恰好包含 selected");
                    }
                    if (manualRequest != null) {
                        throw new IllegalArgumentException("AUTO_SELECTED 不得携带 manualRequest");
                    }
                }
                case AUTO_ACCEPTED -> {
                    if (selected != null) {
                        throw new IllegalArgumentException("AUTO_ACCEPTED 不得有 selected");
                    }
                    if (accepted.isEmpty()) {
                        throw new IllegalArgumentException("AUTO_ACCEPTED 的 accepted 不能为空");
                    }
                    if (manualRequest != null) {
                        throw new IllegalArgumentException("AUTO_ACCEPTED 不得携带 manualRequest");
                    }
                }
                case MANUAL_SELECTION_REQUIRED -> {
                    if (selected != null || !accepted.isEmpty() || manualRequest == null) {
                        throw new IllegalArgumentException("MANUAL_SELECTION_REQUIRED 只能携带 manualRequest");
                    }
                }
                case SKIPPED, FAILED -> {
                    if (selected != null || !accepted.isEmpty() || manualRequest != null) {
                        throw new IllegalArgumentException(status + " 不得携带 selected/accepted/manualRequest");
                    }
                }
                case WARN -> {
                    if (selected != null || manualRequest != null) {
                        throw new IllegalArgumentException("WARN 不得同时有 selected 或 manualRequest");
                    }
                    if (detail == null || detail.isBlank()) {
                        throw new IllegalArgumentException("WARN 必须有明确 detail 说明");
                    }
                    if (reasonCode == ReasonCode.NO_CANDIDATES && !accepted.isEmpty()) {
                        throw new IllegalArgumentException("无候选 WARN 不得携带 accepted");
                    }
                    if (reasonCode == ReasonCode.AUTO_ACCEPTED_WITH_WARNINGS && accepted.isEmpty()) {
                        throw new IllegalArgumentException("接收并警告必须携带 accepted");
                    }
                }
            }
            validateReason(status, reasonCode);
        }

        private static void validateCandidateSlot(MediaArtifactCandidate candidate,
                                                  String slotKey, AssetRoleRef role) {
            if (candidate != null
                    && (!candidate.slot().equals(slotKey) || !candidate.role().equals(role))) {
                throw new IllegalArgumentException("决策候选与目标槽位不一致");
            }
        }

        private static void validateReason(DecisionStatus status, ReasonCode reason) {
            boolean valid = switch (status) {
                case AUTO_SELECTED -> reason == ReasonCode.MANUAL_LOCK
                        || reason == ReasonCode.SINGLE_VALID_CANDIDATE
                        || reason == ReasonCode.STRONG_EVIDENCE_ID_EXACT
                        || reason == ReasonCode.THRESHOLD_AND_MARGIN;
                case AUTO_ACCEPTED -> reason == ReasonCode.AUTO_ACCEPTED
                        || reason == ReasonCode.AUTO_ACCEPTED_WITH_DEDUP;
                case MANUAL_SELECTION_REQUIRED -> reason == ReasonCode.CANDIDATE_CONFLICT;
                case SKIPPED -> reason == ReasonCode.NO_CANDIDATES || reason == ReasonCode.MANUAL_DISMISS;
                case WARN -> reason == ReasonCode.NO_CANDIDATES
                        || reason == ReasonCode.AUTO_ACCEPTED_WITH_WARNINGS;
                case FAILED -> reason == ReasonCode.NO_CANDIDATES
                        || reason == ReasonCode.REQUIRED_DISMISS_REJECTED
                        || reason == ReasonCode.NO_VALID_CANDIDATE
                        || reason == ReasonCode.INVALID_CANDIDATE
                        || reason == ReasonCode.NO_INPUT_ERROR
                        || reason == ReasonCode.ENGINE_ERROR;
            };
            if (!valid) {
                throw new IllegalArgumentException("决策状态与 reasonCode 不一致");
            }
        }

        /** 工厂入口（reasonCode 用受控枚举）。 */
        public enum ReasonCode {
            MANUAL_LOCK,
            MANUAL_DISMISS,
            REQUIRED_DISMISS_REJECTED,
            SINGLE_VALID_CANDIDATE,
            STRONG_EVIDENCE_ID_EXACT,
            THRESHOLD_AND_MARGIN,
            CANDIDATE_CONFLICT,
            NO_CANDIDATES,
            NO_VALID_CANDIDATE,
            INVALID_CANDIDATE,
            AUTO_ACCEPTED,
            AUTO_ACCEPTED_WITH_DEDUP,
            AUTO_ACCEPTED_WITH_WARNINGS,
            NO_INPUT_ERROR,
            ENGINE_ERROR
        }

        public static SlotDecision autoSelected(String slotKey, AssetRoleRef role,
                                                MediaArtifactCandidate selected, ReasonCode reason) {
            return new SlotDecision(DecisionStatus.AUTO_SELECTED, slotKey, role, selected,
                    List.of(selected), null, reason, null);
        }

        public static SlotDecision autoAccepted(String slotKey, AssetRoleRef role,
                                                List<MediaArtifactCandidate> accepted, ReasonCode reason,
                                                String detail) {
            return new SlotDecision(DecisionStatus.AUTO_ACCEPTED, slotKey, role, null,
                    accepted, null, reason, detail);
        }

        public static SlotDecision manualRequired(String slotKey, AssetRoleRef role,
                                                  ManualDecisionRequest request, ReasonCode reason) {
            return new SlotDecision(DecisionStatus.MANUAL_SELECTION_REQUIRED, slotKey, role,
                    null, List.of(), request, reason, null);
        }

        public static SlotDecision skipped(String slotKey, AssetRoleRef role, ReasonCode reason, String detail) {
            return new SlotDecision(DecisionStatus.SKIPPED, slotKey, role, null,
                    List.of(), null, reason, detail);
        }

        public static SlotDecision warn(String slotKey, AssetRoleRef role,
                                        List<MediaArtifactCandidate> accepted, ReasonCode reason, String detail) {
            return new SlotDecision(DecisionStatus.WARN, slotKey, role, null,
                    accepted == null ? List.of() : List.copyOf(accepted), null, reason, detail);
        }

        public static SlotDecision failed(String slotKey, AssetRoleRef role, ReasonCode reason, String detail) {
            return new SlotDecision(DecisionStatus.FAILED, slotKey, role, null,
                    List.of(), null, reason, detail);
        }
    }

    // ==================== 裁决请求 ====================

    /**
     * 人工裁决请求 — 安全摘要集合，绝不包含 Cookie/Authorization/完整正文/
     * 未脱敏 URL/临时文件绝对路径/任意对象序列化。
     * <p><b>allowNone = !slot.required</b>（2.5：可选槽位必须允许不选择）—
     * canonical constructor 强制 allowNone 与 required 永不矛盾。
     */
    public record ManualDecisionRequest(
            String decisionId,
            String taskCorrelationKey,
            String slotKey,
            AssetRoleRef role,
            SlotDecision.ReasonCode reasonCode,
            List<CandidateSummary> candidateSummaries,
            boolean allowNone,
            boolean required,
            /** 槽位基数（前端单选/多选判定的权威来源）。 */
            PortCardinality slotCardinality,
            String recommendedCandidateId,
            List<CandidateEvidence> evidenceSummary
    ) {
        public ManualDecisionRequest {
            if (decisionId == null || !DECISION_ID_PATTERN.matcher(decisionId).matches()) {
                throw new IllegalArgumentException("decisionId 格式非法");
            }
            validateTaskCorrelationKey(taskCorrelationKey);
            if (slotKey == null || !AssetSlot.SLOT_KEY_PATTERN.matcher(slotKey).matches()) {
                throw new IllegalArgumentException("slotKey 格式非法");
            }
            Objects.requireNonNull(role, "role 不能为 null");
            Objects.requireNonNull(reasonCode, "reasonCode 不能为 null");
            if (reasonCode != SlotDecision.ReasonCode.CANDIDATE_CONFLICT) {
                throw new IllegalArgumentException("人工裁决请求必须使用 CANDIDATE_CONFLICT");
            }
            if (allowNone == required) {
                throw new IllegalArgumentException("allowNone 必须为 !required（两者矛盾）");
            }
            candidateSummaries = candidateSummaries == null || candidateSummaries.isEmpty()
                    ? List.of() : List.copyOf(candidateSummaries);
            evidenceSummary = evidenceSummary == null || evidenceSummary.isEmpty()
                    ? List.of() : List.copyOf(evidenceSummary);
            if (candidateSummaries.isEmpty()) {
                throw new IllegalArgumentException("人工裁决请求必须包含候选摘要");
            }
            Set<String> candidateIds = new HashSet<>();
            for (CandidateSummary summary : candidateSummaries) {
                Objects.requireNonNull(summary, "candidateSummaries 不得含 null");
                if (!summary.slot().equals(slotKey) || !summary.role().equals(role.getName())) {
                    throw new IllegalArgumentException("候选摘要与裁决槽位不一致");
                }
                if (!candidateIds.add(summary.candidateId())) {
                    throw new IllegalArgumentException("候选摘要不得含重复 candidateId");
                }
            }
            for (CandidateEvidence evidence : evidenceSummary) {
                Objects.requireNonNull(evidence, "evidenceSummary 不得含 null");
            }
            if (recommendedCandidateId == null || !candidateIds.contains(recommendedCandidateId)) {
                throw new IllegalArgumentException("recommendedCandidateId 必须引用候选摘要");
            }
        }

        /** 候选安全摘要（不含 sourceReference 完整值；含原始分与决策调整分）。 */
        public record CandidateSummary(
                String candidateId,
                String source,
                String sourceRecordId,
                MediaCategory mediaCategory,
                MediaFormat mediaFormat,
                String role,
                String slot,
                String logicalName,
                /** 原始 baseScore（max(confidenceScore, evidenceScore)） */
                double baseScore,
                /** 决策使用的最终调整分（baseScore × policy reliability） */
                double adjustedScore,
                String sourceReferenceDisplay,
                String contentHash,
                Integer order
        ) {
            public CandidateSummary {
                if (candidateId == null || !SUMMARY_ID_PATTERN.matcher(candidateId).matches()) {
                    throw new IllegalArgumentException("候选摘要 candidateId 非法");
                }
                if (source == null || !SUMMARY_SOURCE_PATTERN.matcher(source).matches()) {
                    throw new IllegalArgumentException("候选摘要 source 非法");
                }
                if (sourceRecordId != null && !SUMMARY_RECORD_ID_PATTERN.matcher(sourceRecordId).matches()) {
                    throw new IllegalArgumentException("候选摘要 sourceRecordId 非法");
                }
                Objects.requireNonNull(mediaCategory, "候选摘要 mediaCategory 不能为 null");
                Objects.requireNonNull(mediaFormat, "候选摘要 mediaFormat 不能为 null");
                if (role == null || !SUMMARY_ROLE_PATTERN.matcher(role).matches()) {
                    throw new IllegalArgumentException("候选摘要 role 非法");
                }
                if (slot == null || !AssetSlot.SLOT_KEY_PATTERN.matcher(slot).matches()) {
                    throw new IllegalArgumentException("候选摘要 slot 非法");
                }
                validateSummaryScore(baseScore, "baseScore");
                validateSummaryScore(adjustedScore, "adjustedScore");
                if (logicalName != null && (logicalName.isBlank() || logicalName.length() > 255
                        || logicalName.contains("/") || logicalName.contains("\\")
                        || logicalName.contains("..")
                        || logicalName.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f))) {
                    throw new IllegalArgumentException("候选摘要 logicalName 非法");
                }
                if (sourceReferenceDisplay == null || sourceReferenceDisplay.length() > 256
                        || !SAFE_REFERENCE_DISPLAY_PATTERN.matcher(sourceReferenceDisplay).matches()) {
                    throw new IllegalArgumentException("候选摘要来源展示值非法");
                }
                if (contentHash != null && !SUMMARY_HASH_PATTERN.matcher(contentHash).matches()) {
                    throw new IllegalArgumentException("候选摘要 contentHash 非法");
                }
            }

            private static void validateSummaryScore(double score, String field) {
                if (!Double.isFinite(score) || score < 0.0 || score > 1.0) {
                    throw new IllegalArgumentException("候选摘要 " + field + " 非法");
                }
            }
        }
    }

    // ==================== decisionId 生成（2.6） ====================

    /**
     * 稳定 decisionId：SHA-256(taskCorrelationKey + '\u0000' + slotKey) 前 24 hex，
     * 前缀 "dec-"。不同 Task 同 slot → 不同 ID；同 Task 同 slot 同输入 → 稳定（幂等恢复）；
     * 不暴露明文 correlationKey，不含 URL/路径/正文。非随机 UUID。
     */
    public static String stableDecisionId(String taskCorrelationKey, String slotKey) {
        validateTaskCorrelationKey(taskCorrelationKey);
        if (slotKey == null || !AssetSlot.SLOT_KEY_PATTERN.matcher(slotKey).matches()) {
            throw new IllegalArgumentException("slotKey 格式非法");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(taskCorrelationKey.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(slotKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("dec-");
            for (byte b : digest.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.substring(0, 4 + 24);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static void validateTaskCorrelationKey(String taskCorrelationKey) {
        if (taskCorrelationKey == null || !TASK_KEY_PATTERN.matcher(taskCorrelationKey).matches()) {
            throw new IllegalArgumentException("taskCorrelationKey 格式非法");
        }
    }

    // ==================== 决策分（唯一公式） ====================

    /** baseScore = max(confidenceScore, evidenceScore)。 */
    static double baseScore(MediaArtifactCandidate c) {
        return c.effectiveScore();
    }

    /** adjustedScore = baseScore × policy.sourceReliability[source]（唯一公式）。 */
    static double adjustedScore(MediaArtifactCandidate c, AssetSelectionPolicy policy) {
        return baseScore(c) * policy.reliabilityOf(c.source());
    }

    private static boolean meetsAdjustedThreshold(MediaArtifactCandidate c, AssetSelectionPolicy policy) {
        return Double.compare(adjustedScore(c, policy) + MediaArtifactCandidate.SCORE_EPSILON,
                policy.autoSelectThreshold()) >= 0;
    }

    private static boolean marginSatisfied(double firstAdjusted, double secondAdjusted,
                                           AssetSelectionPolicy policy) {
        return Double.compare(firstAdjusted - secondAdjusted + MediaArtifactCandidate.SCORE_EPSILON,
                policy.minimumLeadMargin()) >= 0;
    }

    // ==================== 单值槽位决策 ====================

    /**
     * 单值槽位自动选择（阈值/margin/排序/推荐全部使用 adjustedScore）。
     *
     * <pre>
     * 0. 槽位一致性预检：role/slot 错配、candidateId 重复 → 非法候选路径 / 受控异常
     * 1. 人工锁定仍有效（引用该槽位合法候选）→ AUTO_SELECTED
     * 2. 恰好一个候选拥有有效 ID_EXACT_MATCH，且证据与来源 reliability 均 &gt; 0 → AUTO_SELECTED
     *    （多个不同精确候选 → 去重或回落普通阈值/margin；无法拉开差距 → 人工）
     * 3. 唯一普通候选的 adjustedScore 达阈值 → AUTO_SELECTED，否则人工
     * 4. 排序第一（adjustedScore）达阈值且领先第二名达 margin → AUTO_SELECTED
     * 5. 并列/冲突 → MANUAL_SELECTION_REQUIRED（allowNone = !slot.required）
     * 6. 无候选 → missingPolicy
     * </pre>
     */
    public static SlotDecision decideSingleValue(AssetSlot slot,
                                                 List<MediaArtifactCandidate> candidates,
                                                 AssetSelectionPolicy policy,
                                                 String manualLock,
                                                 String taskCorrelationKey) {
        Objects.requireNonNull(slot, "slot 不能为 null");
        Objects.requireNonNull(candidates, "candidates 不能为 null");
        Objects.requireNonNull(policy, "policy 不能为 null");
        if (slot.isMultiValue()) {
            throw new IllegalArgumentException("单值决策不适用于多值槽位: " + slot.slotKey());
        }

        // “不采用”是终局人工决定，不能再按候选分数触发自动选择或重复询问。
        if (ManualLocks.DISMISS_MARKER.equals(manualLock)) {
            return slot.required()
                    ? SlotDecision.failed(slot.slotKey(), slot.role(), SlotDecision.ReasonCode.REQUIRED_DISMISS_REJECTED,
                            "必需资料不能选择不采用")
                    : SlotDecision.skipped(slot.slotKey(), slot.role(), SlotDecision.ReasonCode.MANUAL_DISMISS,
                            "用户选择不采用");
        }

        SlotCandidates pool = validateAndPartition(slot, candidates);

        if (policy.invalidCandidatePolicy() == InvalidCandidatePolicy.FAIL && !pool.mismatched.isEmpty()) {
            return SlotDecision.failed(slot.slotKey(), slot.role(), SlotDecision.ReasonCode.INVALID_CANDIDATE,
                    "存在 " + pool.mismatched.size() + " 个非法/错配候选且策略为 FAIL");
        }

        if (pool.valid.isEmpty()) {
            return resolveMissing(slot, policy, candidates.size(), pool.mismatched.size());
        }

        // 1. 人工锁定仍有效（只能引用该槽位合法候选）
        if (manualLock != null && !manualLock.isBlank()) {
            for (MediaArtifactCandidate c : pool.valid) {
                if (c.candidateId().equals(manualLock)) {
                    return SlotDecision.autoSelected(slot.slotKey(), slot.role(), c,
                            SlotDecision.ReasonCode.MANUAL_LOCK);
                }
            }
            // 锁定失效（候选不在本槽位）→ 继续正常决策
        }

        // 确定性排序（adjustedScore 降序 → candidateId）
        List<MediaArtifactCandidate> sorted = sortedByAdjusted(pool.valid, policy);

        // 2. 精确 ID 强证据：只允许"恰好一个"候选持有
        List<MediaArtifactCandidate> exactCandidates = new ArrayList<>();
        for (MediaArtifactCandidate c : sorted) {
            if (hasIdExactEvidence(c)) {
                exactCandidates.add(c);
            }
        }
        if (exactCandidates.size() == 1 && policy.reliabilityOf(exactCandidates.get(0).source()) > 0) {
            return SlotDecision.autoSelected(slot.slotKey(), slot.role(), exactCandidates.get(0),
                    SlotDecision.ReasonCode.STRONG_EVIDENCE_ID_EXACT);
        }
        // 多个精确候选 / 唯一精确候选但来源被禁用（reliability=0）→ 回落普通阈值/margin

        // 3. 唯一普通候选也必须达到调整后阈值；低可信/禁用来源不能仅因“唯一”而自动通过。
        if (sorted.size() == 1) {
            MediaArtifactCandidate only = sorted.get(0);
            if (meetsAdjustedThreshold(only, policy)) {
                return SlotDecision.autoSelected(slot.slotKey(), slot.role(), only,
                        SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE);
            }
            return SlotDecision.manualRequired(slot.slotKey(), slot.role(),
                    buildManualRequest(taskCorrelationKey, slot, sorted, policy),
                    SlotDecision.ReasonCode.CANDIDATE_CONFLICT);
        }

        // 4. 阈值 + margin（全部 adjustedScore）
        MediaArtifactCandidate first = sorted.get(0);
        MediaArtifactCandidate second = sorted.get(1);
        double firstAdjusted = adjustedScore(first, policy);
        double secondAdjusted = adjustedScore(second, policy);
        if (meetsAdjustedThreshold(first, policy)
                && marginSatisfied(firstAdjusted, secondAdjusted, policy)) {
            return SlotDecision.autoSelected(slot.slotKey(), slot.role(), first,
                    SlotDecision.ReasonCode.THRESHOLD_AND_MARGIN);
        }

        // 5. 冲突 → 人工裁决
        return SlotDecision.manualRequired(slot.slotKey(), slot.role(),
                buildManualRequest(taskCorrelationKey, slot, sorted, policy),
                SlotDecision.ReasonCode.CANDIDATE_CONFLICT);
    }

    // ==================== 多值槽位决策 ====================

    /**
     * 多值槽位自动接收（2.4 状态精确区分）：
     * <ul>
     *   <li>全合法（含仅正常 hash/reference 去重）→ AUTO_ACCEPTED；</li>
     *   <li>DISCARD 丢弃非法项 → 仍 AUTO_ACCEPTED（静默丢弃）；</li>
     *   <li>DISCARD_WITH_WARN → WARN（保留合法项 + 明确 detail）；</li>
     *   <li>FAIL 存在非法项 → FAILED；</li>
     *   <li>无候选 → missingPolicy；必需多值槽位为空恒 FAILED；</li>
     *   <li>30 张插图不会生成 30 个裁决弹窗。</li>
     * </ul>
     */
    public static SlotDecision decideMultiValue(AssetSlot slot,
                                                List<MediaArtifactCandidate> candidates,
                                                AssetSelectionPolicy policy,
                                                String taskCorrelationKey) {
        Objects.requireNonNull(slot, "slot 不能为 null");
        Objects.requireNonNull(candidates, "candidates 不能为 null");
        Objects.requireNonNull(policy, "policy 不能为 null");
        if (!slot.isMultiValue()) {
            throw new IllegalArgumentException("多值决策不适用于单值槽位: " + slot.slotKey());
        }

        SlotCandidates pool = validateAndPartition(slot, candidates);

        if (policy.invalidCandidatePolicy() == InvalidCandidatePolicy.FAIL && !pool.mismatched.isEmpty()) {
            return SlotDecision.failed(slot.slotKey(), slot.role(), SlotDecision.ReasonCode.INVALID_CANDIDATE,
                    "存在 " + pool.mismatched.size() + " 个非法/错配候选且策略为 FAIL");
        }

        if (pool.valid.isEmpty()) {
            return resolveMissing(slot, policy, candidates.size(), pool.mismatched.size());
        }

        // 去重：contentHash 优先，无 hash 用规范化 sourceReference；保留首个出现者
        Set<String> seen = new LinkedHashSet<>();
        List<MediaArtifactCandidate> deduped = new ArrayList<>();
        int duplicates = 0;
        for (MediaArtifactCandidate c : dedupSorted(pool.valid, policy)) {
            String key = c.contentHash() != null
                    ? "hash:" + c.contentHash()
                    : "ref:" + c.sourceReference().normalizedForDedup();
            if (seen.add(key)) {
                deduped.add(c);
            } else {
                duplicates++;
            }
        }

        String detail = duplicates > 0 ? "去重移除 " + duplicates + " 个重复项" : null;
        if (!pool.mismatched.isEmpty()) {
            if (policy.invalidCandidatePolicy() == InvalidCandidatePolicy.DISCARD_WITH_WARN) {
                String d = (detail == null ? "" : detail + "; ")
                        + "丢弃 " + pool.mismatched.size() + " 个非法候选";
                return SlotDecision.warn(slot.slotKey(), slot.role(), deduped,
                        SlotDecision.ReasonCode.AUTO_ACCEPTED_WITH_WARNINGS, d);
            }
            // DISCARD：静默丢弃，仍是 AUTO_ACCEPTED，不把丢弃信息带入可展示 detail。
        }
        return SlotDecision.autoAccepted(slot.slotKey(), slot.role(), deduped,
                duplicates > 0 ? SlotDecision.ReasonCode.AUTO_ACCEPTED_WITH_DEDUP
                        : SlotDecision.ReasonCode.AUTO_ACCEPTED,
                detail);
    }

    /** 多值去重前排序：order 升序（null 最后）→ adjustedScore 降序 → candidateId。 */
    private static List<MediaArtifactCandidate> dedupSorted(List<MediaArtifactCandidate> candidates,
                                                            AssetSelectionPolicy policy) {
        List<MediaArtifactCandidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator
                .comparing((MediaArtifactCandidate c) -> c.order() == null ? Integer.MAX_VALUE : c.order())
                .thenComparing(c -> adjustedScore(c, policy), Comparator.reverseOrder())
                .thenComparing(MediaArtifactCandidate::candidateId));
        return sorted;
    }

    // ==================== 槽位一致性（2.3） ====================

    private static final class SlotCandidates {
        final List<MediaArtifactCandidate> valid = new ArrayList<>();
        final List<MediaArtifactCandidate> mismatched = new ArrayList<>();
    }

    /**
     * 槽位一致性校验 + 非法/合法分区：
     * <ul>
     *   <li>candidate.invalid → 非法；</li>
     *   <li>candidate.role 与 slot.role 不一致 → 非法（COVER 槽位不得选中 ATTACHMENT 等）；</li>
     *   <li>candidate.slot 与 slot.slotKey 不一致 → 非法；</li>
     *   <li>同请求 candidateId 重复（无论内容）→ 受控异常（不能靠排序掩盖）。</li>
     * </ul>
     */
    private static SlotCandidates validateAndPartition(AssetSlot slot, List<MediaArtifactCandidate> candidates) {
        SlotCandidates pool = new SlotCandidates();
        Set<String> seenIds = new HashSet<>();
        for (MediaArtifactCandidate c : candidates) {
            if (!seenIds.add(c.candidateId())) {
                throw new AssetDecisionInputException(
                        "同一请求内 candidateId 重复: " + c.candidateId());
            }
            boolean slotMatch = c.slot().equals(slot.slotKey())
                    && c.role().equals(slot.role());
            if (c.invalid() || !slotMatch) {
                pool.mismatched.add(c);
            } else {
                pool.valid.add(c);
            }
        }
        return pool;
    }

    private static boolean hasIdExactEvidence(MediaArtifactCandidate c) {
        for (CandidateEvidence e : c.evidence()) {
            if (e.reasonCode() == CandidateEvidence.ReasonCode.ID_EXACT_MATCH
                    && e.matchStrength() > 0.0 && e.sourceReliability() > 0.0) {
                return true;
            }
        }
        return false;
    }

    private static List<MediaArtifactCandidate> sortedByAdjusted(List<MediaArtifactCandidate> candidates,
                                                                 AssetSelectionPolicy policy) {
        List<MediaArtifactCandidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingDouble((MediaArtifactCandidate c) -> adjustedScore(c, policy))
                .reversed()
                .thenComparing(MediaArtifactCandidate::candidateId));
        return sorted;
    }

    // ==================== 无候选策略 ====================

    private static SlotDecision resolveMissing(AssetSlot slot, AssetSelectionPolicy policy,
                                               int total, int invalidCount) {
        String detail = total == 0 ? "无候选" : "全部 " + total + " 个候选非法或错配（丢弃 " + invalidCount + "）";
        if (slot.required()) {
            return SlotDecision.failed(slot.slotKey(), slot.role(),
                    SlotDecision.ReasonCode.NO_VALID_CANDIDATE, "必需槽位" + detail);
        }
        return switch (policy.missingPolicy()) {
            case SKIP -> SlotDecision.skipped(slot.slotKey(), slot.role(),
                    SlotDecision.ReasonCode.NO_CANDIDATES, detail);
            case WARN -> SlotDecision.warn(slot.slotKey(), slot.role(), List.of(),
                    SlotDecision.ReasonCode.NO_CANDIDATES, detail);
            case FAIL -> SlotDecision.failed(slot.slotKey(), slot.role(),
                    SlotDecision.ReasonCode.NO_CANDIDATES, detail);
        };
    }

    // ==================== 裁决请求构建 ====================

    private static ManualDecisionRequest buildManualRequest(String taskCorrelationKey,
                                                            AssetSlot slot,
                                                            List<MediaArtifactCandidate> sortedCandidates,
                                                            AssetSelectionPolicy policy) {
        List<ManualDecisionRequest.CandidateSummary> summaries = new ArrayList<>();
        List<CandidateEvidence> evidence = new ArrayList<>();
        for (MediaArtifactCandidate c : sortedCandidates) {
            double base = baseScore(c);
            double adjusted = adjustedScore(c, policy);
            summaries.add(new ManualDecisionRequest.CandidateSummary(
                    c.candidateId(), c.source(), c.sourceRecordId(), c.mediaCategory(),
                    c.mediaFormat(), c.role().getName(), c.slot(), c.logicalName(),
                    base, adjusted, c.sourceReference().toDisplayString(),
                    c.contentHash(), c.order()));
            evidence.addAll(c.evidence());
        }
        validateTaskCorrelationKey(taskCorrelationKey);
        String taskKey = taskCorrelationKey;
        String recommended = sortedCandidates.isEmpty()
                ? null : sortedCandidates.get(0).candidateId();
        // 2.5：allowNone = !slot.required
        return new ManualDecisionRequest(
                stableDecisionId(taskKey, slot.slotKey()),
                taskKey, slot.slotKey(), slot.role(),
                SlotDecision.ReasonCode.CANDIDATE_CONFLICT,
                summaries, !slot.required(), slot.required(), slot.cardinality(), recommended, evidence);
    }

    // ==================== 批量入口 ====================

    /** 批量决策中单个 Task 的输入（彼此独立）。 */
    public record TaskSlotRequest(
            String taskCorrelationKey,
            List<SlotRequest> slotRequests
    ) {
        public TaskSlotRequest {
            try {
                validateTaskCorrelationKey(taskCorrelationKey);
            } catch (IllegalArgumentException e) {
                throw new AssetDecisionInputException("taskCorrelationKey 格式非法");
            }
            slotRequests = slotRequests == null ? List.of() : List.copyOf(slotRequests);
            Set<String> slotKeys = new HashSet<>();
            for (SlotRequest request : slotRequests) {
                Objects.requireNonNull(request, "slotRequests 不得含 null");
                if (!slotKeys.add(request.slot().slotKey())) {
                    throw new AssetDecisionInputException("同一 Task 不得重复请求同一槽位");
                }
            }
        }
    }

    /** 单 Task 内单槽位请求（canonical 校验）。 */
    public record SlotRequest(
            AssetSlot slot,
            List<MediaArtifactCandidate> candidates,
            AssetSelectionPolicy policy,
            String manualLock
    ) {
        public SlotRequest {
            Objects.requireNonNull(slot, "slot 不能为 null");
            Objects.requireNonNull(policy, "policy 不能为 null");
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            for (MediaArtifactCandidate candidate : candidates) {
                Objects.requireNonNull(candidate, "candidates 不得含 null");
            }
        }
    }

    /** 批量决策汇总（计数由静态工厂从内容派生，不可伪造）。 */
    public record BatchDecisionResult(
            List<TaskDecision> taskDecisions,
            int autoSelectedCount,
            int autoAcceptedCount,
            int manualRequiredCount,
            int warnCount,
            int skippedCount,
            int failedCount
    ) {
        public BatchDecisionResult {
            taskDecisions = taskDecisions == null ? List.of() : List.copyOf(taskDecisions);
            int[] counts = deriveCounts(taskDecisions);
            if (autoSelectedCount != counts[0] || autoAcceptedCount != counts[1]
                    || manualRequiredCount != counts[2] || warnCount != counts[3]
                    || skippedCount != counts[4] || failedCount != counts[5]) {
                throw new IllegalArgumentException("BatchDecisionResult 计数与 taskDecisions 不一致");
            }
        }

        private static int[] deriveCounts(List<TaskDecision> tasks) {
            int autoSel = 0, autoAcc = 0, manual = 0, warn = 0, skipped = 0, failed = 0;
            for (TaskDecision t : tasks) {
                for (SlotDecision d : t.slotDecisions()) {
                    switch (d.status()) {
                        case AUTO_SELECTED -> autoSel++;
                        case AUTO_ACCEPTED -> autoAcc++;
                        case MANUAL_SELECTION_REQUIRED -> manual++;
                        case WARN -> warn++;
                        case SKIPPED -> skipped++;
                        case FAILED -> failed++;
                    }
                }
            }
            return new int[]{autoSel, autoAcc, manual, warn, skipped, failed};
        }

        /** 统一自动完成计数（单值选择 + 多值接收）。 */
        public int totalAutoCompleted() {
            return autoSelectedCount + autoAcceptedCount;
        }

        /** 工厂：从 taskDecisions 派生计数（防伪造）。 */
        public static BatchDecisionResult of(List<TaskDecision> taskDecisions) {
            int[] c = deriveCounts(taskDecisions == null ? List.of() : taskDecisions);
            return new BatchDecisionResult(taskDecisions, c[0], c[1], c[2], c[3], c[4], c[5]);
        }
    }

    /** 单 Task 决策结果：可含多个裁决项。 */
    public record TaskDecision(
            String taskCorrelationKey,
            List<SlotDecision> slotDecisions
    ) {
        public TaskDecision {
            validateTaskCorrelationKey(taskCorrelationKey);
            slotDecisions = slotDecisions == null || slotDecisions.isEmpty()
                    ? List.of() : List.copyOf(slotDecisions);
            Set<String> slotKeys = new HashSet<>();
            for (SlotDecision decision : slotDecisions) {
                Objects.requireNonNull(decision, "slotDecisions 不得含 null");
                if (!slotKeys.add(decision.slotKey())) {
                    throw new IllegalArgumentException("TaskDecision 不得含重复槽位");
                }
            }
        }
    }

    /**
     * 批量决策入口：
     * <ul>
     *   <li>只捕获受控 {@link AssetDecisionInputException}（业务输入错误 → 该 Task 单一
     *       FAILED，保留既有成功决策也一并作废：Task 整体返回单一 FAILED）；</li>
     *   <li>IllegalStateException / NPE 等程序错误<b>向外传播</b>（不吞）；</li>
     *   <li>同一 Task 汇总多个槽位决策；输出顺序 = 输入顺序；输入不被修改；确定性。</li>
     * </ul>
     */
    public static BatchDecisionResult decideBatch(List<TaskSlotRequest> tasks) {
        Objects.requireNonNull(tasks, "tasks 不能为 null");
        Set<String> taskKeys = new HashSet<>();
        for (TaskSlotRequest task : tasks) {
            Objects.requireNonNull(task, "tasks 不得含 null");
            if (!taskKeys.add(task.taskCorrelationKey())) {
                throw new AssetDecisionInputException("批量请求不得包含重复 taskCorrelationKey");
            }
        }
        List<TaskDecision> results = new ArrayList<>(tasks.size());
        for (TaskSlotRequest task : tasks) {
            List<SlotDecision> slotDecisions = new ArrayList<>();
            try {
                for (SlotRequest req : task.slotRequests()) {
                    slotDecisions.add(req.slot().isMultiValue()
                            ? decideMultiValue(req.slot(), req.candidates(), req.policy(),
                            task.taskCorrelationKey())
                            : decideSingleValue(req.slot(), req.candidates(), req.policy(),
                            req.manualLock(), task.taskCorrelationKey()));
                }
                results.add(new TaskDecision(task.taskCorrelationKey(), slotDecisions));
            } catch (AssetDecisionInputException e) {
                // 业务输入错误：该 Task 整体单一 FAILED（不混合部分成功），detail 不含堆栈/原始输入
                results.add(new TaskDecision(task.taskCorrelationKey(), List.of(
                        SlotDecision.failed("input", slotRoleOf(task), SlotDecision.ReasonCode.NO_INPUT_ERROR,
                                "输入结构非法，该 Task 整体失败"))));
            }
        }
        return BatchDecisionResult.of(results);
    }

    private static AssetRoleRef slotRoleOf(TaskSlotRequest task) {
        for (SlotRequest r : task.slotRequests()) {
            return r.slot().role();
        }
        return AssetRoleRef.standard(AssetRole.ATTACHMENT);
    }
}
