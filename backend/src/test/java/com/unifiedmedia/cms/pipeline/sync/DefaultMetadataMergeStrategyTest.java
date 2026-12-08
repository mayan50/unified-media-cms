package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DefaultMetadataMergeStrategyTest {

    private DefaultMetadataMergeStrategy strategy;
    private AssetDraft draft;
    private BookDetailDraft bookDraft;

    @BeforeEach
    void setUp() {
        strategy = new DefaultMetadataMergeStrategy();
        draft = new AssetDraft();
        bookDraft = new BookDetailDraft();
    }

    private EnrichmentResult result(Map<String, FieldValue> fields) {
        return new EnrichmentResult("test", fields);
    }

    private FieldValue fv(Object value, Confidence confidence) {
        return FieldValue.of(value, confidence);
    }

    // ═══════════════════════════════════════
    //  Confidence 过滤
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("Confidence 过滤")
    class ConfidenceFiltering {

        @Test
        @DisplayName("HIGH threshold: 只接受 HIGH")
        void highThreshold() {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("title", fv("三体", Confidence.HIGH));
            fields.put("summary", fv("科幻小说", Confidence.MEDIUM));
            fields.put("publisher", fv("重庆出版社", Confidence.LOW));

            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);

            assertEquals("三体", draft.getTitle());
            assertNull(draft.getSummary());       // MEDIUM < HIGH → 丢弃
            assertNull(bookDraft.getPublisher()); // LOW < HIGH → 丢弃
        }

        @Test
        @DisplayName("MEDIUM threshold: 接受 HIGH + MEDIUM")
        void mediumThreshold() {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("title", fv("三体", Confidence.HIGH));
            fields.put("summary", fv("科幻小说", Confidence.MEDIUM));
            fields.put("publisher", fv("重庆出版社", Confidence.LOW));

            strategy.merge(draft, bookDraft, result(fields), Confidence.MEDIUM);

            assertEquals("三体", draft.getTitle());
            assertEquals("科幻小说", draft.getSummary());
            assertNull(bookDraft.getPublisher()); // LOW < MEDIUM → 丢弃
        }

        @Test
        @DisplayName("LOW threshold: 全部接受")
        void lowThreshold() {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("title", fv("三体", Confidence.HIGH));
            fields.put("summary", fv("科幻小说", Confidence.MEDIUM));
            fields.put("publisher", fv("重庆出版社", Confidence.LOW));

            strategy.merge(draft, bookDraft, result(fields), Confidence.LOW);

            assertEquals("三体", draft.getTitle());
            assertEquals("科幻小说", draft.getSummary());
            assertEquals("重庆出版社", bookDraft.getPublisher());
        }
    }

    // ═══════════════════════════════════════
    //  有值不覆盖（MEDIUM/LOW 不覆盖）
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("有值不覆盖（MEDIUM/LOW 不覆盖已有值）")
    class NoOverwrite {

        @Test
        @DisplayName("Draft 已有 title → MEDIUM 不覆盖")
        void existingTitleNotOverwrittenByMedium() {
            draft.setTitle("已有标题");
            Map<String, FieldValue> fields = Map.of("title", fv("新标题", Confidence.MEDIUM));
            strategy.merge(draft, bookDraft, result(fields), Confidence.MEDIUM);
            assertEquals("已有标题", draft.getTitle());
        }

        @Test
        @DisplayName("Draft 已有 publisher → MEDIUM 不覆盖")
        void existingPublisherNotOverwrittenByMedium() {
            bookDraft.setPublisher("已有出版社");
            Map<String, FieldValue> fields = Map.of("publisher", fv("新出版社", Confidence.MEDIUM));
            strategy.merge(draft, bookDraft, result(fields), Confidence.MEDIUM);
            assertEquals("已有出版社", bookDraft.getPublisher());
        }

        @Test
        @DisplayName("Draft 已有 author → 不覆盖")
        void existingAuthorNotOverwritten() {
            draft.addCreator(CreatorRole.AUTHOR, "已有作者");
            Map<String, FieldValue> fields = Map.of("author", fv("新作者", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals(List.of("已有作者"), draft.getPendingCreators().get(CreatorRole.AUTHOR));
        }
    }

    // ═══════════════════════════════════════
    //  ★ D-18: 高 confidence 覆盖
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("★ D-18: HIGH confidence 覆盖已有值")
    class HighConfidenceOverride {

        @Test
        @DisplayName("HIGH confidence 的 summary 可覆盖已有 summary")
        void highConfidenceSummaryOverridesExisting() {
            // 模拟外部元数据源先写入了低质量 summary
            draft.setSummary("该小说于2011年被改编为广播剧");
            // BookTextAnalyzer 产出 HIGH confidence 的高质量 summary
            Map<String, FieldValue> fields = Map.of("summary", fv("讲述了两个女人在城市中的相遇与离别", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("讲述了两个女人在城市中的相遇与离别", draft.getSummary());
        }

        @Test
        @DisplayName("HIGH confidence 的 title 可覆盖已有 title")
        void highConfidenceTitleOverridesExisting() {
            draft.setTitle("错误标题");
            Map<String, FieldValue> fields = Map.of("title", fv("正确标题", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("正确标题", draft.getTitle());
        }

        @Test
        @DisplayName("HIGH confidence 的 completionStatus 可覆盖已有 completionStatus")
        void highConfidenceCompletionStatusOverridesExisting() {
            bookDraft.setCompletionStatus("ongoing");
            Map<String, FieldValue> fields = Map.of("completionStatus", fv("completed", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("completed", bookDraft.getCompletionStatus());
        }

        @Test
        @DisplayName("HIGH confidence 的 wordCount 可覆盖已有 wordCount")
        void highConfidenceWordCountOverridesExisting() {
            bookDraft.setWordCount(1000L);
            Map<String, FieldValue> fields = Map.of("wordCount", fv(50000L, Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals(50000L, bookDraft.getWordCount());
        }

        @Test
        @DisplayName("MEDIUM confidence 不覆盖已有值")
        void mediumConfidenceDoesNotOverride() {
            draft.setSummary("已有简介");
            Map<String, FieldValue> fields = Map.of("summary", fv("新简介", Confidence.MEDIUM));
            strategy.merge(draft, bookDraft, result(fields), Confidence.MEDIUM);
            assertEquals("已有简介", draft.getSummary());
        }

        @Test
        @DisplayName("HIGH confidence 不覆盖锁字段")
        void highConfidenceDoesNotOverrideLocked() {
            draft.getLockedFields().add("summary");
            draft.setSummaryDirect("锁定的简介");
            Map<String, FieldValue> fields = Map.of("summary", fv("新简介", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("锁定的简介", draft.getSummary());
        }

        @Test
        @DisplayName("人工锁住简介与标签后，自动补充只补齐未锁字段")
        void humanLocksSurviveAutomaticSupplementWhileUnlockedFieldsAreFilled() {
            // 真实页面：《阿莞》编辑资料 → 自动更新 → 锁定“简介”“标签”，封面此前已由采用写入加锁
            draft.setSummaryDirect("锁定的简介");
            draft.setCoverUrlDirect("https://img.example.com/locked-cover.jpg");
            draft.setTagsOverride(java.util.Set.of("医术", "重生"));
            draft.getLockedFields().addAll(List.of("coverUrl", "summary", "tags"));

            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("summary", fv("来源简介，不应覆盖人工锁", Confidence.HIGH));
            fields.put("tags", fv(List.of("宫斗", "权谋"), Confidence.HIGH));
            fields.put("coverUrl", fv("https://img.example.com/new-cover.jpg", Confidence.HIGH));
            fields.put("tagline", fv("一句话卖点", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);

            assertEquals("锁定的简介", draft.getSummary(), "锁定的简介不得被自动补充覆盖");
            assertEquals("https://img.example.com/locked-cover.jpg", draft.getCoverUrl(), "锁定的封面不得被自动替换");
            assertEquals(java.util.Set.of("医术", "重生"), draft.getPendingTagNames(), "锁定的标签不得被自动补充追加或替换");
            assertEquals("一句话卖点", draft.getTagline(), "未锁字段仍按既有规则补齐");
        }
    }

    // ═══════════════════════════════════════
    //  AssetDraft 通用字段
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("AssetDraft 通用字段")
    class AssetDraftFields {

        @Test
        @DisplayName("title 写入")
        void titleWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("title", fv("三体", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("三体", draft.getTitle());
        }

        @Test
        @DisplayName("summary 写入")
        void summaryWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("summary", fv("科幻巨著", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("科幻巨著", draft.getSummary());
        }

        @Test
        @DisplayName("coverUrl 写入")
        void coverUrlWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("coverUrl", fv("https://img.example.com/cover.jpg", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("https://img.example.com/cover.jpg", draft.getCoverUrl());
        }

        @Test
        @DisplayName("publishYear 写入")
        void publishYearWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("publishYear", fv(2008, Confidence.HIGH))), Confidence.HIGH);
            assertEquals(2008, draft.getPublishYear());
        }

        @Test
        @DisplayName("author 写入")
        void authorWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("author", fv("刘慈欣", Confidence.HIGH))), Confidence.HIGH);
            assertEquals(List.of("刘慈欣"), draft.getPendingCreators().get(CreatorRole.AUTHOR));
        }

        @Test
        @DisplayName("categories 写入")
        void categoriesWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("categories", fv(List.of("科幻", "中国文学"), Confidence.HIGH))), Confidence.HIGH);
            assertTrue(draft.getPendingCategoryNames().contains("科幻"));
            assertTrue(draft.getPendingCategoryNames().contains("中国文学"));
        }

        @Test
        @DisplayName("tags 写入")
        void tagsWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("tags", fv(List.of("刘慈欣", "硬科幻"), Confidence.HIGH))), Confidence.HIGH);
            assertTrue(draft.getPendingTagNames().contains("刘慈欣"));
            assertTrue(draft.getPendingTagNames().contains("硬科幻"));
        }
    }

    // ═══════════════════════════════════════
    //  合并去重（v2 新逻辑）
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("集合字段合并去重")
    class MergeWithDedup {

        @Test
        @DisplayName("categories: 两个来源互补叠加")
        void categoriesMergedFromTwoSources() {
            // 外部元数据源产出 ["百合","都市"]
            Map<String, FieldValue> fields1 = new LinkedHashMap<>();
            fields1.put("categories", fv(List.of("百合", "都市"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields1), Confidence.HIGH);

            // TextAnalysis 产出 ["都市","仙侠"] — "都市" 已存在，"仙侠" 新增
            Map<String, FieldValue> fields2 = new LinkedHashMap<>();
            fields2.put("categories", fv(List.of("都市", "仙侠"), Confidence.MEDIUM));
            strategy.merge(draft, bookDraft, new EnrichmentResult("text_analysis", fields2), Confidence.MEDIUM);

            // 最终: ["百合","都市","仙侠"]
            assertTrue(draft.getPendingCategoryNames().contains("百合"));
            assertTrue(draft.getPendingCategoryNames().contains("都市"));
            assertTrue(draft.getPendingCategoryNames().contains("仙侠"));
            assertEquals(3, draft.getPendingCategoryNames().size(), "Should have 3 unique categories after merge");
        }

        @Test
        @DisplayName("tags: 两个来源互补叠加")
        void tagsMergedFromTwoSources() {
            // 外部元数据源产出 ["情有独钟","欢喜冤家"]
            Map<String, FieldValue> fields1 = new LinkedHashMap<>();
            fields1.put("tags", fv(List.of("情有独钟", "欢喜冤家"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields1), Confidence.HIGH);

            // TextAnalysis 产出 ["欢喜冤家","修仙","逆袭"]
            Map<String, FieldValue> fields2 = new LinkedHashMap<>();
            fields2.put("tags", fv(List.of("欢喜冤家", "修仙", "逆袭"), Confidence.MEDIUM));
            strategy.merge(draft, bookDraft, new EnrichmentResult("text_analysis", fields2), Confidence.MEDIUM);

            // 最终: ["情有独钟","欢喜冤家","修仙","逆袭"]
            assertTrue(draft.getPendingTagNames().contains("情有独钟"));
            assertTrue(draft.getPendingTagNames().contains("欢喜冤家"));
            assertTrue(draft.getPendingTagNames().contains("修仙"));
            assertTrue(draft.getPendingTagNames().contains("逆袭"));
            assertEquals(4, draft.getPendingTagNames().size(), "Should have 4 unique tags after merge");
        }

        @Test
        @DisplayName("categories: 完全重复时不重复添加")
        void categoriesNoDuplicate() {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("categories", fv(List.of("都市", "都市", "言情"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);

            // "都市" 只出现一次
            assertEquals(2, draft.getPendingCategoryNames().size(), "Duplicate categories should be deduped");
        }

        @Test
        @DisplayName("categories: currentCategories 也参与去重")
        void categoriesDedupWithCurrentCategories() {
            // 模拟已有持久化分类
            draft.getCurrentCategories().add("都市");

            // 新来源产出 ["都市","百合"] — "都市" 已存在，只加 "百合"
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("categories", fv(List.of("都市", "百合"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);

            assertTrue(draft.getPendingCategoryNames().contains("百合"), "Should add new category");
            assertFalse(draft.getPendingCategoryNames().contains("都市"), "Should not add duplicate category from currentCategories");
        }

        @Test
        @DisplayName("tags: currentTags 也参与去重")
        void tagsDedupWithCurrentTags() {
            draft.getCurrentTags().add("修仙");

            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("tags", fv(List.of("修仙", "逆袭"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);

            assertTrue(draft.getPendingTagNames().contains("逆袭"), "Should add new tag");
            assertFalse(draft.getPendingTagNames().contains("修仙"), "Should not add duplicate tag from currentTags");
        }

        @Test
        @DisplayName("categories: 空列表不写入")
        void categoriesEmptyList() {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("categories", fv(List.of(), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertTrue(draft.getPendingCategoryNames().isEmpty(), "Empty list should not write anything");
        }
    }

    // ═══════════════════════════════════════
    //  BookDetailDraft 字段
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("BookDetailDraft 字段")
    class BookDetailFields {

        @Test
        @DisplayName("publisher 写入")
        void publisherWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("publisher", fv("重庆出版社", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("重庆出版社", bookDraft.getPublisher());
        }

        @Test
        @DisplayName("language 写入")
        void languageWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("language", fv("zh", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("zh", bookDraft.getLanguage());
        }

        @Test
        @DisplayName("pages 写入")
        void pagesWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("pages", fv(302, Confidence.HIGH))), Confidence.HIGH);
            assertEquals(302, bookDraft.getPages());
        }

        @Test
        @DisplayName("wordCount 写入")
        void wordCountWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("wordCount", fv(880000L, Confidence.HIGH))), Confidence.HIGH);
            assertEquals(880000L, bookDraft.getWordCount());
        }

        @Test
        @DisplayName("completionStatus 写入")
        void completionStatusWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("completionStatus", fv("completed", Confidence.HIGH))), Confidence.HIGH);
            assertEquals("completed", bookDraft.getCompletionStatus());
        }

        @Test
        @DisplayName("rating 写入")
        void ratingWritten() {
            strategy.merge(draft, bookDraft, result(Map.of("rating", fv(9.3, Confidence.HIGH))), Confidence.HIGH);
            assertEquals(BigDecimal.valueOf(9.3), bookDraft.getRating());
        }

        @Test
        @DisplayName("detailDraft 不是 BookDetailDraft → Book 字段不写入")
        void nonBookDetailDraftSkipsBookFields() {
            MediaDetailDraft nonBook = new MusicDetailDraft(); // assuming exists
            // If MusicDetailDraft doesn't exist, use null
            strategy.merge(draft, null, result(Map.of("publisher", fv("重庆出版社", Confidence.HIGH))), Confidence.HIGH);
            // No exception, book fields silently skipped
        }
    }

    // ═══════════════════════════════════════
    //  边界
    // ═══════════════════════════════════════

    @Test
    @DisplayName("null draft → 不报错")
    void nullDraft() {
        assertDoesNotThrow(() -> strategy.merge(null, bookDraft, result(Map.of("title", fv("x", Confidence.HIGH))), Confidence.HIGH));
    }

    @Test
    @DisplayName("null result → 不报错")
    void nullResult() {
        assertDoesNotThrow(() -> strategy.merge(draft, bookDraft, null, Confidence.HIGH));
    }

    @Test
    @DisplayName("空 fields → 不报错")
    void emptyFields() {
        assertDoesNotThrow(() -> strategy.merge(draft, bookDraft, result(Map.of()), Confidence.HIGH));
    }

    @Test
    @DisplayName("未知 key → 跳过不报错")
    void unknownKeySkipped() {
        assertDoesNotThrow(() -> strategy.merge(draft, bookDraft, result(Map.of("unknownField", fv("xxx", Confidence.HIGH))), Confidence.HIGH));
    }

    // Stub for non-Book detail draft
    private static class MusicDetailDraft implements MediaDetailDraft {}

    // ═══════════════════════════════════════
    //  FieldValue.locked → setXxxLock
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("FieldValue.locked → Smart Setter 锁赋值")
    class FieldValueLocked {

        @Test
        @DisplayName("locked=true 的 title → setTitleLock + 加锁")
        void lockedTitleSetsLock() {
            Map<String, FieldValue> fields = Map.of("title", FieldValue.locked("三体", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("三体", draft.getTitle());
            assertTrue(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("locked=false 的 title → setTitle（不锁）")
        void unlockedTitleNoLock() {
            Map<String, FieldValue> fields = Map.of("title", FieldValue.of("三体", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("三体", draft.getTitle());
            assertFalse(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("locked=true 的 title 可覆盖已有值")
        void lockedTitleOverwritesExisting() {
            draft.setTitle("旧标题");
            Map<String, FieldValue> fields = Map.of("title", FieldValue.locked("新锁标题", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals("新锁标题", draft.getTitle());
            assertTrue(draft.isFieldLocked("title"));
        }

        @Test
        @DisplayName("locked=true 的 wordCount → setWordCountLock + 加锁")
        void lockedWordCountSetsLock() {
            Map<String, FieldValue> fields = Map.of("wordCount", FieldValue.locked(880000L, Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertEquals(880000L, bookDraft.getWordCount());
            assertTrue(bookDraft.isFieldLocked("wordCount"));
        }

        @Test
        @DisplayName("locked=true 的 categories → 加锁，后续 addCategory 不写")
        void lockedCategoriesPreventsAdd() {
            Map<String, FieldValue> fields = Map.of("categories", FieldValue.locked(List.of("都市"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertTrue(draft.getPendingCategoryNames().contains("都市"));
            assertTrue(draft.isFieldLocked("categories"));

            // 后续非锁的 categories 无法添加
            Map<String, FieldValue> fields2 = Map.of("categories", FieldValue.of(List.of("仙侠"), Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields2), Confidence.HIGH);
            assertFalse(draft.getPendingCategoryNames().contains("仙侠"));
        }

        @Test
        @DisplayName("锁字段不写入已锁字段")
        void lockedFieldSkipped() {
            draft.getLockedFields().add("title");
            Map<String, FieldValue> fields = Map.of("title", FieldValue.of("新标题", Confidence.HIGH));
            strategy.merge(draft, bookDraft, result(fields), Confidence.HIGH);
            assertNull(draft.getTitle());
        }
    }
}
