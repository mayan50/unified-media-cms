package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetBookDetailsTest {
    @Test void verifiedPageIsReadEvenWhenModelDidNotCiteItsTitle() {
        var pages=mock(InternetPageEvidence.class);
        org.springframework.test.util.ReflectionTestUtils.setField(details,"pageEvidence",pages);
        String url="https://books.example/book/complete";
        when(pages.load(url)).thenReturn(Jsoup.parse("<meta property='og:novel:book_name' content='贤妻良妇'><meta property='og:novel:author' content='蓝_汐'><meta property='og:novel:status' content='完结'><meta property='og:description' content='完整简介'><meta property='og:image' content='/cover.jpg'>",url));
        var finding=new InternetEvidenceExtractor.Finding("贤妻良妇",List.of(new InternetEvidenceExtractor.Evidence("s1","https://books.example/book/other","贤妻良妇")));
        var report=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.MATCHED,List.of(new InternetEvidenceExtractor.Candidate(Map.of("title",finding))),0,"TITLE_AND_AUTHOR",Set.of(),List.of(),1,0,0,null);
        var result=details.read(identity,report,AiCapability.Cancellation.none(),List.of(url));
        assertEquals("完结",result.report().patch().fields().get("completionStatus").value());
        assertEquals(List.of("https://books.example/cover.jpg"),result.receipt().covers());
        verify(pages,times(1)).load(url);
    }
    @Test void explicitCompletionStatusIsReadWithoutInferringFromChapterCounts() {
        var page=Jsoup.parse("<meta property='og:novel:book_name' content='贤妻良妇'><meta property='og:novel:author' content='蓝_汐'><meta property='og:novel:status' content='完结'>");
        assertEquals("完结",details.parse(page,identity,"https://books.example/book/1").get("completionStatus"));
    }
    final RemoteArtifactDownloader downloader=mock(RemoteArtifactDownloader.class);
    final InternetBookDetails details=new InternetBookDetails(downloader,new ObjectMapper());
    final InternetEvidenceExtractor.Identity identity=new InternetEvidenceExtractor.Identity("贤妻良妇","蓝_汐");
    @Test void novelMicrodataProvidesTheOwnedBibliographyAndImageWithoutChapterMetadata() {
        var page=Jsoup.parse("""
            <body itemscope itemtype="http://schema.org/Novel">
              <img itemprop="image" src="/cover.jpg">
              <div itemprop="description">作品完整简介</div>
              <h1 itemprop="name"><span itemprop="articleSection">贤妻良妇</span></h1>
              <h2>作者：<a><span itemprop="author">蓝_汐</span></a></h2>
              <section itemscope itemtype="https://schema.org/Chapter"><span itemprop="name">章节名</span><span itemprop="author">推荐作者</span></section>
            </body>
            """);
        assertEquals(Map.of("author","蓝_汐","summary","作品完整简介","coverUrl","https://books.example/cover.jpg"),
                details.parse(page,identity,"https://books.example/book/1"));
        verifyNoInteractions(downloader);
    }
    @Test void nestedBookCannotSupplyTheOuterBooksMissingAuthorOrDescription() {
        var page=Jsoup.parse("""
            <article itemscope itemtype="https://schema.org/Book"><h1 itemprop="name">贤妻良妇</h1>
              <aside itemscope itemtype="https://schema.org/Book"><span itemprop="name">其他作品</span>
                <span itemprop="author">蓝_汐</span><div itemprop="description">其他作品简介</div><img itemprop="image" src="/other.jpg">
              </aside>
            </article>
            """);
        assertTrue(details.parse(page,identity,"https://books.example/book/1").isEmpty());
    }
    @Test void sameBookStructuredMetadataYieldsSummaryAndRelativeCover() {
        var page=Jsoup.parse("""
            <meta property="og:novel:book_name" content="贤妻良妇">
            <meta property="og:novel:author" content="蓝_汐">
            <meta property="og:description" content="作品真实简介">
            <meta property="og:image" content="/cover.jpg">
            <a href="chapter/1">第一章</a><p>正文绝不作为简介</p>
            """);
        var found=details.parse(page,identity,"https://books.example/book/1");
        assertEquals(Map.of("author","蓝_汐","summary","作品真实简介","coverUrl","https://books.example/cover.jpg"),found);
        verifyNoInteractions(downloader);
    }
    @Test void metadataDescriptionCannotReintroduceCatalogAttributionAsSummary() {
        var page=Jsoup.parse("<meta property='og:novel:book_name' content='賢妻良婦GL'><meta property='og:novel:author' content='藍汐'><meta property='og:description' content='《賢妻良婦GL》全本小說,作者:藍_汐, 賢妻良婦GL'>");
        var found=details.parse(page,identity,"https://books.example/book/1");
        assertEquals("藍汐",found.get("author"));assertFalse(found.containsKey("summary"));
    }
    @Test void landingPageMustReconfirmAuthorAndTitle() {
        for(String author:List.of("另一作者","")) {
            var page=Jsoup.parse("<meta property='og:title' content='贤妻良妇'><meta name='author' content='"+author+"'><meta name='description' content='不可采用'>");
            assertTrue(details.parse(page,identity,"https://books.example/book/1").isEmpty());
        }
    }
    @Test void jsonLdBookInsideGraphIsSupportedButArticleAndUnsafeImageAreNot() {
        var page=Jsoup.parse("""
            <script type="application/ld+json">{"@graph":[
            {"@type":"Article","name":"贤妻良妇","author":"蓝_汐","description":"站点新闻"},
            {"@type":["CreativeWork","Book"],"name":"贤妻良妇","author":{"name":"蓝_汐"},"description":"图书简介","image":"javascript:alert(1)"}]}</script>
            """);
        var found=details.parse(page,identity,"https://books.example/book/1");
        assertEquals("图书简介",found.get("summary"));assertFalse(found.containsKey("coverUrl"));
    }
    @Test void ambiguousReportDoesNotFetchAnyPage() {
        var report=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.NEEDS_REVIEW,List.of(),null,"MULTIPLE_MATCHES",Set.of(),List.of(),1,0,0,null);
        assertEquals(0,details.read(identity,report,AiCapability.Cancellation.none()).receipt().attempted());verifyNoInteractions(downloader);
    }
    @Test void downloadFailurePreservesVerifiedSearchMetadata() {
        var finding=new InternetEvidenceExtractor.Finding("贤妻良妇",List.of(new InternetEvidenceExtractor.Evidence("s1","https://books.example/book/1","贤妻良妇")));
        var report=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.MATCHED,List.of(new InternetEvidenceExtractor.Candidate(Map.of("title",finding))),0,"TITLE_AND_AUTHOR",Set.of(),List.of(),1,0,0,null);
        when(downloader.download(anyString(),eq(1024L*1024),eq(10))).thenThrow(new IllegalStateException("private diagnostic"));
        var result=details.read(identity,report,AiCapability.Cancellation.none());
        assertEquals(1,result.receipt().failed());assertEquals(report.candidates(),result.report().candidates());assertFalse(result.toString().contains("private diagnostic"));
    }
    @Test void traditionalBibliographyStillRequiresThisAuthorAndPreservesItsOriginalFields() {
        var page=Jsoup.parse("<meta property='og:novel:book_name' content='賢妻良婦GL'><meta property='og:novel:author' content='藍汐'><meta property='og:description' content='原始繁體簡介'><meta property='og:image' content='/cover.jpg'>");
        var found=details.parse(page,identity,"https://books.example/book/1");
        assertEquals("藍汐",found.get("author"));assertEquals("原始繁體簡介",found.get("summary"));
        assertTrue(details.parse(page,new InternetEvidenceExtractor.Identity("贤妻良妇","另一作者"),"https://books.example/book/1").isEmpty());
    }

}
