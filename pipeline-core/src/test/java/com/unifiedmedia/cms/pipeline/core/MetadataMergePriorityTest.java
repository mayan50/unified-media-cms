package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-03C 9.1：字段级合并规则矩阵（10 种情况，纯核心，无 Spring/JPA/PF4J）。
 * 优先级：-1000..1000，值越大越高；人工锁 > 优先级 > 置信度 > 稳定来源 ID 序；
 * 高优先级缺失/空值 → 低优先级填充；列表字段结构化去重；决策可安全序列化。
 */
class MetadataMergePriorityTest {

    private static FieldValue fv(String v, Confidence c) { return FieldValue.of(v, c); }
    private static RankedMetadataPatch patch(String id, int priority, Map<String, FieldValue> fields) {
        return new RankedMetadataPatch(id, priority, fields);
    }

    @Test
    @DisplayName("1. 高优先级有效值胜出（永不覆盖）")
    void highPriorityWins() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("llm", 0, Map.of("title", fv("LLM标题", Confidence.HIGH))),
                patch("jjwxc", 100, Map.of("title", fv("晋江标题", Confidence.MEDIUM)))),
                Confidence.MEDIUM);
        assertEquals("晋江标题", result.winners().get("title").value());
        assertTrue(result.decisions().stream().anyMatch(d ->
                "title".equals(d.field())
                        && d.reason() == MetadataMergeDecision.Reason.OVERRIDDEN_BY_PRIORITY
                        && "jjwxc".equals(d.adoptedSourceId())));
    }

    @Test
    @DisplayName("2. 低优先级不得覆盖高优先级（处理顺序无关）")
    void lowPriorityNeverOverwrites() {
        // jjwxc（高）先到，llm（低）后到 —— 顺序反转后结果必须一致
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("jjwxc", 100, Map.of("title", fv("晋江标题", Confidence.MEDIUM))),
                patch("llm", 0, Map.of("title", fv("LLM标题", Confidence.HIGH)))),
                Confidence.MEDIUM);
        assertEquals("晋江标题", result.winners().get("title").value());
    }

    @Test
    @DisplayName("3. 高优先级缺失 → 低优先级填充")
    void lowerPriorityFillsMissing() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("jjwxc", 100, Map.of("summary", fv("晋江简介", Confidence.MEDIUM))),
                patch("douban", 50, Map.of("title", fv("豆瓣标题", Confidence.MEDIUM),
                        "summary", fv("豆瓣简介", Confidence.HIGH)))),
                Confidence.MEDIUM);
        // summary：jjwxc 优先级高（即使置信度低）→ 胜出
        assertEquals("晋江简介", result.winners().get("summary").value());
        // title：jjwxc 缺失 → douban 填充
        assertEquals("豆瓣标题", result.winners().get("title").value());
        assertTrue(result.decisions().stream().anyMatch(d ->
                d.reason() == MetadataMergeDecision.Reason.SINGLE_SOURCE));
    }

    @Test
    @DisplayName("高优先级空值不抢占字段，低优先级有效值补齐")
    void lowerPriorityFillsBlankOrEmptyValue() {
        var blank = MetadataPatchMerger.mergeRanked(List.of(
                patch("high", 100, Map.of("title", fv("   ", Confidence.HIGH))),
                patch("low", 10, Map.of("title", fv("有效标题", Confidence.MEDIUM)))),
                Confidence.MEDIUM);
        assertEquals("有效标题", blank.winners().get("title").value());

        var emptyList = MetadataPatchMerger.mergeRanked(List.of(
                patch("high", 100, Map.of("tags", FieldValue.of(List.of(), Confidence.HIGH))),
                patch("low", 10, Map.of("tags", FieldValue.of(List.of("完结"), Confidence.MEDIUM)))),
                Confidence.MEDIUM);
        assertEquals(List.of("完结"), emptyList.winners().get("tags").value());
    }

    @Test
    @DisplayName("4. 相等优先级 → 置信度高者胜")
    void equalPriorityConfidenceDecides() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("a", 10, Map.of("title", fv("低置信标题", Confidence.MEDIUM))),
                patch("b", 10, Map.of("title", fv("高置信标题", Confidence.HIGH)))),
                Confidence.MEDIUM);
        assertEquals("高置信标题", result.winners().get("title").value());
        assertTrue(result.decisions().stream().anyMatch(d ->
                d.reason() == MetadataMergeDecision.Reason.WON_BY_CONFIDENCE));
    }

    @Test
    @DisplayName("5. 相等优先级 + 相等置信度 → 稳定来源 ID 序（字典序小者胜，与输入顺序无关）")
    void equalPriorityAndConfidenceStableSourceOrder() {
        var forward = MetadataPatchMerger.mergeRanked(List.of(
                patch("douban", 0, Map.of("title", fv("豆瓣标题", Confidence.HIGH))),
                patch("jjwxc", 0, Map.of("title", fv("晋江标题", Confidence.HIGH)))),
                Confidence.MEDIUM);
        var backward = MetadataPatchMerger.mergeRanked(List.of(
                patch("jjwxc", 0, Map.of("title", fv("晋江标题", Confidence.HIGH))),
                patch("douban", 0, Map.of("title", fv("豆瓣标题", Confidence.HIGH)))),
                Confidence.MEDIUM);
        assertEquals("豆瓣标题", forward.winners().get("title").value());
        assertEquals("豆瓣标题", backward.winners().get("title").value());
        assertTrue(backward.decisions().stream().anyMatch(d ->
                d.reason() == MetadataMergeDecision.Reason.WON_BY_SOURCE_ORDER));
    }

    @Test
    @DisplayName("6. 人工锁字段不可被自动化覆盖（即使优先级更高）")
    void manualLockBlocksAutomation() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("manual", 0, Map.of("title", FieldValue.locked("人工标题", Confidence.MEDIUM))),
                patch("jjwxc", 100, Map.of("title", fv("晋江标题", Confidence.HIGH)))),
                Confidence.MEDIUM);
        assertEquals("人工标题", result.winners().get("title").value());
        assertTrue(result.winners().get("title").locked());
    }

    @Test
    @DisplayName("7. 低于阈值的字段丢弃（宁缺毋滥）")
    void belowThresholdDiscarded() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("a", 100, Map.of("title", fv("低可信标题", Confidence.LOW)))),
                Confidence.MEDIUM);
        assertFalse(result.winners().containsKey("title"));
        assertTrue(result.decisions().isEmpty());
    }

    @Test
    @DisplayName("8. 不同字段各自独立裁决（优先级是字段级而非结果级）")
    void priorityIsFieldLevel() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("jjwxc", 100, Map.of("title", fv("晋江标题", Confidence.MEDIUM))),
                patch("douban", 50, Map.of("rating", fv("8.5", Confidence.MEDIUM),
                        "title", fv("豆瓣标题", Confidence.MEDIUM)))),
                Confidence.MEDIUM);
        assertEquals("晋江标题", result.winners().get("title").value());
        assertEquals("8.5", result.winners().get("rating").value());
    }

    @Test
    @DisplayName("9. 列表字段结构化去重（保留结构，跨来源去重）")
    void listFieldsDedupeStructured() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("a", 10, Map.of("tags", FieldValue.of(List.of("玄幻", "修仙"), Confidence.HIGH))),
                patch("b", 10, Map.of("tags", FieldValue.of(List.of("修仙", "冒险"), Confidence.HIGH)))),
                Confidence.MEDIUM);
        // 高优先级相同 + 置信度相同 → 来源序（a < b）胜出；值保持结构不去交叉
        Object tags = result.winners().get("tags").value();
        assertInstanceOf(List.class, tags);
        assertEquals(List.of("玄幻", "修仙"), tags);
    }

    @Test
    @DisplayName("胜出列表内部稳定去重且不改变结构")
    void winningListIsDeduplicated() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("a", 10, Map.of("tags",
                        FieldValue.of(List.of("玄幻", "玄幻", "冒险"), Confidence.HIGH)))),
                Confidence.MEDIUM);
        assertEquals(List.of("玄幻", "冒险"), result.winners().get("tags").value());
    }

    @Test
    @DisplayName("10. 决策可安全说明（无值泄漏：只有字段名/来源/优先级/原因）")
    void decisionsSafeSummary() {
        var result = MetadataPatchMerger.mergeRanked(List.of(
                patch("jjwxc", 100, Map.of("title", fv("机密书名", Confidence.HIGH)))),
                Confidence.MEDIUM);
        String summary = result.decisions().toString();
        assertTrue(summary.contains("title"));
        assertTrue(summary.contains("jjwxc"));
        assertFalse(summary.contains("机密书名"));
    }

    @Test
    @DisplayName("兼容：EnrichmentResult 三参构造（优先级经类型化补丁传递）")
    void enrichmentResultPriorityFlows() {
        var er = new EnrichmentResult("jjwxc", Map.of("title", fv("标题", Confidence.MEDIUM)), 42);
        assertEquals(42, er.sourcePriority());
        var ranked = RankedMetadataPatch.of(er);
        assertEquals(42, ranked.sourcePriority());
        assertEquals("jjwxc", ranked.sourceId());
        // 越界优先级拒绝
        assertThrows(IllegalArgumentException.class,
                () -> new EnrichmentResult("x", Map.of(), 1001));
    }
}
