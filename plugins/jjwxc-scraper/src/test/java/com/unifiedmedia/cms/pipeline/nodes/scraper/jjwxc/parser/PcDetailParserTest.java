package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class PcDetailParserTest {

    // ==================== 标题提取 ====================

    @Test
    @DisplayName("从 itemprop=articleSection 提取标题")
    void titleFromArticleSection() {
        MergedDetail detail = new MergedDetail();
        String html = "<span itemprop=\"articleSection\">余生为期</span>";
        PcDetailParser.parse(html, detail);
        assertEquals("余生为期", detail.getTitle());
    }

    // ==================== 作者提取 ====================

    @Test
    @DisplayName("从 itemprop=author 提取作者")
    void authorFromItemprop() {
        MergedDetail detail = new MergedDetail();
        String html = "<span itemprop=\"author\">闵然</span>";
        PcDetailParser.parse(html, detail);
        assertFalse(detail.getAuthors().isEmpty());
        assertEquals("闵然", detail.getAuthors().get(0));
    }

    // ==================== 封面提取 ====================

    @Nested
    @DisplayName("封面提取")
    class CoverExtraction {
        @Test
        @DisplayName("优先取 _src（懒加载真实封面）")
        void coverFromLazySrc() {
            MergedDetail detail = new MergedDetail();
            String html = "<img itemprop=\"image\" src=\"placeholder.jpg\" _src=\"https://img.jjwxc.net/cover.jpg\">";
            PcDetailParser.parse(html, detail);
            assertEquals("https://img.jjwxc.net/cover.jpg", detail.getCoverUrl());
        }

        @Test
        @DisplayName("_src 为空时 fallback 到 src")
        void coverFallbackToSrc() {
            MergedDetail detail = new MergedDetail();
            String html = "<img itemprop=\"image\" src=\"https://img.jjwxc.net/cover.jpg\">";
            PcDetailParser.parse(html, detail);
            assertEquals("https://img.jjwxc.net/cover.jpg", detail.getCoverUrl());
        }
    }

    // ==================== 标签提取 ====================

    @Test
    @DisplayName("从内容标签链接提取")
    void tagsFromLinks() {
        MergedDetail detail = new MergedDetail();
        String html = """
            <span>内容标签：</span>
            <a href="bookbase.php?bq=1">情有独钟</a>
            <a href="bookbase.php?bq=2">天作之合</a>
            """;
        PcDetailParser.parse(html, detail);
        assertEquals(2, detail.getTags().size());
        assertTrue(detail.getTags().contains("情有独钟"));
        assertTrue(detail.getTags().contains("天作之合"));
    }

    // ==================== 完结状态 ====================

    @Nested
    @DisplayName("完结状态")
    class CompletionStatus {
        @Test
        @DisplayName("连载 → ongoing")
        void ongoingStatus() {
            MergedDetail detail = new MergedDetail();
            String html = "<span itemprop=\"updataStatus\">连载中</span>";
            PcDetailParser.parse(html, detail);
            assertEquals("ongoing", detail.getCompletionStatus());
        }

        @Test
        @DisplayName("完结 → completed")
        void completedStatus() {
            MergedDetail detail = new MergedDetail();
            String html = "<span itemprop=\"updataStatus\">已完结</span>";
            PcDetailParser.parse(html, detail);
            assertEquals("completed", detail.getCompletionStatus());
        }
    }

    // ==================== 字数提取 ====================

    @Test
    @DisplayName("从 itemprop=wordCount 提取字数")
    void wordCountFromItemprop() {
        MergedDetail detail = new MergedDetail();
        String html = "<span itemprop=\"wordCount\">185107字</span>";
        PcDetailParser.parse(html, detail);
        assertEquals(185107L, detail.getWordCount());
    }

    // ==================== 类型提取 ====================

    @Test
    @DisplayName("从 itemprop=genre 提取类型")
    void genreFromItemprop() {
        MergedDetail detail = new MergedDetail();
        String html = "<span itemprop=\"genre\">原创-言情-近代现代-爱情</span>";
        PcDetailParser.parse(html, detail);
        assertEquals("原创-言情-近代现代-爱情", detail.getGenre());
    }

    // ==================== 连载开始日期 ====================

    @Test
    @DisplayName("提取章节首发时间作为连载开始日期")
    void publishDateFromChapterFirstDate() {
        MergedDetail detail = new MergedDetail();
        String html = "章节首发时间：2020-05-15 12:30:00";
        PcDetailParser.parse(html, detail);
        assertEquals("2020-05-15 12:30:00", detail.getPublishDate());
    }

    // ==================== 系列名 ====================

    @Nested
    @DisplayName("系列名")
    class SeriesName {
        @Test
        @DisplayName("提取有效系列名")
        void validSeriesName() {
            MergedDetail detail = new MergedDetail();
            String html = "<span itemprop=\"series\">余生系列</span>";
            PcDetailParser.parse(html, detail);
            assertEquals("余生系列", detail.getSeriesName());
        }

        @Test
        @DisplayName("过滤'无所属系列'")
        void filterInvalidSeriesName() {
            MergedDetail detail = new MergedDetail();
            String html = "<span itemprop=\"series\">无所属系列</span>";
            PcDetailParser.parse(html, detail);
            assertNull(detail.getSeriesName());
        }
    }

    // ==================== 简介提取 ====================

    @Test
    @DisplayName("从 #novelintro 提取简介")
    void summaryFromNovelintro() {
        MergedDetail detail = new MergedDetail();
        String html = "<div id=\"novelintro\">这是一个关于爱与成长的故事</div>";
        PcDetailParser.parse(html, detail);
        assertEquals("这是一个关于爱与成长的故事", detail.getSummary());
    }
}
