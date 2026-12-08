package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.junit.jupiter.api.Test;
import org.jsoup.Jsoup;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DoubanSearchClientTest {
    @Test void connectivityBypassesCacheAndDoesNotFetchDetails() {
        var calls=new AtomicInteger();
        var provider=new DoubanSearchProvider() {
            @Override org.jsoup.nodes.Document fetch(String url,String cookie) {
                assertTrue(url.contains("subject_suggest"));calls.incrementAndGet();
                var result=new org.jsoup.nodes.Document(url);result.body().appendText("[]");return result;
            }
        };
        provider.setMetadataLookupCache(new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader) {
                throw new AssertionError("Connectivity must not use cache");
            }
        });
        provider.checkConnectivity(null);assertEquals(1,calls.get());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void challengePageDoesNotBecomeEmptyResultsOrTriggerFallback(boolean authenticated) {
        var calls=new AtomicInteger();
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{
            calls.incrementAndGet();
            return Jsoup.parse("<html><title>豆瓣安全验证</title><div>fixture-private-token</div></html>");
        });
        var error=assertThrows(MetadataSourceException.class,()->client.search("测试",authenticated?new byte[]{1}:null));
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,error.getReason());
        assertEquals(1,calls.get());assertFalse(error.retryable());
    }

    @Test void realHttp200ChallengeIsNotAConnectivitySuccess() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            byte[] body="<html><title>豆瓣安全验证</title>fixture-private-token</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");
            exchange.sendResponseHeaders(200,body.length);
            try(var out=exchange.getResponseBody()) {out.write(body);} finally {exchange.close();}
        });server.start();
        try {
            var error=assertThrows(MetadataSourceException.class,()->DoubanSearchClient.fetch(
                    "http://127.0.0.1:"+server.getAddress().getPort()+"/","session=fixture"));
            assertEquals(MetadataSourceException.Reason.COOLDOWN,error.getReason());
            assertFalse(error.toString().contains("fixture"));assertNull(error.getCause());
        } finally {server.stop(0);}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,403,429})
    void publicSearchDoesNotHideAuthenticationOrRateLimitWithFallback(int status) {
        var calls=new AtomicInteger();
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{
            assertEquals(1,calls.incrementAndGet());
            throw MetadataSourceException.httpStatus(status);
        });
        var error=assertThrows(MetadataSourceException.class,()->client.search("测试",null));
        assertEquals(MetadataSourceException.httpStatus(status).getReason(),error.getReason());assertEquals(1,calls.get());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,403,429,503})
    void realFetchClassifiesHttpStatusWithoutBodyOrUrlLeak(int status) throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            byte[] body="fixture-private-token".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,body.length);
            try(var out=exchange.getResponseBody()) {out.write(body);} finally {exchange.close();}
        });server.start();
        try {
            var error=assertThrows(MetadataSourceException.class,()->DoubanSearchClient.fetch(
                    "http://127.0.0.1:"+server.getAddress().getPort()+"/?token=fixture","session=fixture"));
            var reason=status==429?MetadataSourceException.Reason.COOLDOWN:MetadataSourceException.httpStatus(status).getReason();
            assertEquals(reason,error.getReason());
            assertFalse(error.toString().contains("fixture"));assertNull(error.getCause());
        } finally {server.stop(0);}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,403,429,503})
    void authenticatedHttpErrorsKeepSpecificSafeClassification(int status) {
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{
            throw new org.jsoup.HttpStatusException("fixture-private-cookie",status,url);
        });
        var error=assertThrows(MetadataSourceException.class,()->client.search("测试","session=fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals(MetadataSourceException.httpStatus(status).getReason(),error.getReason());
        assertNull(error.getCause());assertFalse(error.toString().contains("fixture"));
    }
    @Test void authenticatedManualProviderForwardsCookieAndBypassesPublicCache() {
        var calls=new AtomicInteger();
        var provider=new DoubanSearchProvider() {
            @Override org.jsoup.nodes.Document fetch(String url,String cookie) {
                calls.incrementAndGet();assertEquals("session=fixture",cookie);
                assertTrue(url.contains("subject_search"));assertFalse(url.contains("fixture"));
                return Jsoup.parse("<div class='no-result'>没有找到相关书籍</div>",url);
            }
        };
        provider.setMetadataLookupCache(new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader) {
                throw new AssertionError("Authenticated search must not touch public cache");
            }
        });
        assertEquals("DoubanScraperNode",provider.getConfigurationNodeTypeId());
        assertTrue(provider.search(ScraperSearchRequest.builder().title("测试书").build(),
                "session=fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8)).isEmpty());
        assertEquals(1,calls.get());
    }
    @Test void publicSuggestionsAreParsedWithoutHtmlAndRejectCrossSourceIdentity() {
        var calls=new AtomicInteger();
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{
            calls.incrementAndGet(); assertTrue(url.contains("/j/subject_suggest?"));
            var document=new org.jsoup.nodes.Document(url);
            document.body().appendText("""
                    [{"type":"b","id":"123","title":"轻舔丝绒","author_name":"[英] 萨拉·沃特斯","url":"https://book.douban.com/subject/123/","pic":"https://example.com/cover.jpg"},
                     {"type":"b","id":"456","title":"invalid","url":"https://wrong.example/subject/456/"}]
                    """); return document;
        });
        var result=client.search("轻舔丝绒",null);
        assertEquals(1,calls.get()); assertEquals(1,result.size());
        assertEquals(java.util.List.of("萨拉·沃特斯"),result.get(0).authors());
        assertEquals("123",result.get(0).externalId());
    }
    @Test void manualFullSearchRetainsDistinctEditionsBeyondAutocompleteLimit() {
        var html=new StringBuilder("<ul class='subject-list'>");
        for(int id=1;id<=12;id++)html.append("<li class='subject-item'><div class='info'><h2><a href='https://book.douban.com/subject/").append(id).append("/'>活着</a></h2><div class='pub'>余华 / 版本出版社 / 2012-8</div></div></li>");
        html.append("<li class='subject-item'><div class='info'><h2><a href='https://wrong.example/subject/999/'>伪造</a></h2></div></li></ul>");
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{assertTrue(url.contains("book.douban.com/subject_search"));return Jsoup.parse(html.toString(),url);});
        var results=client.fullSearch("活着",null);
        assertEquals(12,results.size());assertEquals(12,results.stream().map(ScrapeCandidate::externalId).distinct().count());
        assertEquals(java.util.List.of("余华"),results.get(0).authors());
    }
    @Test void automaticAndManualParserRetainSourceEvidenceAndRejectForeignIds() {
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("""
                <div class="item-root"><a class="title-text" href="https://book.douban.com/subject/123/?x=1">真实标题格式</a>
                <div class="meta abstract">[日] 作者一、作者二 / 出版社 / 2026</div><img class="cover" src="https://example.com/cover.jpg"></div>
                <div class="item-root"><a class="title-text" href="https://wrong.example/subject/456/">伪来源</a></div>
                <div class="item-root"><a class="title-text" href="https://book.douban.com/subject/123/">重复项</a></div>
                """));
        var results=client.search("测试",null);
        assertEquals(1,results.size());
        assertEquals("123",results.get(0).externalId());
        assertEquals(java.util.List.of("作者一","作者二"),results.get(0).authors());
        assertNull(results.get(0).summary()); // no fabricated detail
    }
    @Test void blockedOrJavascriptOnlyHtmlIsNotAValidEmptySearch() {
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("<html>请验证身份<div id='root'></div></html>"));
        var failure=assertThrows(MetadataSourceException.class,()->client.search("测试",null));
        assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,failure.getReason());
        assertFalse(failure.getMessage().contains("请验证身份"));
    }
    @Test void explicitEmptyResultAndTimeoutAreDifferent() {
        var empty=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("<div class='no-result'>没有找到相关书籍</div>"));
        assertTrue(empty.search("测试",null).isEmpty());
        var timeout=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{throw new java.net.SocketTimeoutException("private");});
        assertEquals(MetadataSourceException.Reason.TIMEOUT,assertThrows(MetadataSourceException.class,()->timeout.search("测试",null)).getReason());
    }
    @Test void manualProviderUsesSharedCacheCodecAndDoesNotInventPublishingData() {
        var provider=new DoubanSearchProvider(); var calls=new AtomicInteger();
        provider.setMetadataLookupCache(new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader) {
                calls.incrementAndGet(); assertEquals("douban",lookup.source());
                String candidate="{\"source\":\"douban\",\"externalId\":\"123\",\"title\":\"测试书\",\"authors\":[\"作者\"],\"extraData\":{}}";
                try { return codec.decode("detail".equals(lookup.kind())?candidate:"["+candidate+"]"); }
                catch(Exception failure) { throw new AssertionError(failure); }
            }
        });
        var result=provider.search(ScraperSearchRequest.builder().title("测试书").build()).get(0);
        assertEquals("douban",result.getSource()); assertEquals("123",result.getExternalId());
        assertEquals("测试书",result.getAssetDraft().getTitle());
        assertNull(result.getAssetDraft().getSummary());
        assertEquals(2,calls.get());
    }
}
