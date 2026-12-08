package com.unifiedmedia.cms.pipeline.nodes.scraper.qidian;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class QidianPluginTest {
    static final String SEARCH="""
            <title>书目查询-起点中文网</title><div class="y-list__item">
            <a data-bid="1209977"><h2>斗破苍穹</h2><p class="_searchBookAuthor_x">天蚕土豆</p>
            <p class="_searchBookDesc_x">测试简介</p><img src="placeholder.png" data-src="//bookcover.yuewen.com/1209977/180">
            <div class="_tags_x"><p>玄幻</p><p>完结</p><p>533.23万字</p></div></a></div>
            """;
    static final String DETAIL="""
            <meta property="og:type" content="novel"><meta property="og:novel:book_name" content="斗破苍穹">
            <meta property="og:novel:author" content="天蚕土豆"><meta property="og:description" content="这是测试用的完整作品简介。">
            <meta property="og:image" content="//bookcover.yuewen.com/1209977/180">
            <meta property="og:novel:read_url" content="//m.qidian.com/book/1209977/">
            <meta property="og:novel:category" content="异世大陆"><meta property="og:novel:status" content="完本">
            <meta property="og:novel:update_time" content="2018-09-19 09:59:53">
            """;
    static QidianClient.Fetcher pages(){return (url,cookie)->Jsoup.parse(url.contains("/soushu/")?SEARCH:DETAIL,url);}
    static BookMetadataPlugin.Input input(String author,MetadataLookupCache cache){return new BookMetadataPlugin.Input(
            "斗破苍穹",author,null,null,cache,()->null,()->{});}
    @Test void searchKeepsGenresSeparateFromStatusAndWordCount(){
        var book=new QidianClient(MetadataLookupCache.none(),pages(),null,()->{}).search("斗破苍穹").get(0);
        assertEquals("天蚕土豆",book.author());assertEquals(List.of("玄幻"),book.categories());assertEquals("完结",book.status());
        assertEquals("https://bookcover.yuewen.com/1209977/180",book.cover());
    }
    @Test void automaticLookupUsesMatchedDetailsAndDoesNotInventPublicationFields(){
        var result=new QidianMetadataPlugin(pages()).lookup(input("天蚕土豆",MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertTrue(result.complete());
        assertEquals(List.of("异世大陆"),result.fields().get("categories").value());
        assertEquals("完结",result.fields().get("completionStatus").value());
        assertFalse(result.fields().containsKey("publishedDate"));assertFalse(result.fields().containsKey("isbn"));
        assertFalse(result.fields().containsKey("wordCount"));assertFalse(result.fields().containsKey("publisher"));
    }
    @Test void unrelatedSearchResultsAreNotAnArbitration() throws IOException {
        // Replays the five public search responses that blocked the 2026-11-02 cloud sample.
        var fixtures=new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                getClass().getResourceAsStream("/qidian-unmatched-searches-20261102.json"));
        for(var fixture:fixtures){
            var calls=new AtomicInteger();
            var plugin=new QidianMetadataPlugin((url,cookie)->{
                calls.incrementAndGet();assertTrue(url.contains("/soushu/"));
                var document=Jsoup.parse("<title>起点书目查询</title>",url);
                for(var book:fixture.get("books")){
                    var item=document.body().appendElement("div").addClass("y-list__item")
                            .appendElement("a").attr("data-bid",book.get("id").asText());
                    item.appendElement("h2").text(book.get("title").asText());
                    item.appendElement("p").addClass("_searchBookAuthor_x").text(book.get("author").asText());
                }
                return document;
            });
            var query=fixture.get("query").asText();
            var result=plugin.lookup(new BookMetadataPlugin.Input(query,null,null,null,
                    MetadataLookupCache.none(),()->null,()->{}));
            assertEquals(BookMetadataPlugin.Status.NOT_FOUND,result.status(),query);
            assertNull(result.selection());assertTrue(result.fields().isEmpty());assertEquals(1,calls.get());
        }
    }
    @Test void conflictingAuthorRequiresSelectionWithoutFetchingDetails(){
        var calls=new AtomicInteger();
        var plugin=new QidianMetadataPlugin((url,cookie)->{calls.incrementAndGet();assertTrue(url.contains("/soushu/"));return Jsoup.parse(SEARCH,url);});
        var result=plugin.lookup(input("另一位作者",MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status());assertEquals(1,calls.get());
        assertEquals(TitleMatchUtil.MatchReason.AUTHOR_CONFLICT,result.selection().matchReason());
    }
    @Test void sameTitleFromTwoAuthorsRequiresSelection(){
        String two=SEARCH+SEARCH.replace("1209977","1209978").replace("天蚕土豆","另一位作者");
        var plugin=new QidianMetadataPlugin((url,cookie)->Jsoup.parse(two,url));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,plugin.lookup(input(null,MetadataLookupCache.none())).status());
    }
    @Test void sourceReferenceSkipsSearch(){
        var calls=new AtomicInteger();
        var plugin=new QidianMetadataPlugin((url,cookie)->{calls.incrementAndGet();assertTrue(url.contains("/book/"));return Jsoup.parse(DETAIL,url);});
        var result=plugin.lookup(new BookMetadataPlugin.Input(null,null,null,"1209977",MetadataLookupCache.none(),()->null,()->{}));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertEquals(1,calls.get());
    }
    @Test void malformedIdNeverBecomesARequest(){
        var client=new QidianClient(MetadataLookupCache.none(),(url,cookie)->{fail("invalid ID made a request");return null;},null,()->{});
        assertThrows(IllegalArgumentException.class,()->client.detail("../another-host"));
    }
    @Test void unexpectedOrMismatchedDetailIsFailureNotNoResults(){
        var client=new QidianClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse(DETAIL.replace("/1209977/","/1209978/"),url),null,()->{});
        assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,assertThrows(MetadataSourceException.class,()->client.detail("1209977")).getReason());
    }
    @Test void accessChallengeIsNotCachedAsEmptySearch(){
        var client=new QidianClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("<title>安全验证</title>",url),null,()->{});
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,assertThrows(MetadataSourceException.class,()->client.search("测试")).getReason());
    }
    @Test void changedSearchMarkupIsFailureNotNoResults(){
        var client=new QidianClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("<title>起点中文网</title><p>页面升级</p>",url),null,()->{});
        assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,assertThrows(MetadataSourceException.class,()->client.search("测试")).getReason());
    }
    @Test void timeoutIsReportedWithoutLeakingUpstreamMessage(){
        var client=new QidianClient(MetadataLookupCache.none(),(url,cookie)->{throw new SocketTimeoutException("private upstream details");},null,()->{});
        var error=assertThrows(MetadataSourceException.class,()->client.search("测试"));assertEquals(MetadataSourceException.Reason.TIMEOUT,error.getReason());assertFalse(error.getMessage().contains("private"));
    }
    @Test void cancellationRunsBeforeCredentialAcquisition(){
        var cancelled=new BookMetadataPlugin.Input("测试",null,null,null,MetadataLookupCache.none(),()->{fail("acquired secret after cancellation");return null;},()->{throw new IllegalStateException("cancelled");});
        assertThrows(IllegalStateException.class,()->new QidianMetadataPlugin(pages()).lookup(cancelled));
    }
    @Test void secretLeaseAndCopyAreClearedAfterNetworkFailure(){
        byte[] copy={65,66,67};var closed=new AtomicBoolean();
        var secret=new PipelineResolvedSecret(){public byte[] copyBytes(){return copy;}public boolean isClosed(){return closed.get();}public void close(){closed.set(true);}};
        var plugin=new QidianMetadataPlugin((url,cookie)->{assertSame(copy,cookie);throw new IOException("upstream");});
        assertThrows(MetadataSourceException.class,()->plugin.lookup(new BookMetadataPlugin.Input("测试",null,null,null,MetadataLookupCache.none(),()->secret,()->{})));
        assertTrue(closed.get());assertArrayEquals(new byte[3],copy);
    }
    @Test void manualAndAutomaticQueriesShareSerializedHostCache(){
        var cache=new MetadataLookupCache(){
            final Map<Lookup,String> values=new HashMap<>();
            public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
                try{if(values.containsKey(lookup))return codec.decode(values.get(lookup));var value=loader.get();if(codec.cacheable(value))values.put(lookup,codec.encode(value));return value;}
                catch(RuntimeException e){throw e;}catch(Exception e){throw new AssertionError(e);}
            }
        };
        var calls=new AtomicInteger();QidianClient.Fetcher fetch=(url,cookie)->{calls.incrementAndGet();return pages().fetch(url,cookie);};
        new QidianMetadataPlugin(fetch).lookup(input("天蚕土豆",cache));
        var provider=new QidianSearchProvider(fetch);provider.setMetadataLookupCache(cache);
        var request=new ScraperSearchRequest();request.setTitle("斗破苍穹");request.setAuthor("天蚕土豆");
        var results=provider.search(request);
        assertEquals(1,results.size());assertEquals(Set.of("异世大陆"),results.get(0).getAssetDraft().getPendingCategoryNames());assertEquals(2,calls.get());
        provider.checkConnectivity(null);assertEquals(3,calls.get());
    }
    @Test void authenticatedQueriesDoNotUsePublicCache(){
        var cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){fail("authenticated metadata entered public cache");return null;}};
        var client=new QidianClient(cache,pages(),new byte[]{65},()->{});
        assertEquals(1,client.search("斗破苍穹").size());assertEquals("1209977",client.detail("1209977").id());
    }
    @Test @EnabledIfSystemProperty(named="qidian.live",matches="true") void livePublicMetadataLookup(){
        var result=new QidianMetadataPlugin().lookup(input("天蚕土豆",MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertEquals("斗破苍穹",result.fields().get("title").value());
        assertEquals("天蚕土豆",result.fields().get("author").value());assertNotNull(result.coverUrl());
        System.out.println("QIDIAN_LIVE_OK title=斗破苍穹 author=天蚕土豆 fields="+result.fields().keySet());
    }
}
