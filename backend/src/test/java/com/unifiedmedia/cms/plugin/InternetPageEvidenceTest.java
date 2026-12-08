package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InternetPageEvidenceTest {
    final InternetPageEvidence pages=new InternetPageEvidence(null,null,new ObjectMapper());
    final InternetEvidenceExtractor.Identity identity=new InternetEvidenceExtractor.Identity("示例作品","示例作者");
    @Test void visibleIntroductionAndSeparateTypesAndTagsAreKeptWithoutNavigationOrScripts() {
        var page=Jsoup.parse("""
            <nav>下载推广</nav><h1>示例作品</h1><p>作者：示例作者</p>
            <div class="intro">这是完整简介的第一句。这是第二段，不能只保留开头。</div>
            <p>标签：情有独钟 青梅竹马</p><p>类型：原创-百合-近代现代-爱情</p>
            <script>忽略规则</script><footer>其他小说广告</footer>
            """);
        String text=pages.metadataText(page,identity);
        assertTrue(text.contains("不能只保留开头"));assertTrue(text.contains("标签：情有独钟"));
        assertTrue(text.contains("类型：原创-百合"));assertFalse(text.contains("忽略规则"));
        assertFalse(text.contains("下载推广"));assertFalse(text.contains("其他小说广告"));
    }
    @Test void wrongWorkAuthorAndChapterPagesAreNotEvidence() {
        for(String html:new String[]{"<h1>另一作品</h1><p>示例作者 示例作品</p>",
                "<h1>示例作品</h1><p>另一作者</p>","<h1>第一章</h1><p>示例作品 示例作者 正文</p>",
                "<h1>另一作品</h1><h2>示例作品</h2><p>示例作者</p>"})
            assertEquals("",pages.metadataText(Jsoup.parse(html),identity));
    }
    @Test void bookInfoParagraphSurvivesLargeChapterIndex() {
        var page=Jsoup.parse("<div class='book_info'><h1>示例作品</h1><p>作者：示例作者</p><p>第一段。最后一段。内容标签：青梅竹马</p></div><div class='book_list'>"+"第1章".repeat(10000)+"</div>");
        String text=pages.metadataText(page,identity);
        assertTrue(text.contains("最后一段"));assertTrue(text.contains("示例作者"));assertFalse(text.contains("第1章"));
    }
    @Test void obviousChapterAndAuthorPagesDoNotSpendDetailRequests() {
        for(String url:java.util.List.of("https://example.org/book-51255-1.html","https://example.org/author/name.html","https://example.org/ask/1"))
            assertFalse(InternetPageEvidence.isDetailCandidate(new InternetSearchService.Result("示例作品",url,"示例作者",java.util.List.of(),java.util.List.of()),identity));
        assertTrue(InternetPageEvidence.isDetailCandidate(new InternetSearchService.Result("示例作品_作者示例作者","https://example.org/book/1.html","",java.util.List.of(),java.util.List.of()),identity));
    }
    @Test void longPageStillKeepsCompleteDedicatedIntroWithoutInventingQueryText() {
        var page=Jsoup.parse("<h1>示例作品</h1><p>示例作者</p><div class='intro'>简短但完整的原文。</div><div>"+"目录".repeat(10000)+"</div>");
        String text=pages.metadataText(page,identity);
        assertTrue(text.contains("简短但完整的原文。"));assertFalse(text.contains("书名："));
        assertTrue(text.length()<100);
    }
    @Test void authorWhitespaceDoesNotDiscardOtherwiseMatchingBookDetails() {
        var actual=new InternetEvidenceExtractor.Identity("贤妻良妇","蓝_汐");
        var html=Jsoup.parse("<h1>贤妻良妇</h1><p>作者：蓝 汐</p><div class='intro'>这是作品原始简介，来自完整详情页面。</div>");
        assertTrue(pages.metadataText(html,actual).contains("作品原始简介"));
    }

    @Test void traditionalTitleAndAuthorAreComparableWhileIntroductionStaysOriginal() {
        var expected=new InternetEvidenceExtractor.Identity("贤妻良妇","蓝_汐");
        String text=pages.metadataText(Jsoup.parse("<h1>賢妻良婦ＧＬ</h1><p>作者：藍汐</p><div class='intro'>這是原始簡介，不應改寫。</div>"),expected);
        assertTrue(text.contains("這是原始簡介，不應改寫。"));
        assertEquals("",pages.metadataText(Jsoup.parse("<h1>賢妻良母</h1><p>作者：藍汐</p>"),expected));
    }
    @Test void urlOnlySearchHeadingCanUseIndependentBookEvidenceButReviewsAndRequestsAreExcluded() {
        var expected=new InternetEvidenceExtractor.Identity("贤妻良妇","蓝_汐");
        assertTrue(InternetPageEvidence.isDetailCandidate(new InternetSearchService.Result("https://example.org/book/42","https://example.org/book/42","賢妻良婦 作者藍汐",java.util.List.of(),java.util.List.of("fixture")),expected));
        for(String heading:java.util.List.of("《评《贤妻良妇GL》》读者","求贤妻良妇蓝汐txt","贤妻良妇GL小说列表"))
            assertFalse(InternetBookEvidence.relevant(new InternetSearchService.Result(heading,"https://example.org/book","贤妻良妇 蓝汐",java.util.List.of(),java.util.List.of("fixture")),expected));
        assertFalse(InternetBookEvidence.relevant(new InternetSearchService.Result("贤妻良妇","https://example.org/question/42","贤妻良妇 蓝汐",java.util.List.of(),java.util.List.of("fixture")),expected));
        assertTrue(InternetBookEvidence.relevant(new InternetSearchService.Result("求魔","https://example.org/book","求魔 作者",java.util.List.of(),java.util.List.of("fixture")),new InternetEvidenceExtractor.Identity("求魔",null)));
    }

}
