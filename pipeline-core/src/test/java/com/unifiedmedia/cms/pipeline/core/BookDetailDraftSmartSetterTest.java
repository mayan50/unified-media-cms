package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/**
 * REQ-202606-L Step 2: BookDetailDraft Smart Setter 单元测试。
 */
class BookDetailDraftSmartSetterTest {

    private BookDetailDraft draft;

    @BeforeEach
    void setUp() {
        draft = new BookDetailDraft();
    }

    @Nested
    @DisplayName("标量字段：有值不覆盖")
    class ScalarNoOverwrite {

        @Test
        @DisplayName("wordCount: 有值不覆盖")
        void wordCountNotOverwritten() {
            draft.setWordCount(100000L);
            draft.setWordCount(200000L);
            assertEquals(100000L, draft.getWordCount());
        }

        @Test
        @DisplayName("publisher: 有值不覆盖")
        void publisherNotOverwritten() {
            draft.setPublisher("晋江文学城");
            draft.setPublisher("重庆出版社");
            assertEquals("晋江文学城", draft.getPublisher());
        }

        @Test
        @DisplayName("completionStatus: 有值不覆盖")
        void completionStatusNotOverwritten() {
            draft.setCompletionStatus("completed");
            draft.setCompletionStatus("ongoing");
            assertEquals("completed", draft.getCompletionStatus());
        }

        @Test
        @DisplayName("rating: 有值不覆盖")
        void ratingNotOverwritten() {
            draft.setRating(BigDecimal.valueOf(9.6));
            draft.setRating(BigDecimal.valueOf(8.5));
            assertEquals(BigDecimal.valueOf(9.6), draft.getRating());
        }

        @Test
        @DisplayName("language: 有值不覆盖")
        void languageNotOverwritten() {
            draft.setLanguage("zh-CN");
            draft.setLanguage("en");
            assertEquals("zh-CN", draft.getLanguage());
        }

        @Test
        @DisplayName("pages: 有值不覆盖")
        void pagesNotOverwritten() {
            draft.setPages(300);
            draft.setPages(400);
            assertEquals(300, draft.getPages());
        }

        @Test
        @DisplayName("chapterCount: 有值不覆盖")
        void chapterCountNotOverwritten() {
            draft.setChapterCount(100);
            draft.setChapterCount(200);
            assertEquals(100, draft.getChapterCount());
        }
    }

    @Nested
    @DisplayName("标量字段：锁检查")
    class ScalarLockCheck {

        @Test
        @DisplayName("wordCount: 锁了不写")
        void wordCountLocked() {
            draft.getLockedFields().add("wordCount");
            draft.setWordCount(100000L);
            assertNull(draft.getWordCount());
        }

        @Test
        @DisplayName("publisher: 锁了不写")
        void publisherLocked() {
            draft.getLockedFields().add("publisher");
            draft.setPublisher("重庆出版社");
            assertNull(draft.getPublisher());
        }

        @Test
        @DisplayName("rating: 锁了不写")
        void ratingLocked() {
            draft.getLockedFields().add("rating");
            draft.setRating(BigDecimal.valueOf(9.6));
            assertNull(draft.getRating());
        }
    }

    @Nested
    @DisplayName("标量字段：setXxxLock 强制写+加锁")
    class ScalarLockSetter {

        @Test
        @DisplayName("setWordCountLock: 强制写+加锁")
        void setWordCountLock() {
            draft.setWordCount(100000L);
            draft.setWordCountLock(200000L);
            assertEquals(200000L, draft.getWordCount());
            assertTrue(draft.isFieldLocked("wordCount"));
        }

        @Test
        @DisplayName("setPublisherLock: 强制写+加锁")
        void setPublisherLock() {
            draft.setPublisherLock("晋江文学城");
            assertEquals("晋江文学城", draft.getPublisher());
            assertTrue(draft.isFieldLocked("publisher"));
        }

        @Test
        @DisplayName("setCompletionStatusLock: 强制写+加锁")
        void setCompletionStatusLock() {
            draft.setCompletionStatusLock("completed");
            assertEquals("completed", draft.getCompletionStatus());
            assertTrue(draft.isFieldLocked("completionStatus"));
        }

        @Test
        @DisplayName("setRatingLock: 强制写+加锁")
        void setRatingLock() {
            draft.setRatingLock(BigDecimal.valueOf(9.6));
            assertEquals(BigDecimal.valueOf(9.6), draft.getRating());
            assertTrue(draft.isFieldLocked("rating"));
        }

        @Test
        @DisplayName("锁后普通 setter 无法写入")
        void lockPreventsNormalSetter() {
            draft.setWordCountLock(100000L);
            draft.setWordCount(200000L);
            assertEquals(100000L, draft.getWordCount());
        }
    }

    @Nested
    @DisplayName("Direct setter 绕过 Smart Setter")
    class DirectSetter {

        @Test
        @DisplayName("setWordCountDirect: 绕过有值不覆盖")
        void setWordCountDirect() {
            draft.setWordCount(100000L);
            draft.setWordCountDirect(200000L);
            assertEquals(200000L, draft.getWordCount());
        }

        @Test
        @DisplayName("setPublisherDirect: 绕过锁")
        void setPublisherDirect() {
            draft.getLockedFields().add("publisher");
            draft.setPublisherDirect("直接出版社");
            assertEquals("直接出版社", draft.getPublisher());
        }
    }

    @Nested
    @DisplayName("lockedFields")
    class LockedFields {

        @Test
        @DisplayName("初始为空")
        void initiallyEmpty() {
            assertNotNull(draft.getLockedFields());
            assertTrue(draft.getLockedFields().isEmpty());
        }

        @Test
        @DisplayName("isFieldLocked 正确判断")
        void isFieldLocked() {
            assertFalse(draft.isFieldLocked("wordCount"));
            draft.getLockedFields().add("wordCount");
            assertTrue(draft.isFieldLocked("wordCount"));
        }
    }
}
