package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DoubanBookSearchPageParserTest {
    static String item(int id){return """
        {"tpl_name":"search_subject","id":%d,"title":"<em>活着</em>",
         "url":"https://book.douban.com/subject/%d/","abstract":"余华 / 作家出版社 / 2012-8 / 28.00元",
         "abstract_2":"不把搜索摘要冒充完整简介","cover_url":"https://img3.doubanio.com/book.jpg","rating":{"value":9.4}}
        """.formatted(id,id);}
    static org.jsoup.nodes.Document page(String data){return Jsoup.parse("<div id='root'></div><script>window.__DATA__ = "+data+"; window.__USER__ = {\"privateFixture\":\"not-book-data\"}; throw new Error('must-not-execute');</script>","https://book.douban.com/subject_search");}
    @Test void realBootstrapShapeIncludesEditionsAndPublicationWithoutReadingUserScript() {
        var items=new ArrayList<String>();for(int id=1;id<=15;id++)items.add(item(id));
        items.add(item(1));items.add("{\"tpl_name\":\"search_series\",\"id\":99,\"title\":\"丛书\"}");
        var results=DoubanBookSearchPageParser.embedded(page("{\"count\":17,\"error_info\":\"\",\"items\":["+String.join(",",items)+"]}")).orElseThrow();
        assertEquals(15,results.size());assertEquals(15,results.stream().map(c->c.externalId()).distinct().count());
        var first=results.get(0);assertEquals("活着",first.title());assertEquals(List.of("余华"),first.authors());assertNull(first.summary());
        assertEquals("作家出版社",first.extraData().get("publisher"));assertEquals("2012-08",first.extraData().get("publishedDate"));
        assertEquals("2012-8",first.extraData().get("sourcePublishedDateText"));assertEquals("28.00元",first.extraData().get("price"));
        assertEquals("9.4",first.extraData().get("rating"));assertFalse(first.extraData().containsKey("privateFixture"));
        assertFalse(first.extraData().containsKey("isbn"));assertFalse(first.extraData().containsKey("workId"));
    }
    @ParameterizedTest @ValueSource(strings={"{\"items\":{}}","{\"items\":[],\"error_info\":\"failed\"}","{\"items\":[],\"error_info\":{}}","{broken-json}"})
    void brokenBootstrapIsNotEmptyResults(String data){assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,assertThrows(MetadataSourceException.class,()->DoubanBookSearchPageParser.embedded(page(data))).getReason());}
    @Test void validEmptyPageIsEmptyAndMissingBootstrapRemainsDistinct() {
        assertTrue(DoubanBookSearchPageParser.embedded(page("{\"items\":[],\"error_info\":null}")).orElseThrow().isEmpty());
        assertTrue(DoubanBookSearchPageParser.embedded(Jsoup.parse("<div id='root'></div>")).isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"https://wrong.example/subject/1/","javascript://book.douban.com/subject/1/","https://someone@book.douban.com/subject/1/","https://book.douban.com:444/subject/1/","https://book.douban.com/subject/2/"})
    void rejectsCrossSourceOrMismatchedIdentity(String url){
        assertThrows(MetadataSourceException.class,()->DoubanBookSearchPageParser.embedded(page("{\"items\":["+item(1).replace("https://book.douban.com/subject/1/",url)+"]}")));
    }
    @Test void challengesStillWinOverPlausibleEmbeddedBookData() {
        var client=new DoubanSearchClient(MetadataLookupCache.none(),(url,cookie)->{var page=page("{\"items\":["+item(1)+"]}");page.title("豆瓣安全验证");return page;});
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,assertThrows(MetadataSourceException.class,()->client.fullSearch("活着",null)).getReason());
    }
    @Test void pageSizeIsBoundedAndUncertainDatesDoNotBecomePublicationFacts() {
        var items=new ArrayList<String>();for(int id=1;id<=30;id++)items.add(item(id).replace("2012-8","日期不详"));
        var results=DoubanBookSearchPageParser.embedded(page("{\"items\":["+String.join(",",items)+"]}")).orElseThrow();
        assertEquals(20,results.size());assertFalse(results.get(0).extraData().containsKey("publishedDate"));assertFalse(results.get(0).extraData().containsKey("publisher"));
    }
    @Test void authenticatedFullSearchUsesEmbeddedDataAndNeverThePublicCache() {
        var cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup key,Codec<T> codec,java.util.function.Supplier<T> loader){throw new AssertionError("no authenticated cache");}};
        var client=new DoubanSearchClient(cache,(url,cookie)->{assertEquals("session=fixture",cookie);return page("{\"items\":["+item(1)+"]}");});
        assertEquals(1,client.fullSearch("活着","session=fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8)).size());
    }
}
