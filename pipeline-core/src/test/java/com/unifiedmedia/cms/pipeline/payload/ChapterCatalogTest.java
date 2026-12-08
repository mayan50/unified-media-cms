package com.unifiedmedia.cms.pipeline.payload;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ChapterCatalog 不变量测试（PLUGIN-02C）：
 * 防御性复制、null/空标题/负偏移/乱序/重复/非法 hash 全部拒绝、toString 脱敏。
 */
class ChapterCatalogTest {

    private static final String HASH = "a".repeat(64);

    private static ChapterInfo ch(String title, int line, int offset) {
        return new ChapterInfo(title, line, offset, "chapter");
    }

    @Test
    @DisplayName("正常构造：字段保留，chapters 不可变")
    void validConstruction() {
        List<ChapterInfo> src = new ArrayList<>(List.of(ch("第一章", 1, 0), ch("第二章", 5, 20)));
        ChapterCatalog catalog = new ChapterCatalog(HASH, src, true);
        assertEquals(HASH, catalog.sourceDocumentHash());
        assertEquals(2, catalog.chapters().size());
        assertTrue(catalog.customPatternUsed());
        // 防御性复制：修改原始列表不影响 catalog
        src.add(ch("第三章", 9, 40));
        assertEquals(2, catalog.chapters().size());
        // catalog 自身列表不可变
        assertThrows(UnsupportedOperationException.class,
                () -> catalog.chapters().add(ch("X", 99, 999)));
    }

    @Test
    @DisplayName("空章节列表合法（解析成功但未识别到章节）")
    void emptyChaptersAllowed() {
        ChapterCatalog catalog = new ChapterCatalog(HASH, List.of(), false);
        assertTrue(catalog.chapters().isEmpty());
        assertFalse(catalog.customPatternUsed());
    }

    @Test
    @DisplayName("null chapters 拒绝（必须显式传空列表）")
    void nullChaptersRejected() {
        assertThrows(NullPointerException.class, () -> new ChapterCatalog(HASH, null, false));
    }

    @Test
    @DisplayName("chapters 含 null 元素拒绝")
    void nullElementRejected() {
        List<ChapterInfo> withNull = new ArrayList<>();
        withNull.add(ch("第一章", 1, 0));
        withNull.add(null);
        // List.copyOf 对 null 元素抛 NPE（防御性复制阶段即拒绝）
        assertThrows(NullPointerException.class, () -> new ChapterCatalog(HASH, withNull, false));
    }

    @Test
    @DisplayName("空标题 / null 标题拒绝")
    void blankTitleRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch("", 1, 0)), false));
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch("   ", 1, 0)), false));
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch(null, 1, 0)), false));
    }

    @Test
    @DisplayName("lineNumber ≤ 0 拒绝")
    void nonPositiveLineNumberRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch("第一章", 0, 0)), false));
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch("第一章", -1, 0)), false));
    }

    @Test
    @DisplayName("charOffset < 0 拒绝；= 0 合法")
    void negativeOffsetRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog(HASH, List.of(ch("第一章", 1, -1)), false));
        assertDoesNotThrow(() -> new ChapterCatalog(HASH, List.of(ch("第一章", 1, 0)), false));
    }

    @Test
    @DisplayName("乱序 / 重复 lineNumber 拒绝（严格递增）")
    void outOfOrderRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChapterCatalog(HASH, List.of(ch("第二章", 5, 20), ch("第一章", 3, 10)), false));
        assertThrows(IllegalArgumentException.class,
                () -> new ChapterCatalog(HASH, List.of(ch("第一章", 3, 10), ch("第一章", 3, 20)), false));
    }

    @Test
    @DisplayName("重复 / 倒序 charOffset 拒绝")
    void duplicateOffsetRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChapterCatalog(HASH, List.of(ch("第一章", 1, 10), ch("第二章", 5, 10)), false));
        assertThrows(IllegalArgumentException.class,
                () -> new ChapterCatalog(HASH, List.of(ch("第一章", 1, 20), ch("第二章", 5, 10)), false));
    }

    @Nested
    @DisplayName("sourceDocumentHash 校验")
    class HashValidation {
        @Test
        @DisplayName("null / 非十六进制 / 大写 / 长度错误 拒绝")
        void illegalHashRejected() {
            assertThrows(NullPointerException.class, () -> new ChapterCatalog(null, List.of(), false));
            assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog("xyz", List.of(), false));
            assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog("A".repeat(64), List.of(), false));
            assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog("a".repeat(63), List.of(), false));
            assertThrows(IllegalArgumentException.class, () -> new ChapterCatalog("a".repeat(65), List.of(), false));
        }

        @Test
        @DisplayName("合法 64 位小写 hex 接受")
        void legalHashAccepted() {
            assertDoesNotThrow(() -> new ChapterCatalog("0123456789abcdef".repeat(4), List.of(), false));
        }
    }

    @Test
    @DisplayName("toString 脱敏：只含 hash 前 12 位、章节数、customPatternUsed")
    void toStringRedacted() {
        ChapterCatalog catalog = new ChapterCatalog(HASH,
                List.of(ch("绝密章节标题一", 1, 0), ch("绝密章节标题二", 5, 30)), true);
        String s = catalog.toString();
        assertTrue(s.contains("a".repeat(12)), "含 hash 前 12 位");
        assertFalse(s.contains("a".repeat(13)), "不含完整 hash");
        assertTrue(s.contains("chapters=2"));
        assertTrue(s.contains("customPatternUsed=true"));
        assertFalse(s.contains("绝密"), "不含章节标题");
        assertFalse(s.contains("绝密章节标题二"), "不含章节标题");
    }
}
