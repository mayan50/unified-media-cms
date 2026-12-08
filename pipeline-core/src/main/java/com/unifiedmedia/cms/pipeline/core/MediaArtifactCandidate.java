package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 通用媒体资产候选（PLUGIN-01B.1 收紧）— 封面不再是特殊字段：任何媒体附件/主体文件
 * 都是候选，由 {@code mediaCategory + role + mediaFormat} 表达语义。
 * <p>
 * <b>不变量（全部构造期强制）：</b>
 * <ul>
 *   <li>candidateId：{@code [a-z0-9][a-z0-9:._-]{1,127}} 全小写稳定 ID 规则
 *       （禁引号/反斜杠/空格/大写/控制字符）；</li>
 *   <li>slot：<b>必填</b>且格式稳定（{@code [a-z][a-z0-9_-]{0,63}}）——正常候选不得为空；
 *       非法 fixture 用 {@link #invalid} 独立模型表达，不污染正常不变量；</li>
 *   <li>source：≤64，{@code [a-z][a-z0-9-]{0,63}}；</li>
 *   <li>sourceRecordId：可空；非空时 ≤128、无控制字符/引号/反斜杠；</li>
 *   <li>logicalName：可空；非空时仅逻辑文件名 —— 禁 {@code /}、{@code \}、{@code ..}、
 *       绝对路径，≤255；</li>
 *   <li>confidenceScore：[0,1] <b>严格</b>拒绝越界（容差仅用于比较，不放宽构造）；</li>
 *   <li>contentHash：{@code [0-9a-f]{8,128}} 小写十六进制；语义为候选去重键，
 *       <b>不是</b>安全完整性校验；</li>
 *   <li>attributes：白名单标量 + 总体资源预算（见 {@link #sanitizeAttributes}）。</li>
 * </ul>
 * 不可变值对象；toString 不输出 sourceReference。
 */
public record MediaArtifactCandidate(
        String candidateId,
        MediaCategory mediaCategory,
        MediaFormat mediaFormat,
        AssetRoleRef role,
        String slot,
        String source,
        String sourceRecordId,
        MediaSourceReference sourceReference,
        double confidenceScore,
        List<CandidateEvidence> evidence,
        String contentHash,
        String logicalName,
        Integer order,
        Map<String, Object> attributes,
        boolean invalid,
        String invalidReason
) {

    /** 分数比较容差（仅用于比较；构造期严格拒绝越界）。 */
    public static final double SCORE_EPSILON = 1e-6;
    /** attributes 最大嵌套深度。 */
    public static final int MAX_ATTRIBUTES_DEPTH = 4;
    /** attributes 最大键数（顶层）。 */
    public static final int MAX_ATTRIBUTES_KEYS = 32;
    /** attributes 单字符串最大长度。 */
    public static final int MAX_ATTRIBUTE_STRING_LENGTH = 256;
    /** attributes 单列表最大元素数。 */
    public static final int MAX_ATTRIBUTE_LIST_SIZE = 64;
    /** attributes 总节点预算（key+value 计数）。 */
    public static final int MAX_ATTRIBUTE_NODES = 256;
    /** attributes 总字符预算（近似大小）。 */
    public static final int MAX_ATTRIBUTE_TOTAL_CHARS = 8192;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9:._-]{0,127}");
    private static final Pattern SLOT_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern SOURCE_PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern HASH_PATTERN = Pattern.compile("[0-9a-f]{8,128}");
    private static final Pattern RECORD_ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Pattern LOGICAL_NAME_PATTERN = Pattern.compile("[^/\\\\]{1,255}");

    public MediaArtifactCandidate {
        Objects.requireNonNull(candidateId, "candidateId 不能为 null");
        Objects.requireNonNull(mediaCategory, "mediaCategory 不能为 null");
        Objects.requireNonNull(mediaFormat, "mediaFormat 不能为 null（未知显式传 UNKNOWN）");
        Objects.requireNonNull(role, "role 不能为 null");
        Objects.requireNonNull(source, "source 不能为 null");
        Objects.requireNonNull(sourceReference, "sourceReference 不能为 null（候选必须可追溯来源）");
        Objects.requireNonNull(slot, "slot 不能为 null（正常候选必须声明槽位；非法 fixture 用 invalid() 工厂）");
        if (candidateId.isBlank() || !ID_PATTERN.matcher(candidateId).matches()) {
            throw new IllegalArgumentException("candidateId 非法：须为 1-128 个 [a-z0-9:._-] 字符");
        }
        if (!SOURCE_PATTERN.matcher(source).matches()) {
            throw new IllegalArgumentException("source 非法：须为 1-64 个 [a-z0-9-] 字符");
        }
        if (slot.isBlank() || !SLOT_PATTERN.matcher(slot).matches()) {
            throw new IllegalArgumentException("slot 非法：须为 1-64 个 [a-z0-9_-] 字符");
        }
        if (sourceRecordId != null) {
            if (sourceRecordId.length() > 128 || CONTROL_CHARS.matcher(sourceRecordId).find()
                    || !RECORD_ID_PATTERN.matcher(sourceRecordId).matches()) {
                throw new IllegalArgumentException("sourceRecordId 非法（超长/控制字符/非法字符）");
            }
        }
        if (logicalName != null) {
            if (logicalName.isBlank() || logicalName.length() > 255
                    || !LOGICAL_NAME_PATTERN.matcher(logicalName).matches()
                    || logicalName.contains("..")) {
                throw new IllegalArgumentException("logicalName 非法：只能是纯逻辑文件名（禁 / \\ .. 绝对路径）");
            }
        }
        // 构造期严格拒绝越界分数（不放宽）
        if (Double.isNaN(confidenceScore) || Double.isInfinite(confidenceScore)
                || confidenceScore < 0.0 || confidenceScore > 1.0) {
            throw new IllegalArgumentException("confidenceScore 必须严格在 [0,1] 内且非 NaN/Infinity");
        }
        if (contentHash != null && !HASH_PATTERN.matcher(contentHash).matches()) {
            throw new IllegalArgumentException("contentHash 非法：应为 8-128 位小写十六进制（仅作去重键，非安全校验）");
        }
        if (invalid && (invalidReason == null || invalidReason.isBlank())) {
            throw new IllegalArgumentException("invalid=true 时必须提供 invalidReason");
        }
        if (!invalid && invalidReason != null) {
            throw new IllegalArgumentException("invalid=false 时不得提供 invalidReason");
        }
        if (evidence != null) {
            for (CandidateEvidence e : evidence) {
                Objects.requireNonNull(e, "evidence 条目不能为 null");
            }
        }
        evidence = evidence == null || evidence.isEmpty() ? List.of() : List.copyOf(evidence);
        attributes = sanitizeAttributes(attributes);
    }

    // ==================== 工厂 ====================

    /** 合法候选工厂（invalid=false，slot 必填）。 */
    public static MediaArtifactCandidate valid(String candidateId, MediaCategory category,
                                               MediaFormat format, AssetRoleRef role, String slot,
                                               String source, MediaSourceReference reference,
                                               double confidenceScore) {
        return new MediaArtifactCandidate(candidateId, category, format, role, slot, source,
                null, reference, confidenceScore, List.of(), null, null, null,
                Map.of(), false, null);
    }

    /**
     * 非法候选工厂（invalid=true）—— 独立的非法输入模型：slot 固定为 {@code "invalid"}，
     * 不污染正常候选的 slot 必填不变量。
     */
    public static MediaArtifactCandidate invalid(String candidateId, String invalidReason,
                                                 String source, MediaSourceReference reference) {
        return new MediaArtifactCandidate(candidateId, MediaCategory.UNKNOWN, MediaFormat.UNKNOWN,
                AssetRoleRef.standard(AssetRole.ATTACHMENT), "invalid", source,
                null, reference, 0.0, List.of(), null, null, null,
                Map.of(), true, invalidReason);
    }

    // ==================== 便捷访问 ====================

    public boolean isImage() {
        return mediaCategory == MediaCategory.IMAGE;
    }

    public boolean formatKnown() {
        return mediaFormat != MediaFormat.UNKNOWN;
    }

    /** 综合证据分数：单条证据 matchStrength×sourceReliability 的最大值（无证据 → confidenceScore）。 */
    public double effectiveScore() {
        double max = 0.0;
        for (CandidateEvidence e : evidence) {
            max = Math.max(max, e.matchStrength() * e.sourceReliability());
        }
        return Math.max(max, confidenceScore);
    }

    /** 与另一候选分数比较（容差稳定序）：正数表示 this 更高；同分 candidateId 字典序。 */
    public int compareScoreTo(MediaArtifactCandidate other) {
        int c = Double.compare(roundForCompare(effectiveScore()), roundForCompare(other.effectiveScore()));
        if (c != 0) return c;
        return candidateId.compareTo(other.candidateId);
    }

    private static double roundForCompare(double score) {
        return Math.round(score / SCORE_EPSILON) * SCORE_EPSILON;
    }

    // ==================== attributes 白名单深拷贝 + 总预算 ====================

    private static Map<String, Object> sanitizeAttributes(Map<String, Object> input) {
        if (input == null || input.isEmpty()) return Map.of();
        Budget budget = new Budget();
        Map<String, Object> copy = new LinkedHashMap<>();
        if (input.size() > MAX_ATTRIBUTES_KEYS) {
            throw new IllegalArgumentException("attributes 顶层键数超过上限 " + MAX_ATTRIBUTES_KEYS);
        }
        for (Map.Entry<String, Object> e : input.entrySet()) {
            String key = validateKey(e.getKey(), "attributes 顶层键");
            budget.nodes++;
            budget.chars += key.length();
            copy.put(key, sanitizeValue(e.getValue(), 1, budget));
        }
        if (budget.nodes > MAX_ATTRIBUTE_NODES) {
            throw new IllegalArgumentException("attributes 总节点数超过预算 " + MAX_ATTRIBUTE_NODES);
        }
        if (budget.chars > MAX_ATTRIBUTE_TOTAL_CHARS) {
            throw new IllegalArgumentException("attributes 总字符数超过预算 " + MAX_ATTRIBUTE_TOTAL_CHARS);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Object sanitizeValue(Object value, int depth, Budget budget) {
        if (value == null) return null;
        if (depth > MAX_ATTRIBUTES_DEPTH) {
            throw new IllegalArgumentException("attributes 嵌套深度超过上限 " + MAX_ATTRIBUTES_DEPTH);
        }
        if (budget.nodes > MAX_ATTRIBUTE_NODES) {
            throw new IllegalArgumentException("attributes 总节点数超过预算 " + MAX_ATTRIBUTE_NODES);
        }
        if (value instanceof String s) {
            if (s.length() > MAX_ATTRIBUTE_STRING_LENGTH) {
                throw new IllegalArgumentException("attributes 字符串值超过单值上限 " + MAX_ATTRIBUTE_STRING_LENGTH);
            }
            if (CONTROL_CHARS.matcher(s).find()) {
                throw new IllegalArgumentException("attributes 字符串值含控制字符");
            }
            budget.nodes++;
            budget.chars += s.length();
            return s;
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            budget.nodes++;
            budget.chars += String.valueOf(value).length();
            return value;
        }
        if (value instanceof Double d) {
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("attributes 数值不得为 NaN/Infinity");
            }
            budget.nodes++;
            budget.chars += String.valueOf(d).length();
            return d;
        }
        if (value instanceof Float f) {
            if (f.isNaN() || f.isInfinite()) {
                throw new IllegalArgumentException("attributes 数值不得为 NaN/Infinity");
            }
            budget.nodes++;
            budget.chars += String.valueOf(f).length();
            return f.doubleValue();
        }
        if (value instanceof List<?> list) {
            if (list.size() > MAX_ATTRIBUTE_LIST_SIZE) {
                throw new IllegalArgumentException("attributes 列表超过单表上限 " + MAX_ATTRIBUTE_LIST_SIZE);
            }
            budget.nodes++;
            List<Object> copy = new ArrayList<>();
            for (Object item : list) {
                copy.add(sanitizeValue(item, depth + 1, budget));
            }
            return Collections.unmodifiableList(copy);
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > MAX_ATTRIBUTES_KEYS) {
                throw new IllegalArgumentException("attributes 嵌套 Map 单层键数超过上限 " + MAX_ATTRIBUTES_KEYS);
            }
            budget.nodes++;
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("attributes 嵌套 Map 的键必须为 String");
                }
                String k = validateKey(key, "attributes 嵌套键");
                budget.chars += k.length();
                copy.put(k, sanitizeValue(e.getValue(), depth + 1, budget));
            }
            return Collections.unmodifiableMap(copy);
        }
        // 内部诊断（类型名）与业务错误消息区分：不回显用户数据
        throw new IllegalArgumentException("attributes 只允许 JSON 安全标量/集合（白名单类型）");
    }

    private static String validateKey(String key, String what) {
        if (key == null || key.isBlank() || key.length() > 64 || CONTROL_CHARS.matcher(key).find()) {
            throw new IllegalArgumentException(what + "非法（空/超长/控制字符）");
        }
        return key;
    }

    private static final class Budget {
        int nodes;
        int chars;
    }

    private static void requireScore(double score) {
        if (Double.isNaN(score) || Double.isInfinite(score) || score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("confidenceScore 必须严格在 [0,1] 内且非 NaN/Infinity");
        }
    }

    /** toString 不输出 sourceReference（可能含敏感 query）。 */
    @Override
    public String toString() {
        return "MediaArtifactCandidate{id=" + candidateId + ", category=" + mediaCategory
                + ", format=" + mediaFormat + ", role=" + role + ", slot=" + slot
                + ", source=" + source + ", score=" + confidenceScore
                + ", evidence=" + evidence.size() + ", invalid=" + invalid + "}";
    }
}
