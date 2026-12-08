package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class OutputPathSegmentTest {
    @Test void ordinaryUnicodeNamesArePreserved() {
        assertEquals("书名 & 副标题", OutputPathSegment.sanitize("书名 & 副标题", "asset"));
        assertEquals("作者-甲", OutputPathSegment.sanitize("作者/甲", "asset"));
        assertEquals("", OutputPathSegment.sanitize("..", ""));
    }
    @Test void byteLimitAndCodePointBoundariesIncludeSupplementaryCharacters() {
        String longName = "中文📖".repeat(100);
        String result = OutputPathSegment.bound(longName);
        assertTrue(result.getBytes(StandardCharsets.UTF_8).length <= OutputPathSegment.MAX_UTF8_BYTES);
        assertFalse(result.contains("�"));
        assertEquals(result, new String(result.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        assertEquals(result, OutputPathSegment.bound(longName));
    }
    @Test void namesDifferingAfterTruncatedPrefixRemainDistinct() {
        String common = "中文".repeat(200);
        assertNotEquals(OutputPathSegment.bound(common + "甲"), OutputPathSegment.bound(common + "乙"));
    }
    @Test void finalFilenameReservesExtensionBytes() {
        String name = OutputPathSegment.fileName("章节📖".repeat(100), "epub");
        assertTrue(name.endsWith(".epub"));
        assertTrue(name.getBytes(StandardCharsets.UTF_8).length <= OutputPathSegment.MAX_UTF8_BYTES);
        assertThrows(IllegalArgumentException.class, () -> OutputPathSegment.fileName("book", "../epub"));
    }
}
