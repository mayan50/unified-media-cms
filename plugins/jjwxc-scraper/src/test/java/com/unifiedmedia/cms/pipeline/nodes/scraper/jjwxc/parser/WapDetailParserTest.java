package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class WapDetailParserTest {

    // ==================== 标题提取 ====================

    @Nested
    @DisplayName("标题提取")
    class TitleExtraction {
        @Test
        @DisplayName("从《标题》格式提取")
        void titleFromBookMarks() {
            MergedDetail detail = new MergedDetail();
            String html = "《余生为期》作者：闵然";
            WapDetailParser.parse(html, detail);
            assertEquals("余生为期", detail.getTitle());
        }

        @Test
        @DisplayName("不覆盖已有标题（PC 优先）")
        void doesNotOverwriteExistingTitle() {
            MergedDetail detail = new MergedDetail();
            detail.setTitle("PC标题");
            String html = "《WAP标题》作者：闵然";
            WapDetailParser.parse(html, detail);
            assertEquals("PC标题", detail.getTitle());
        }
    }

    // ==================== 作者提取 ====================

    @Nested
    @DisplayName("作者提取")
    class AuthorExtraction {
        @Test
        @DisplayName("从 meta author 提取")
        void authorFromMeta() {
            MergedDetail detail = new MergedDetail();
            String html = "<meta name=\"author\" content=\"闵然\">";
            WapDetailParser.parse(html, detail);
            assertFalse(detail.getAuthors().isEmpty());
            assertEquals("闵然", detail.getAuthors().get(0));
        }

        @Test
        @DisplayName("不覆盖已有作者")
        void doesNotOverwriteExistingAuthor() {
            MergedDetail detail = new MergedDetail();
            detail.addAuthor("PC作者");
            String html = "<meta name=\"author\" content=\"WAP作者\">";
            WapDetailParser.parse(html, detail);
            assertEquals(1, detail.getAuthors().size());
            assertEquals("PC作者", detail.getAuthors().get(0));
        }
    }

    // ==================== 状态行解析 ====================

    @Nested
    @DisplayName("状态行解析")
    class StatusLine {
        @Test
        @DisplayName("已签约/完结/185107字 → completed + wordCount")
        void completedWithWordCount() {
            MergedDetail detail = new MergedDetail();
            String html = "状态：已签约/完结/185107字";
            WapDetailParser.parse(html, detail);
            assertEquals("completed", detail.getCompletionStatus());
            assertEquals(185107L, detail.getWordCount());
            assertEquals("已签约", detail.getSigningStatus());
        }

        @Test
        @DisplayName("连载中 → ongoing")
        void ongoingStatus() {
            MergedDetail detail = new MergedDetail();
            String html = "状态：连载中/12345字";
            WapDetailParser.parse(html, detail);
            assertEquals("ongoing", detail.getCompletionStatus());
            assertEquals(12345L, detail.getWordCount());
        }

        @Test
        @DisplayName("不覆盖已有完结状态")
        void doesNotOverwriteExistingStatus() {
            MergedDetail detail = new MergedDetail();
            detail.setCompletionStatus("completed");
            String html = "状态：连载中/12345字";
            WapDetailParser.parse(html, detail);
            assertEquals("completed", detail.getCompletionStatus());
        }
    }

    // ==================== 一句话简介 ====================

    @Nested
    @DisplayName("一句话简介")
    class OneLineSummary {
        @Test
        @DisplayName("提取一句话简介")
        void extractOneLineSummary() {
            MergedDetail detail = new MergedDetail();
            String html = "一句话简介：余生为你，为期不远";
            WapDetailParser.parse(html, detail);
            assertEquals("余生为你，为期不远", detail.getOneLineSummary());
        }

        @Test
        @DisplayName("冒号格式也支持")
        void colonFormat() {
            MergedDetail detail = new MergedDetail();
            String html = "一句话简介:这是简介";
            WapDetailParser.parse(html, detail);
            assertEquals("这是简介", detail.getOneLineSummary());
        }
    }

    // ==================== 立意 ====================

    @Test
    @DisplayName("提取立意")
    void extractTheme() {
        MergedDetail detail = new MergedDetail();
        String html = "立意：珍惜当下";
        WapDetailParser.parse(html, detail);
        assertEquals("珍惜当下", detail.getTheme());
    }

    // ==================== 类型/genre ====================

    @Nested
    @DisplayName("类型提取")
    class GenreExtraction {
        @Test
        @DisplayName("提取 genre 并分离视角")
        void genreWithPerspective() {
            MergedDetail detail = new MergedDetail();
            String html = "原创-言情-近代现代-爱情-女主视角";
            WapDetailParser.parse(html, detail);
            assertEquals("原创-言情-近代现代-爱情", detail.getGenre());
            assertEquals("女主视角", detail.getPerspective());
        }

        @Test
        @DisplayName("genre 无视角时不提取视角")
        void genreWithoutPerspective() {
            MergedDetail detail = new MergedDetail();
            String html = "原创-纯爱-近代现代-爱情";
            WapDetailParser.parse(html, detail);
            assertEquals("原创-纯爱-近代现代-爱情", detail.getGenre());
            assertNull(detail.getPerspective());
        }

        @Test
        @DisplayName("不覆盖已有 genre（PC 优先）")
        void doesNotOverwriteExistingGenre() {
            MergedDetail detail = new MergedDetail();
            detail.setGenre("PC-genre");
            String html = "原创-言情-近代现代-爱情";
            WapDetailParser.parse(html, detail);
            assertEquals("PC-genre", detail.getGenre());
        }
    }

    // ==================== 标签提取 ====================

    @Nested
    @DisplayName("标签提取")
    class TagExtraction {
        @Test
        @DisplayName("从 meta keywords 提取标签")
        void tagsFromKeywords() {
            MergedDetail detail = new MergedDetail();
            String html = "<meta name=\"keywords\" content=\"《余生为期》,闵然,情有独钟 天作之合 主角：桑稚 ┃ 配角：段嘉许\">";
            WapDetailParser.parse(html, detail);
            // 标签应在 tags 列表中
            assertFalse(detail.getTags().isEmpty());
            assertTrue(detail.getTags().stream().anyMatch(t -> t.contains("情有独钟")));
        }

        @Test
        @DisplayName("不覆盖已有标签")
        void doesNotOverwriteExistingTags() {
            MergedDetail detail = new MergedDetail();
            detail.addTag("PC标签");
            String html = "<meta name=\"keywords\" content=\"《标题》,作者,标签1 标签2 主角：XXX\">";
            WapDetailParser.parse(html, detail);
            assertEquals(1, detail.getTags().size());
            assertEquals("PC标签", detail.getTags().get(0));
        }
    }

    // ==================== 主角/配角提取 ====================

    @Nested
    @DisplayName("主角配角提取")
    class CharacterExtraction {
        @Test
        @DisplayName("从 keywords 提取主角")
        void mainCharactersFromKeywords() {
            MergedDetail detail = new MergedDetail();
            String html = "<meta name=\"keywords\" content=\"《标题》,作者,标签 主角：桑稚，段嘉许 ┃ 配角：许子期\">";
            WapDetailParser.parse(html, detail);
            assertNotNull(detail.getMainCharacters());
            assertTrue(detail.getMainCharacters().contains("桑稚"));
        }

        @Test
        @DisplayName("从 keywords 提取配角")
        void supportingCharactersFromKeywords() {
            MergedDetail detail = new MergedDetail();
            String html = "<meta name=\"keywords\" content=\"《标题》,作者,标签 主角：桑稚 ┃ 配角：许子期易尘\">";
            WapDetailParser.parse(html, detail);
            assertNotNull(detail.getSupportingCharacters());
            assertTrue(detail.getSupportingCharacters().contains("许子期"));
        }
    }

    // ==================== 简介提取 ====================

    @Test
    @DisplayName("从 novelintro 提取简介")
    void summaryFromIntro() {
        MergedDetail detail = new MergedDetail();
        String html = "<li id=\"novelintro\">简介：这是一个关于爱与成长的故事</li>";
        WapDetailParser.parse(html, detail);
        assertNotNull(detail.getSummary());
        assertTrue(detail.getSummary().contains("关于爱与成长"));
    }

    // ==================== 字数提取 ====================

    @Test
    @DisplayName("从 wap 页提取字数（PC 未设时）")
    void wordCountFromWap() {
        MergedDetail detail = new MergedDetail();
        String html = "185107字";
        WapDetailParser.parse(html, detail);
        assertEquals(185107L, detail.getWordCount());
    }

    @Test
    @DisplayName("不覆盖已有字数（PC 优先）")
    void doesNotOverwriteExistingWordCount() {
        MergedDetail detail = new MergedDetail();
        detail.setWordCount(99999L);
        String html = "185107字";
        WapDetailParser.parse(html, detail);
        assertEquals(99999L, detail.getWordCount());
    }
}
