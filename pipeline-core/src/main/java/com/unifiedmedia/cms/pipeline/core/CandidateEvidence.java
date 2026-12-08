package com.unifiedmedia.cms.pipeline.core;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 候选证据（PLUGIN-01B.1 收紧）— 结构化的"为什么这个候选可信"模型。
 * <p>
 * <b>安全模型：</b>
 * <ul>
 *   <li>expected/actual 只接受<b>受控安全标量</b>（{@link EvidenceValue} 白名单：
 *       String / Boolean / Integer / Long / Double(有限) / UUID），绝不调用任意
 *       {@code Object.toString()} —— 恶意 DTO 的 toString 返回密钥也不会进入摘要；</li>
 *   <li>摘要统一截断至 {@link #MAX_VALUE_SUMMARY_LENGTH}，控制字符被剔除；</li>
 *   <li>{@link #toString()} 只输出计数与枚举，<b>不输出</b> expected/actual 摘要原文；</li>
 *   <li>异常消息不回显摘要原值。</li>
 * </ul>
 * <p>
 * <b>evidenceType 不再是自由字符串：</b>由 {@link ReasonCode} 派生（{@link #evidenceType()}），
 * 消除 type 与 reasonCode 矛盾的可能。
 * <p>
 * <b>idExact 相等验证：</b>{@link #idExact(EvidenceValue, EvidenceValue, double)} 规范化
 * （String trim + 小写）后必须严格相等才产生 {@code ID_EXACT_MATCH}；不相等抛
 * {@link IllegalArgumentException}（拒绝构造）。null/空白 ID 拒绝。
 * {@code fieldMatch} 不相等时不得标记精确匹配（改用 {@link #fieldMismatch} 或拒绝）。
 * {@code titleSimilarity} 对越界值<b>拒绝</b>而非静默 clamp。
 * <p>不可变值对象。
 *
 * @param evidenceType      证据类型（由 reasonCode 派生的受控标识）
 * @param comparedField     对比字段名（≤64，无控制字符），可 null
 * @param expectedSummary   期望值摘要（截断脱敏）
 * @param actualSummary     实际值摘要（截断脱敏）
 * @param matchStrength     匹配强度 [0,1]（越界严格拒绝）
 * @param sourceReliability 来源可靠度 [0,1]（越界严格拒绝）
 * @param reasonCode        受控原因码
 */
public record CandidateEvidence(
        String evidenceType,
        String comparedField,
        String expectedSummary,
        String actualSummary,
        double matchStrength,
        double sourceReliability,
        ReasonCode reasonCode
) {

    /** 摘要最大长度（超出截断加省略号）。 */
    public static final int MAX_VALUE_SUMMARY_LENGTH = 64;
    /** comparedField 最大长度。 */
    public static final int MAX_FIELD_LENGTH = 64;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");
    private static final Pattern FIELD_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

    /** 受控原因码 — 禁止自由字符串。 */
    public enum ReasonCode {
        ID_EXACT_MATCH,
        ID_MISMATCH,
        FIELD_EXACT_MATCH,
        FIELD_MISMATCH,
        TITLE_SIMILARITY,
        SOURCE_PRIORITY,
        MANUAL_LOCK,
        CONFLICT,
        INSUFFICIENT_EVIDENCE,
        DUPLICATE_REMOVED,
        OTHER
    }

    /**
     * 受控安全标量（PLUGIN-01B.1）— 证据值的唯一合法载体。
     * 白名单：String（≤256、无控制字符）/ Boolean / Integer / Long / Double(有限) / UUID。
     * 封闭构造，外部无法传入任意对象。
     */
    public static final class EvidenceValue {
        private static final int MAX_STRING_LENGTH = 256;
        private final Object value;

        private EvidenceValue(Object value) {
            this.value = value;
        }

        public static EvidenceValue of(String s) {
            if (s == null || s.isBlank() || s.length() > MAX_STRING_LENGTH
                    || CONTROL_CHARS.matcher(s).find()) {
                throw new IllegalArgumentException("证据字符串值非法（null/空白/超长/控制字符）");
            }
            return new EvidenceValue(s);
        }

        public static EvidenceValue of(boolean b) { return new EvidenceValue(b); }

        public static EvidenceValue of(int i) { return new EvidenceValue(i); }

        public static EvidenceValue of(long l) { return new EvidenceValue(l); }

        public static EvidenceValue of(double d) {
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("证据数值不得为 NaN/Infinity");
            }
            return new EvidenceValue(d);
        }

        public static EvidenceValue of(UUID u) {
            Objects.requireNonNull(u, "证据 UUID 不得为 null");
            return new EvidenceValue(u);
        }

        /** 规范化形态：String → trim + 小写；其余原样。 */
        String normalized() {
            if (value instanceof String s) return s.trim().toLowerCase(Locale.ROOT);
            return String.valueOf(value);
        }

        String summaryText() {
            return String.valueOf(value);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof EvidenceValue that)) return false;
            return normalized().equals(that.normalized());
        }

        @Override
        public int hashCode() {
            return normalized().hashCode();
        }
    }

    public CandidateEvidence {
        Objects.requireNonNull(reasonCode, "reasonCode 不能为 null");
        evidenceType = deriveType(reasonCode);
        if (comparedField != null) {
            if (comparedField.isBlank() || comparedField.length() > MAX_FIELD_LENGTH
                    || !FIELD_PATTERN.matcher(comparedField).matches()) {
                throw new IllegalArgumentException("comparedField 非法（空白/超长/非法字符）");
            }
        } else {
            comparedField = null;
        }
        requireScore("matchStrength", matchStrength);
        requireScore("sourceReliability", sourceReliability);
        expectedSummary = summarize(expectedSummary);
        actualSummary = summarize(actualSummary);
        validateReasonShape(reasonCode, comparedField, expectedSummary, actualSummary, matchStrength);
    }

    private static void validateReasonShape(ReasonCode reasonCode, String comparedField,
                                            String expectedSummary, String actualSummary,
                                            double matchStrength) {
        String expected = normalizeSummary(expectedSummary);
        String actual = normalizeSummary(actualSummary);
        switch (reasonCode) {
            case ID_EXACT_MATCH -> {
                if (!"externalId".equals(comparedField) || expected == null || !expected.equals(actual)
                        || matchStrength != 1.0) {
                    throw new IllegalArgumentException("ID_EXACT_MATCH 证据形态非法");
                }
            }
            case ID_MISMATCH -> {
                if (!"externalId".equals(comparedField) || expected == null || actual == null
                        || expected.equals(actual) || matchStrength != 0.0) {
                    throw new IllegalArgumentException("ID_MISMATCH 证据形态非法");
                }
            }
            case FIELD_EXACT_MATCH -> {
                if (comparedField == null || expected == null || !expected.equals(actual)
                        || matchStrength != 1.0) {
                    throw new IllegalArgumentException("FIELD_EXACT_MATCH 证据形态非法");
                }
            }
            case FIELD_MISMATCH -> {
                if (comparedField == null || expected == null || actual == null
                        || expected.equals(actual) || matchStrength != 0.0) {
                    throw new IllegalArgumentException("FIELD_MISMATCH 证据形态非法");
                }
            }
            case TITLE_SIMILARITY -> {
                if (!"title".equals(comparedField) || expectedSummary != null || actualSummary != null) {
                    throw new IllegalArgumentException("TITLE_SIMILARITY 证据形态非法");
                }
            }
            default -> {
                // 其余受控原因不声称 expected/actual 之间存在精确关系。
            }
        }
    }

    private static String normalizeSummary(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String deriveType(ReasonCode code) {
        return switch (code) {
            case ID_EXACT_MATCH -> "ID_EXACT";
            case ID_MISMATCH -> "ID_MISMATCH";
            case FIELD_EXACT_MATCH -> "FIELD_MATCH";
            case FIELD_MISMATCH -> "FIELD_MISMATCH";
            case TITLE_SIMILARITY -> "TITLE_SIMILARITY";
            case MANUAL_LOCK -> "MANUAL_LOCK";
            default -> "GENERIC";
        };
    }

    // ==================== 工厂 ====================

    /**
     * 外部 ID 精确一致证据 — 规范化后严格相等才构造；不相等<b>拒绝</b>（不产生
     * 假 ID_EXACT_MATCH；调用方需要表达"不匹配"时使用 {@link #idMismatch}）。
     * null/空白 ID 拒绝（由 EvidenceValue 校验）。
     */
    public static CandidateEvidence idExact(EvidenceValue expected, EvidenceValue actual,
                                            double sourceReliability) {
        Objects.requireNonNull(expected, "expected 不能为 null");
        Objects.requireNonNull(actual, "actual 不能为 null");
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("idExact 要求两值规范化后相等（不相等请使用 idMismatch）");
        }
        return new CandidateEvidence("ID_EXACT", "externalId",
                summarize(expected.summaryText()), summarize(actual.summaryText()),
                1.0, sourceReliability, ReasonCode.ID_EXACT_MATCH);
    }

    /** 外部 ID 不匹配证据（显式表达冲突，绝不标记 ID_EXACT_MATCH）。 */
    public static CandidateEvidence idMismatch(EvidenceValue expected, EvidenceValue actual,
                                               double sourceReliability) {
        Objects.requireNonNull(expected, "expected 不能为 null");
        Objects.requireNonNull(actual, "actual 不能为 null");
        return new CandidateEvidence("ID_MISMATCH", "externalId",
                summarize(expected.summaryText()), summarize(actual.summaryText()),
                0.0, sourceReliability, ReasonCode.ID_MISMATCH);
    }

    /**
     * 字段精确匹配证据 — expected/actual 规范化后相等才标记 FIELD_EXACT_MATCH；
     * 不相等时产生 FIELD_MISMATCH（分数 0）。
     */
    public static CandidateEvidence fieldMatch(String comparedField, EvidenceValue expected,
                                               EvidenceValue actual, double sourceReliability) {
        Objects.requireNonNull(expected, "expected 不能为 null");
        Objects.requireNonNull(actual, "actual 不能为 null");
        boolean equal = expected.equals(actual);
        return new CandidateEvidence(equal ? "FIELD_MATCH" : "FIELD_MISMATCH", comparedField,
                summarize(expected.summaryText()), summarize(actual.summaryText()),
                equal ? 1.0 : 0.0, sourceReliability,
                equal ? ReasonCode.FIELD_EXACT_MATCH : ReasonCode.FIELD_MISMATCH);
    }

    /** 标题相似度证据（越界<b>拒绝</b>，不静默 clamp）。 */
    public static CandidateEvidence titleSimilarity(double similarity, double sourceReliability) {
        requireScore("similarity", similarity);
        return new CandidateEvidence("TITLE_SIMILARITY", "title",
                null, null, similarity, sourceReliability, ReasonCode.TITLE_SIMILARITY);
    }

    // ==================== 内部 ====================

    private static String summarize(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("[\\x00-\\x1f\\x7f]", "");
        if (s.length() <= MAX_VALUE_SUMMARY_LENGTH) return s;
        return s.substring(0, MAX_VALUE_SUMMARY_LENGTH - 1) + "…";
    }

    private static void requireScore(String field, double score) {
        if (Double.isNaN(score) || Double.isInfinite(score)
                || score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException(field + " 必须在 [0,1] 内且非 NaN/Infinity");
        }
    }

    /** toString 不输出 expected/actual 摘要原文。 */
    @Override
    public String toString() {
        return "CandidateEvidence{type=" + evidenceType + ", field=" + comparedField
                + ", strength=" + matchStrength + ", reliability=" + sourceReliability
                + ", reason=" + reasonCode + "}";
    }
}
