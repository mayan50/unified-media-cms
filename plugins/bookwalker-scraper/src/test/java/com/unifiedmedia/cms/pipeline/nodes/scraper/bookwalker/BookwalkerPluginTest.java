package com.unifiedmedia.cms.pipeline.nodes.scraper.bookwalker;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class BookwalkerPluginTest {
    @Test void unrelatedSearchResultsDoNotRequireAnIdentityDecision(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{
            assertTrue(url.contains("/search?"));
            return Jsoup.parse(SEARCH+"<a href='/search?w=test&page=2'>下一页</a>",url);
        });
        var result=plugin.lookup(new BookMetadataPlugin.Input("天鹏纵横","流浪的蛤蟆",null,null,MetadataLookupCache.none(),()->null,()->{}));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,result.status());
        assertNull(result.selection());assertTrue(result.fields().isEmpty());
    }
    @Test void catalogueRedirectAcceptsCanonicalSearchButKeepsCredentialsOnTheSameSite(){
        var current=java.net.URI.create(BookwalkerClient.BASE+"/search?w=test&detail=1");
        assertEquals(current.toString()+"&analyzers=1",BookwalkerClient.catalogueRedirect(current,"?w=test&detail=1&analyzers=1").toString());
        assertEquals(BookwalkerClient.BASE+"/product/148360",BookwalkerClient.catalogueRedirect(current,"/product/148360").toString());
        for(String location:List.of("https://other.example/search","http://www.bookwalker.com.tw/search", "https://www.bookwalker.com.tw:8443/search","https://user@www.bookwalker.com.tw/search","http://[invalid",""))
            assertThrows(MetadataSourceException.class,()->BookwalkerClient.catalogueRedirect(current,location));
        assertThrows(MetadataSourceException.class,()->BookwalkerClient.catalogueRedirect(current,null));
    }
    static final String TITLE="GAP粉紅理論【上下】套書不分售(限制級)";
    static final String SEARCH="""
            <div class="bookdesc"><div class="bookdata"><h2><a href="/product/148360">GAP粉紅理論【上下】套書不分售(限制級)</a></h2>
            <ul class="writer_data"><li>作者 : <span>Chaoplanoy</span></li><li>插畫 : <span>Bindo</span></li><li>譯者 : <span>烤鴨的鴨</span></li></ul></div></div>
            """;
    static final String EMPTY="<h2 class='text-center colorbrown'>很抱歉，我們沒有找到相關的內容</h2>";
    static final String DETAIL="""
            {"component":"Product/index","props":{"product_id":148360,"ignored":true,
            "breadcrumb":[{"name":"文學","url":"https://www.bookwalker.com.tw/search?m=4"},
            {"name":"同性愛小說","url":"https://www.bookwalker.com.tw/search?m=4&s=43"},
            {"name":"","url":"https://www.bookwalker.com.tw/search?m=4&s=43&series=0"}],
            "productData":{"product_name":"GAP粉紅理論【上下】套書不分售(限制級)",
            "product_image":"https://taiwan-image.bookwalker.com.tw/product/148360/148360_1.jpg",
            "author":[{"name":"Chaoplanoy","id":54302}],"translator":[{"name":"烤鴨的鴨"}],
            "type_tag":[{"name":"百合"},{"name":"翻譯"}],"product_label":["已完結"],"product_series_name":"",
            "product_detail":{"name":"测试副标题","introduction":"这是第一段完整简介。<br><br>这是第二段简介。"},
            "author_detail":{"name":"Chaoplanoy","introduction":"作者简介第一段。<br>作者简介第二段。"},
            "product_detail_info":{"illustrator":"Bindo","publisher":"三日月","pages":"544",
            "publisher_isbn":"9786267152225","publisher_eisbn":"9786267152188","sell_date_start":"2022年09月30日"},
            "is_audio_product":false}}}
            """;
    static Document detail(String json,String url){var doc=Jsoup.parse("",url);doc.body().appendElement("div").attr("id","app").attr("data-page",json);return doc;}
    static BookwalkerClient.Fetcher pages(){return (url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH,url):detail(DETAIL,url);}
    static BookMetadataPlugin.Input input(String author,String isbn,String id,MetadataLookupCache cache){return new BookMetadataPlugin.Input("粉红理论",author,isbn,id,cache,()->null,()->{});}
    static class MemoryCache implements MetadataLookupCache {
        final Map<Lookup,String> values=new HashMap<>();
        public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
            try{if(values.containsKey(lookup))return codec.decode(values.get(lookup));var value=loader.get();if(codec.cacheable(value))values.put(lookup,codec.encode(value));return value;}
            catch(RuntimeException failure){throw failure;}catch(Exception failure){throw new AssertionError(failure);}
        }
    }
    @Test void searchOnlyTreatsAuthorRoleAsAuthor(){
        var page=new BookwalkerClient(MetadataLookupCache.none(),pages(),null,()->{}).search("粉红理论");
        assertEquals(List.of("Chaoplanoy"),page.books().get(0).authors());assertFalse(page.hasMore());
    }
    @Test void detailsKeepRolesCategoriesAndDatesSeparate(){
        var book=new BookwalkerClient(MetadataLookupCache.none(),pages(),null,()->{}).detail("148360");
        assertEquals(List.of("Chaoplanoy"),book.authors());assertEquals(List.of("烤鴨的鴨"),book.translators());assertEquals(List.of("Bindo"),book.illustrators());
        assertEquals(List.of("同性愛小說"),book.categories());assertEquals(List.of("百合","翻譯"),book.tags());
        assertEquals("9786267152188",book.ebookIsbn());assertEquals("9786267152225",book.paperIsbn());assertEquals(544,book.pages());
        assertTrue(book.summary().contains("\n\n"));assertTrue(book.summary().contains("第二段简介"));assertFalse(book.summary().contains("<br>"));
    }
    @Test void simplifiedWorkLookupDoesNotAssignUnknownEditionOrBindItsId(){
        var result=new BookwalkerMetadataPlugin(pages()).lookup(input(null,null,null,MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertTrue(result.complete());assertNotNull(result.coverUrl());
        assertEquals("Chaoplanoy",result.fields().get("author").value());
        for(String field:List.of("title","isbn","translator","publisher","pages","externalIds","publishedDate"))assertFalse(result.fields().containsKey(field),field);
        assertEquals(List.of(Map.of("name","Chaoplanoy","role","AUTHOR")),result.fields().get("creators").value());
        assertTrue(result.fields().containsKey("authorProfiles"));
        assertFalse(((Map<?,?>)result.fields().get("extraData").value()).containsKey("ebookIsbn"));
    }
    @Test void exactEbookIsbnEstablishesEdition(){
        var result=new BookwalkerMetadataPlugin(pages()).lookup(input("Chaoplanoy","9786267152188",null,MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertEquals("9786267152188",result.fields().get("isbn").value());
        assertEquals("三日月",result.fields().get("publisher").value());assertEquals(3,((List<?>)result.fields().get("creators").value()).size());
        assertFalse(result.fields().containsKey("publishedDate"));assertEquals("2022年09月30日",((Map<?,?>)result.fields().get("extraData").value()).get("bookwalkerSaleDate"));
    }
    @Test void paperIsbnIsPreservedWhenItWasTheEvidence(){
        var result=new BookwalkerMetadataPlugin(pages()).lookup(input(null,"9786267152225",null,MetadataLookupCache.none()));
        assertEquals("9786267152225",result.fields().get("isbn").value());
    }
    @Test void explicitSelectionGetsEditionFieldsWithoutSearch(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{assertFalse(url.contains("/search?"));return detail(DETAIL,url);});
        assertTrue(plugin.lookup(input(null,null,"148360",MetadataLookupCache.none())).fields().containsKey("externalIds"));
    }
    @Test void isbnConflictIsNotOverriddenByAnExternalReference(){
        var result=new BookwalkerMetadataPlugin(pages()).lookup(input(null,"9787201151304","148360",MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status());assertEquals(TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,result.selection().matchReason());assertTrue(result.fields().isEmpty());
    }
    @Test void authorConflictNeverAdoptsFirstSearchResult(){
        var calls=new AtomicInteger();var plugin=new BookwalkerMetadataPlugin((url,cookie)->{calls.incrementAndGet();assertTrue(url.contains("/search?"));return Jsoup.parse(SEARCH,url);});
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,plugin.lookup(input("其他作者",null,null,MetadataLookupCache.none())).status());assertEquals(1,calls.get());
    }
    @Test void detailAuthorIsCheckedAgainAgainstRequestedIdentity(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH,url):detail(DETAIL.replace("Chaoplanoy","其他作者"),url));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,plugin.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none())).status());
    }
    @Test void multipleEditionsRequireSelection(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{assertTrue(url.contains("/search?"));return Jsoup.parse(SEARCH+SEARCH.replace("148360","148361"),url);});
        var result=plugin.lookup(input(null,null,null,MetadataLookupCache.none()));assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status());assertEquals(2,result.selection().candidateCount());
    }
    @Test void nextPagePreventsClaimingUniqueEdition(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH+"<a href='/search?w=test&page=2'>下一页</a>",url));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,plugin.lookup(input(null,null,null,MetadataLookupCache.none())).status());
    }
    @Test void incompleteIsbnSearchDoesNotInventMultipleMatchingPublications(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH+"<a href='/search?w=test&page=2'>下一页</a>",url):detail(DETAIL,url));
        var result=plugin.lookup(input(null,"9786267152188",null,MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status());assertNull(result.selection().matchReason());assertTrue(result.warnings().get(0).contains("下一页"));
    }
    @Test void individualVolumeIsNotTheWholeBookEvenWithMatchingAuthor(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH.replace(TITLE,"粉紅理論(上)"),url):detail(DETAIL.replace(TITLE,"粉紅理論(上)"),url));
        var result=plugin.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status());
        assertEquals(TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,result.selection().matchReason());
        assertEquals(1,result.selection().candidateCount());
        assertEquals("粉紅理論(上)",result.selection().candidates().get(0).title());
        assertEquals("148360",result.selection().candidates().get(0).externalId());
        assertEquals(List.of("Chaoplanoy"),result.selection().candidates().get(0).authors());
        assertEquals("单卷条目",result.selection().candidates().get(0).edition());
        assertTrue(result.warnings().stream().anyMatch(w->w.contains("单卷")));
    }
    @Test void explicitSingleVolumeQueryMatchesExactVolumeNormally(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH.replace(TITLE,"粉紅理論(上)"),url):detail(DETAIL.replace(TITLE,"粉紅理論(上)"),url));
        var result=plugin.lookup(new BookMetadataPlugin.Input("粉紅理論(上)","Chaoplanoy",null,null,MetadataLookupCache.none(),()->null,()->{}));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());
        assertEquals("Chaoplanoy",result.fields().get("author").value());
    }
    @Test void singleVolumeFallbackRequiresKnownMatchingAuthor(){
        var singleVolPlugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH.replace(TITLE,"粉紅理論（上）"),url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,singleVolPlugin.lookup(input(null,null,null,MetadataLookupCache.none())).status());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,singleVolPlugin.lookup(input("  ",null,null,MetadataLookupCache.none())).status());

        var noAuthorHit=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(
                "<div class='bookdesc'><div class='bookdata'><h2><a href='/product/148360'>粉紅理論（上）</a></h2><ul class='writer_data'></ul></div></div>",url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,noAuthorHit.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none())).status());
    }
    @Test void nearTitleOrWrongAuthorSingleVolumeRemainsNotFound(){
        var nearTitle=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH.replace(TITLE,"粉紅理論外傳"),url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,nearTitle.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none())).status());

        var wrongAuthorVolume=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH.replace(TITLE,"粉紅理論(上)").replace("Chaoplanoy","其他作者"),url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,wrongAuthorVolume.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none())).status());
    }
    @Test void ordinaryEditionNotesAreNotTreatedAsSingleVolumes(){
        for(String editionTitle:List.of("粉紅理論（電子書中譯版）","粉紅理論（20周年紀念版）")){
            assertFalse(BookwalkerMetadataPlugin.hasTrailingSingleVolume(editionTitle),editionTitle);
            var plugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH.replace(TITLE,editionTitle),url));
            var result=plugin.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none()));
            assertEquals(BookMetadataPlugin.Status.NOT_FOUND,result.status(),editionTitle);
        }
        for(String volTitle:List.of("粉紅理論（上）","粉紅理論【下】","粉紅理論（1）","粉紅理論（１）","粉紅理論（第2卷）")){
            assertTrue(BookwalkerMetadataPlugin.hasTrailingSingleVolume(volTitle),volTitle);
            var plugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(SEARCH.replace(TITLE,volTitle),url));
            var result=plugin.lookup(input("Chaoplanoy",null,null,MetadataLookupCache.none()));
            assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status(),volTitle);
            assertEquals(volTitle,result.selection().candidates().get(0).title(),volTitle);
            assertEquals("单卷条目",result.selection().candidates().get(0).edition(),volTitle);
        }
    }
    @Test void longTitleWithHalfWidthOrFullWidthVolumeNumberRequiresSelectionAndPreservesRawTitle(){
        String longTitle="在異世界開一家全年無休的二十四小時深夜溫柔書店";
        assertTrue(longTitle.length()>20);
        for(String suffix:List.of("（1）","（１）")){
            String volTitle=longTitle+suffix;
            var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")
                    ?Jsoup.parse(SEARCH.replace(TITLE,volTitle),url)
                    :detail(DETAIL.replace(TITLE,volTitle),url));
            var result=plugin.lookup(new BookMetadataPlugin.Input(longTitle,"Chaoplanoy",null,null,MetadataLookupCache.none(),()->null,()->{}));
            assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,result.status(),volTitle);
            assertEquals(TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,result.selection().matchReason(),volTitle);
            assertEquals(1,result.selection().candidateCount(),volTitle);
            var cand=result.selection().candidates().get(0);
            assertEquals(volTitle,cand.title(),volTitle);
            assertEquals("148360",cand.externalId(),volTitle);
            assertEquals(List.of("Chaoplanoy"),cand.authors(),volTitle);
            assertEquals("单卷条目",cand.edition(),volTitle);
            assertTrue(result.warnings().stream().anyMatch(w->w.contains("单卷")),volTitle);
        }
    }
    @Test void realEmptyMarkerMeansNotFound(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse(EMPTY,url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,plugin.lookup(input(null,null,null,MetadataLookupCache.none())).status());
    }
    @Test void unknownMarkupDoesNotBecomeNotFound(){
        var client=new BookwalkerClient(MetadataLookupCache.none(),(url,cookie)->Jsoup.parse("<h2>网页升级</h2>",url),null,()->{});
        assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,assertThrows(MetadataSourceException.class,()->client.search("测试")).getReason());
    }
    @Test void challengeDoesNotBecomeNotFound(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->Jsoup.parse("<title>安全验证</title>",url));
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,assertThrows(MetadataSourceException.class,()->plugin.lookup(input(null,null,null,MetadataLookupCache.none()))).getReason());
    }
    @Test void incorrectProductIdIsRejected(){
        var client=new BookwalkerClient(MetadataLookupCache.none(),(url,cookie)->detail(DETAIL.replace("\"product_id\":148360","\"product_id\":148361"),url),null,()->{});
        assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,assertThrows(MetadataSourceException.class,()->client.detail("148360")).getReason());
    }
    @Test void missingMainAuthorIsNotACompleteDetail(){
        var client=new BookwalkerClient(MetadataLookupCache.none(),(url,cookie)->detail(DETAIL.replace("\"author\":[{\"name\":\"Chaoplanoy\",\"id\":54302}]","\"author\":[]"),url),null,()->{});
        assertThrows(MetadataSourceException.class,()->client.detail("148360"));
    }
    @Test void malformedIdAndIsbnFailBeforeAnyNetworkCall(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{fail("unexpected request");return null;});
        assertThrows(IllegalArgumentException.class,()->plugin.lookup(input(null,null,"../other",MetadataLookupCache.none())));
        assertThrows(IllegalArgumentException.class,()->plugin.lookup(input(null,"9780000000000",null,MetadataLookupCache.none())));
    }
    @Test void audioEditionIsNotAdoptedAsAnEbook(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->url.contains("/search?")?Jsoup.parse(SEARCH,url):detail(DETAIL.replace("\"is_audio_product\":false","\"is_audio_product\":true"),url));
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,plugin.lookup(input(null,null,"148360",MetadataLookupCache.none())).status());
    }
    @Test void manualQueryUsesFullIntroductionAndDistinctCreatorRoles(){
        var request=new ScraperSearchRequest();request.setQuery("粉红理论");var result=new BookwalkerSearchProvider(pages()).search(request).get(0);
        assertTrue(result.getAssetDraft().getSummary().contains("第二段简介"));assertEquals(List.of("烤鴨的鴨"),result.getAssetDraft().getPendingCreators().get(CreatorRole.TRANSLATOR));
        assertEquals("9786267152188",result.getExtraData().get("isbn"));assertNull(((BookDetailDraft)result.getDetailDraft()).getPublishedDate());
    }
    @Test void automaticAndManualLookupsShareSerializedCacheAndChecksBypassIt(){
        var cache=new MemoryCache();var calls=new AtomicInteger();BookwalkerClient.Fetcher fetch=(url,cookie)->{calls.incrementAndGet();return pages().fetch(url,cookie);};
        new BookwalkerMetadataPlugin(fetch).lookup(input(null,null,null,cache));
        var provider=new BookwalkerSearchProvider(fetch);provider.setMetadataLookupCache(cache);var request=new ScraperSearchRequest();request.setTitle("粉红理论");assertEquals(1,provider.search(request).size());
        assertEquals(2,calls.get());provider.checkConnectivity(null);assertEquals(3,calls.get());
    }
    @Test void cancellationPrecedesCredentialAcquisition(){
        var input=new BookMetadataPlugin.Input("测试",null,null,null,MetadataLookupCache.none(),()->{fail("acquired secret");return null;},()->{throw new IllegalStateException("cancelled");});
        assertThrows(IllegalStateException.class,()->new BookwalkerMetadataPlugin(pages()).lookup(input));
    }
    @Test void credentialsAreReleasedAndCopiesClearedOnFailure(){
        byte[] copy={65,66};var closed=new AtomicBoolean();var secret=new PipelineResolvedSecret(){public byte[] copyBytes(){return copy;}public boolean isClosed(){return closed.get();}public void close(){closed.set(true);}};
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{throw new IOException("private cookie details");});
        var input=new BookMetadataPlugin.Input("测试",null,null,null,MetadataLookupCache.none(),()->secret,()->{});
        var failure=assertThrows(MetadataSourceException.class,()->plugin.lookup(input));assertFalse(failure.getMessage().contains("private"));assertTrue(closed.get());assertArrayEquals(new byte[2],copy);
    }
    @Test void timeoutIsDistinctFromMissingBook(){
        var plugin=new BookwalkerMetadataPlugin((url,cookie)->{throw new SocketTimeoutException();});
        assertEquals(MetadataSourceException.Reason.TIMEOUT,assertThrows(MetadataSourceException.class,()->plugin.lookup(input(null,null,null,MetadataLookupCache.none()))).getReason());
    }
    @Test void authenticatedQueriesDoNotUsePublicCache(){
        var cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){fail("authenticated metadata entered public cache");return null;}};
        var client=new BookwalkerClient(cache,pages(),new byte[]{65},()->{});
        assertEquals(1,client.search("粉红理论").books().size());assertEquals("148360",client.detail("148360").id());
    }
    @Test @EnabledIfSystemProperty(named="bookwalker.live",matches="true") void liveWorkAndEditionLookupThenManualSearch(){
        var cache=new MemoryCache();var plugin=new BookwalkerMetadataPlugin();
        var work=plugin.lookup(input(null,null,null,cache));assertEquals(BookMetadataPlugin.Status.FOUND,work.status());assertFalse(work.fields().containsKey("isbn"));
        var edition=plugin.lookup(input("Chaoplanoy","9786267152188",null,cache));assertEquals(BookMetadataPlugin.Status.FOUND,edition.status());assertEquals("三日月",edition.fields().get("publisher").value());
        var provider=new BookwalkerSearchProvider();provider.setMetadataLookupCache(cache);var request=new ScraperSearchRequest();request.setTitle("粉红理论");var results=provider.search(request);
        assertEquals(1,results.size());assertTrue(results.get(0).getAssetDraft().getSummary().length()>500);assertTrue(edition.fields().containsKey("authorProfiles"));
        System.out.println("BOOKWALKER_LIVE_OK sourceId="+results.get(0).getExternalId()+" summaryLength="+results.get(0).getAssetDraft().getSummary().length()+" cacheEntries="+cache.values.size());
    }
}
