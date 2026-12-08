package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 元数据补丁确定性合并（PLUGIN-01C.1 / PLUGIN-03C 二）。
 * <p>
 * PLUGIN-03C 字段级合并规则（每字段独立，优先级是字段级而非整份结果级）：
 * <ol>
 *   <li>人工锁（{@code FieldValue.locked()}）优先，自动化不得覆盖；</li>
 *   <li>高优先级来源非空有效值胜出；高优先级无此字段/空值/无效时低优先级补缺；</li>
 *   <li>相同优先级比 {@link Confidence}；优先级与置信度均相同时按稳定、可复现的
 *       来源 ID（字典序）决胜 —— 绝不依赖线程完成顺序、HashMap 顺序或数据库顺序；</li>
 *   <li>低于阈值的字段丢弃；类型错误 fail fast；</li>
 *   <li>列表/结构化集合保持结构化值并去重（见 {@link #dedupeListValue}），不压成字符串；
 *       来源型集合（externalIds 等）元素自带 source 字段。</li>
 * </ol>
 * 合并产出 {@link MetadataMergeResult}：胜出字段 + 逐字段 {@link MetadataMergeDecision}
 * （安全可观测：采用来源/优先级/置信度/原因，不含敏感数据）。
 */
public final class MetadataPatchMerger {

    private MetadataPatchMerger() {
    }

    /** 默认阈值：MEDIUM。 */
    public static final Confidence DEFAULT_THRESHOLD = Confidence.MEDIUM;

    /** 合并结果：胜出字段（key 顺序 = 首次出现序）+ 逐字段裁决。 */
    public record MetadataMergeResult(Map<String, FieldValue> winners,
                                      List<MetadataMergeDecision> decisions) {}

    /** 兼容旧 API：合并并保留胜出字段结构化值。 */
    public static Map<String, FieldValue> mergeValues(List<?> patches, Confidence threshold) {
        return mergeRanked(toRanked(patches), threshold).winners();
    }

    /** 兼容旧 API：String 摘要。 */
    public static Map<String, String> merge(List<?> patches, Confidence threshold) {
        Map<String, String> out = new LinkedHashMap<>();
        mergeValues(patches, threshold).forEach((k, v) -> out.put(k, String.valueOf(v.value())));
        return out;
    }

    /** PLUGIN-03C：优先级感知合并（输入为带排名补丁；列表元素为来源汇聚稳定顺序）。 */
    public static MetadataMergeResult mergeRanked(List<RankedMetadataPatch> patches, Confidence threshold) {
        Objects.requireNonNull(threshold, "threshold 不能为 null");
        Map<String, FieldValue> winning = new LinkedHashMap<>();
        Map<String, RankedMetadataPatch> winningPatches = new LinkedHashMap<>();
        List<MetadataMergeDecision> decisions = new ArrayList<>();
        Set<String> seenFields = new LinkedHashSet<>();

        for (RankedMetadataPatch patch : patches) {
            for (Map.Entry<String, FieldValue> e : patch.fields().entrySet()) {
                String field = e.getKey();
                FieldValue candidate = normalize(e.getValue());
                if (candidate == null || candidate.confidence() == null
                        || MetadataCompletenessChecker.isMissing(candidate.value())
                        || candidate.confidence().ordinal() > threshold.ordinal()) {
                    continue; // 空值/无效值不能抢占字段；低于阈值丢弃
                }
                if (!seenFields.add(field)) {
                    // 已处理过该字段：按竞争规则再比一次（输入顺序内后面来源也可能补缺/覆盖）
                    FieldValue current = winning.get(field);
                    if (current == null) continue;
                    CompareOutcome outcome = compare(candidate, patch, current, winningPatches.get(field));
                    if (outcome.wins()) {
                        winning.put(field, candidate);
                        winningPatches.put(field, patch);
                        decisions.removeIf(d -> d.field().equals(field));
                        decisions.add(outcome.decision(field, patch));
                    }
                    continue;
                }
                // 首次出现
                winning.put(field, candidate);
                winningPatches.put(field, patch);
                decisions.add(new MetadataMergeDecision(field, patch.sourceId(), patch.sourcePriority(),
                        candidate.confidence(), MetadataMergeDecision.Reason.SINGLE_SOURCE));
            }
        }
        return new MetadataMergeResult(winning, decisions);
    }

    private record CompareOutcome(boolean wins, MetadataMergeDecision.Reason reason) {
        MetadataMergeDecision decision(String field, RankedMetadataPatch patch) {
            return new MetadataMergeDecision(field, patch.sourceId(), patch.sourcePriority(),
                    null, reason);
        }
    }

    private static CompareOutcome compare(FieldValue candidate, RankedMetadataPatch candidatePatch,
                                          FieldValue current, RankedMetadataPatch currentPatch) {
        // 1) 人工锁：锁值不可被非锁覆盖；两个都是锁值时按来源规则
        if (candidate.locked() != current.locked()) {
            return candidate.locked()
                    ? new CompareOutcome(true, MetadataMergeDecision.Reason.MANUAL_LOCK_BLOCKED)
                    : new CompareOutcome(false, MetadataMergeDecision.Reason.MANUAL_LOCK_BLOCKED);
        }
        int cp = candidatePatch != null ? candidatePatch.sourcePriority() : 0;
        int curP = currentPatch != null ? currentPatch.sourcePriority() : 0;
        // 2) 优先级：高优先级有效值胜出；低优先级不得覆盖高优先级
        if (cp != curP) {
            return cp > curP
                    ? new CompareOutcome(true, MetadataMergeDecision.Reason.OVERRIDDEN_BY_PRIORITY)
                    : new CompareOutcome(false, MetadataMergeDecision.Reason.OVERRIDDEN_BY_PRIORITY);
        }
        // 3) 同优先级：置信度
        int byConfidence = Integer.compare(ordinal(candidate.confidence()), ordinal(current.confidence()));
        if (byConfidence != 0) {
            return byConfidence < 0
                    ? new CompareOutcome(true, MetadataMergeDecision.Reason.WON_BY_CONFIDENCE)
                    : new CompareOutcome(false, MetadataMergeDecision.Reason.WON_BY_CONFIDENCE);
        }
        // 4) 稳定来源 ID 顺序（字典序小者胜，可复现）
        String candSrc = candidatePatch != null ? candidatePatch.sourceId() : "";
        String curSrc = currentPatch != null ? currentPatch.sourceId() : "";
        int bySource = candSrc.compareTo(curSrc);
        return bySource < 0
                ? new CompareOutcome(true, MetadataMergeDecision.Reason.WON_BY_SOURCE_ORDER)
                : new CompareOutcome(false, MetadataMergeDecision.Reason.WON_BY_SOURCE_ORDER);
    }

    private static List<RankedMetadataPatch> toRanked(List<?> patches) {
        List<RankedMetadataPatch> ranked = new ArrayList<>();
        for (Object element : patches) {
            if (!(element instanceof EnrichmentResult result)) {
                throw new PortConvergenceException(
                        "元数据补丁端口收到非法元素类型（期望 EnrichmentResult）");
            }
            ranked.add(RankedMetadataPatch.of(result));
        }
        return ranked;
    }

    private static int ordinal(Confidence c) {
        return switch (c) {
            case HIGH -> 0;
            case MEDIUM -> 1;
            case LOW -> 2;
        };
    }

    /** 列表值先做稳定去重；保留置信度、来源和锁语义。 */
    private static FieldValue normalize(FieldValue value) {
        if (value == null || !(value.value() instanceof List<?> list)) return value;
        return new FieldValue(dedupeListValue(list), value.confidence(), value.sourceUrl(), value.locked());
    }

    /**
     * PLUGIN-03C 二.2(7)：列表字段结构化去重 —— 按元素的稳定字符串键（LinkedHashMap
     * 序）去重；绝不压成字符串；保留来源信息（元素自带 source 字段）。
     */
    public static List<Object> dedupeListValue(List<?> list) {
        if (list == null) return List.of();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<Object> out = new ArrayList<>();
        for (Object item : list) {
            String key = stableKey(item);
            if (seen.add(key)) {
                out.add(item);
            }
        }
        return out;
    }

    private static String stableKey(Object item) {
        if (item instanceof Map<?, ?> m) {
            List<String> parts = new ArrayList<>();
            new TreeMap<>(m).forEach((k, v) -> parts.add(k + "=" + v));
            return String.join("|", parts);
        }
        return String.valueOf(item);
    }
}
