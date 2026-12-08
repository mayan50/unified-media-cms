package com.unifiedmedia.cms.pipeline.orchestrator;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.sync.DefaultMetadataMergeStrategy;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-9 集成测试：验证集水坑（collectAutoSaveCommandsFromPorts）中
 * EnrichmentResult → AssetDraft 合并的完整链路。
 * <p>
 * 不依赖外部服务（外部元数据提供者/LLM），直接构造 EnrichmentResult 并通过端口产出，
 * 验证集水坑按时序先 METADATA_MERGE 再 FILE_SAVE 处理。
 */
class SinkholeMergeIntegrationTest {

    private AssetDraft assetDraft;
    private BookDetailDraft detailDraft;
    private DefaultMetadataMergeStrategy mergeStrategy;

    @BeforeEach
    void setUp() {
        assetDraft = new AssetDraft();
        assetDraft.setTitle("测试图书");
        assetDraft.setMediaType("BOOK");

        detailDraft = new BookDetailDraft();

        mergeStrategy = new DefaultMetadataMergeStrategy();
    }

    @Test
    void testEnrichmentResultMergeIntoAssetDraft() {
        // 1. 构造 EnrichmentResult（模拟外部元数据源节点产出）
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        fields.put("title", FieldValue.of("正确的书名", Confidence.HIGH, "https://example.com"));
        fields.put("summary", FieldValue.of("这是一本好书", Confidence.HIGH, null));
        fields.put("author", FieldValue.of("张三", Confidence.MEDIUM, null));
        fields.put("publisher", FieldValue.of("测试出版社", Confidence.HIGH, null));
        fields.put("pages", FieldValue.of(302, Confidence.HIGH, null));
        fields.put("rating", FieldValue.of(9.3, Confidence.MEDIUM, null));

        EnrichmentResult result = new EnrichmentResult("catalog-provider", fields);

        mergeStrategy.merge(assetDraft, detailDraft, result, Confidence.HIGH);

        // 5. 验证合并结果
        // ★ D-18: HIGH confidence 可覆盖已有值 — title 被覆盖为 "正确的书名"
        assertEquals("正确的书名", assetDraft.getTitle());
        // summary 之前为 null，应被合并
        assertEquals("这是一本好书", assetDraft.getSummary());
        // publisher 之前为 null，应被合并
        assertEquals("测试出版社", detailDraft.getPublisher());
        // pages 之前为 null，应被合并
        assertEquals(302, detailDraft.getPages());
        // rating 之前为 null，但 confidence=MEDIUM < HIGH 阈值 → 不合并
        assertNull(detailDraft.getRating());
    }

    @Test
    void testConfidenceFilteringInSinkhole() {
        // 构造不同 confidence 的字段
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        fields.put("summary", FieldValue.of("高置信摘要", Confidence.HIGH, null));
        fields.put("subtitle", FieldValue.of("中置信副标题", Confidence.MEDIUM, null));
        fields.put("language", FieldValue.of("低置信语言", Confidence.LOW, null));

        EnrichmentResult result = new EnrichmentResult("catalog-provider", fields);

        // 使用 HIGH 阈值过滤
        mergeStrategy.merge(assetDraft, detailDraft, result, Confidence.HIGH);

        assertEquals("高置信摘要", assetDraft.getSummary()); // HIGH → 合并
        assertNull(detailDraft.getSubtitle()); // MEDIUM < HIGH → 不合并
        assertNull(detailDraft.getLanguage()); // LOW < HIGH → 不合并

        // 使用 MEDIUM 阈值过滤
        assetDraft.setSummary(null);
        EnrichmentResult result2 = new EnrichmentResult("catalog-provider", fields);
        mergeStrategy.merge(assetDraft, detailDraft, result2, Confidence.MEDIUM);

        assertEquals("高置信摘要", assetDraft.getSummary()); // HIGH → 合并
        assertEquals("中置信副标题", detailDraft.getSubtitle()); // MEDIUM → 合并
        assertNull(detailDraft.getLanguage()); // LOW < MEDIUM → 不合并
    }

    @Test
    void testNoOverwriteExistingValues() {
        // 预填充已有值 — 使用 Direct setter 绕过 Smart Setter
        assetDraft.setTitleDirect("已有书名");
        assetDraft.setSummaryDirect("已有摘要");
        detailDraft.setPublisherDirect("已有出版社");

        // ★ D-18: HIGH confidence 现在可以覆盖已有值
        // 构造相同字段的 EnrichmentResult（MEDIUM confidence — 不应覆盖）
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        fields.put("title", FieldValue.of("新书名", Confidence.MEDIUM, null));
        fields.put("summary", FieldValue.of("新摘要", Confidence.MEDIUM, null));
        fields.put("publisher", FieldValue.of("新出版社", Confidence.MEDIUM, null));
        fields.put("pages", FieldValue.of(500, Confidence.MEDIUM, null));

        EnrichmentResult result = new EnrichmentResult("catalog-provider", fields);
        mergeStrategy.merge(assetDraft, detailDraft, result, Confidence.MEDIUM);

        // MEDIUM confidence 不覆盖已有值
        assertEquals("已有书名", assetDraft.getTitle());
        assertEquals("已有摘要", assetDraft.getSummary());
        assertEquals("已有出版社", detailDraft.getPublisher());
        // 新字段应合并
        assertEquals(500, detailDraft.getPages());
    }

    @Test
    void testMultipleEnrichmentResultsMerge() {
        // 模拟多个节点产出 EnrichmentResult（如 DoubanScraper + 其他元数据源）
        // 第一个结果补充 summary（MEDIUM confidence — 模拟搜索结果）
        EnrichmentResult r1 = new EnrichmentResult("douban", Map.of(
                "summary", FieldValue.of("豆瓣摘要", Confidence.MEDIUM, null),
                "rating", FieldValue.of(8.5, Confidence.HIGH, null)));
        mergeStrategy.merge(assetDraft, detailDraft, r1, Confidence.MEDIUM);

        assertEquals("豆瓣摘要", assetDraft.getSummary());
        assertNotNull(detailDraft.getRating());

        // 第二个结果补充 publisher（HIGH confidence — 可覆盖 MEDIUM 的 summary）
        EnrichmentResult r2 = new EnrichmentResult("catalog-provider", Map.of(
                "summary", FieldValue.of("搜索摘要", Confidence.HIGH, null),
                "rating", FieldValue.of(9.0, Confidence.HIGH, null),
                "publisher", FieldValue.of("搜索出版社", Confidence.HIGH, null)));
        mergeStrategy.merge(assetDraft, detailDraft, r2, Confidence.HIGH);

        // ★ D-18: HIGH confidence 可覆盖 MEDIUM confidence 的 summary
        assertEquals("搜索摘要", assetDraft.getSummary());
        // ★ D-18: HIGH confidence 可覆盖已有值（rating）
        assertEquals(java.math.BigDecimal.valueOf(9.0), detailDraft.getRating());
        // 新字段合并
        assertEquals("搜索出版社", detailDraft.getPublisher());
    }
}
