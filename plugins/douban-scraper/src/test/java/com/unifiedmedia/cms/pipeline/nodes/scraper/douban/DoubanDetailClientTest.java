package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DoubanDetailClientTest {
    @Test void mixedAuthorAndTranslatorIntroductionsAreRetainedWithoutAssigningTheWholeBlockToTheAuthor(){
        String html=DETAIL.replace("<span class='pl'>出版社:","<span class='pl'>译者:</span><a>翻译者</a><br><span class='pl'>出版社:")
                +"<h2>作者简介</h2><div><div class='intro'>余华 作家介绍。翻译者 译者介绍。</div></div>";
        var result=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(html,url)).enrich(candidate(),null);
        assertFalse(result.extraData().containsKey("authorBiography"));assertTrue(result.extraData().get("creatorIntroduction").contains("译者介绍"));
        assertFalse(DoubanMetadataMapper.fields(result).containsKey("authorProfiles"));assertNotNull(result.summary());
    }
    @Test void authorIntroductionIsSeparateFromBookSummaryAndCoauthorTextIsNotGuessed() {
        String html=DETAIL+"<h2>作者简介 · · · · · ·</h2><div class='indent'><div class='intro'>这是作者的公开介绍。</div></div>";
        var one=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(html,url)).enrich(candidate(),null);
        assertEquals("夹具简介，不复制真实书评。",one.summary());
        assertEquals("这是作者的公开介绍。",one.extraData().get("authorBiography"));
        var profiles=(List<?>)DoubanMetadataMapper.fields(one).get("authorProfiles").value();
        assertEquals("余华",((Map<?,?>)profiles.get(0)).get("name"));
        assertEquals(profiles,DoubanSearchProvider.detail(one).getExtraData().get("authorProfiles"));
        String multiple=html.replace("<a>余华</a>","<a>余华</a> / <a>其他作者</a>");
        var two=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(multiple,url)).enrich(candidate(),null);
        assertEquals(2,two.authors().size());assertFalse(two.extraData().containsKey("authorBiography"));assertFalse(DoubanMetadataMapper.fields(two).containsKey("authorProfiles"));
    }
    static final String DETAIL="""
        <link rel='canonical' href='https://book.douban.com/subject/4913064/'>
        <h1><span property='v:itemreviewed'>活着</span></h1>
        <div id='info'><span><span class='pl'>作者</span>: <a>余华</a></span><br>
        <span class='pl'>出版社:</span><a>作家出版社</a><br>
        <span class='pl'>出版年:</span>2012-8<br>
        <span class='pl'>ISBN:</span>9787506365437<br>
        <span class='pl'>页数:</span>191<br>
        <span class='pl'>定价:</span>28.00元<br>
        <span class='pl'>丛书:</span><a>余华作品（2012版）</a><br></div>
        <div id='link-report'><div class='intro'><p>夹具简介，不复制真实书评。</p></div></div>
        <strong property='v:average'>9.4</strong><span property='v:votes'>123</span>
        <div id='mainpic'><img src='https://img3.doubanio.com/book.jpg'></div>
        """;
    static ScrapeCandidate candidate(){return new ScrapeCandidate("douban","4913064","搜索标题",null,null,List.of("搜索作者"),null,Map.of());}
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_LIVE_DOUBAN",matches="true")
    void liveSubjectReadOnlyPublishesActualBibliographicEvidence() {
        var detail=new DoubanDetailClient(MetadataLookupCache.none(),DoubanSearchClient::fetch).enrich(candidate(),null);
        assertEquals("活着",detail.title());assertEquals("9787506365437",detail.extraData().get("isbn"));
        assertEquals("作家出版社",detail.extraData().get("publisher"));assertTrue(detail.authors().contains("余华"));
        assertFalse(detail.extraData().containsKey("workId"));
    }
    @Test void publicationFieldsComeOnlyFromSubjectPageWithoutInventingDateOrWorkRelation() {
        var detail=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(DETAIL,url)).enrich(candidate(),null);
        assertEquals("活着",detail.title());assertEquals(List.of("余华"),detail.authors());
        assertEquals("作家出版社",detail.extraData().get("publisher"));assertEquals("9787506365437",detail.extraData().get("isbn"));
        assertEquals("2012-08",detail.extraData().get("publishedDate"));assertEquals("2012-8",detail.extraData().get("sourcePublishedDateText"));assertEquals("191",detail.extraData().get("pages"));
        assertFalse(detail.extraData().containsKey("workId"));assertFalse(detail.extraData().containsKey("language"));
        var draft=DoubanSearchProvider.detail(detail);assertEquals(191,draft.getPages());
        assertEquals("9787506365437",draft.getExtraData().get("isbn"));assertEquals("2012-08",draft.getPublishedDate());
    }
    @Test void challengeAndWrongSubjectAreNotCachedAsEmptyPublication() {
        for(String html:List.of("<title>豆瓣安全验证</title>",DETAIL.replace("4913064/","123/"),"<h1>普通页面</h1>")) {
            var detail=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(html,url));
            assertThrows(MetadataSourceException.class,()->detail.enrich(candidate(),null));
        }
    }
    @Test void uncertainPublicationDateIsPreservedButNotInventedAsAnIsoDate() {
        var detail=new DoubanDetailClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(DETAIL.replace("2012-8","日期不详"),url)).enrich(candidate(),null);
        assertEquals("日期不详",detail.extraData().get("sourcePublishedDateText"));assertFalse(detail.extraData().containsKey("publishedDate"));
        assertNull(DoubanSearchProvider.detail(detail).getPublishedDate());assertEquals("作家出版社",detail.extraData().get("publisher"));
    }
    @Test void authenticatedDetailBypassesPublicCacheAndDoesNotLeakFailures() {
        var cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){throw new AssertionError("credential response must not be cached");}};
        var client=new DoubanDetailClient(cache,(url,cookie)->{assertEquals("session=fixture",cookie);throw new java.net.SocketTimeoutException("private-fixture");});
        var failure=assertThrows(MetadataSourceException.class,()->client.enrich(candidate(),"session=fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals(MetadataSourceException.Reason.TIMEOUT,failure.getReason());assertNull(failure.getCause());assertFalse(failure.toString().contains("fixture"));
    }
    @Test void manualSearchIncludesPublicationDetailsAndBlockedDetailsAreExplicit() {
        var calls=new AtomicInteger();
        var provider=new DoubanSearchProvider(){@Override org.jsoup.nodes.Document fetch(String url,String cookie){
            calls.incrementAndGet();if(url.contains("subject_search"))return searchPage("4913064");
            return Jsoup.parse(DETAIL,url);
        }};
        var result=provider.search(ScraperSearchRequest.builder().title("活着").build()).get(0);
        assertEquals(2,calls.get());assertEquals("作家出版社",((BookDetailDraft)result.getDetailDraft()).getPublisher());assertEquals(1,result.getWarnings().size());assertTrue(result.getWarnings().get(0).contains("搜索首页"));
        var blockedDetailCalls=new AtomicInteger();
        var blocked=new DoubanSearchProvider(){@Override org.jsoup.nodes.Document fetch(String url,String cookie){
            if(url.contains("subject_search"))return searchPage("4913064","27064488");
            blockedDetailCalls.incrementAndGet();return Jsoup.parse("<title>豆瓣</title>","https://sec.douban.com/c?r=fixture");
        }};
        var denied=assertThrows(MetadataSourceException.class,()->blocked.search(ScraperSearchRequest.builder().title("活着").build()));
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,denied.getReason());
        assertEquals(1,blockedDetailCalls.get());
    }
    static org.jsoup.nodes.Document searchPage(String...ids) {
        var html=new StringBuilder("<ul class='subject-list'>");
        for(String id:ids)html.append("<li class='subject-item'><div class='info'><h2><a href='https://book.douban.com/subject/").append(id).append("/'>活着</a></h2></div></li>");
        return Jsoup.parse(html.append("</ul>").toString(),"https://book.douban.com/subject_search");
    }
    @Test void blockedFullSearchKeepsLimitedSuggestionsExplicitAndDoesNotBypassDetailChallenge() {
        var provider=new DoubanSearchProvider(){@Override org.jsoup.nodes.Document fetch(String url,String cookie){
            if(url.contains("subject_search"))throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
            if(url.contains("subject_suggest")){var doc=new org.jsoup.nodes.Document(url);doc.body().appendText("[{\"type\":\"b\",\"id\":\"4913064\",\"title\":\"活着\",\"url\":\"https://book.douban.com/subject/4913064/\"}]");return doc;}
            return Jsoup.parse(DETAIL,url);
        }};
        var results=provider.search(ScraperSearchRequest.builder().title("活着").build());
        assertEquals(1,results.size());assertTrue(results.get(0).getWarnings().get(0).contains("仅显示搜索联想结果"));
        assertEquals("作家出版社",((BookDetailDraft)results.get(0).getDetailDraft()).getPublisher());
    }
    @Test void parsingFailureIsNotDescribedAsCookieOrWebsiteVerificationFailure() {
        var provider=new DoubanSearchProvider(){@Override org.jsoup.nodes.Document fetch(String url,String cookie){
            if(url.contains("subject_search"))throw new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);
            if(url.contains("subject_suggest")){var doc=new org.jsoup.nodes.Document(url);doc.body().appendText("[{\"type\":\"b\",\"id\":\"4913064\",\"title\":\"活着\",\"url\":\"https://book.douban.com/subject/4913064/\"}]");return doc;}
            return Jsoup.parse(DETAIL,url);
        }};
        var warning=provider.search(ScraperSearchRequest.builder().title("活着").build()).get(0).getWarnings().get(0);
        assertTrue(warning.contains("搜索页面暂未能解析"));assertFalse(warning.contains("Cookie"));assertFalse(warning.contains("网站验证"));
    }
}
