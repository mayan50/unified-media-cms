package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

/** 共用客户端边界、认证绕过、详情 codec：替代外部 HTTP，但不替代解析和结构化 codec。 */
class JjwxcMetadataCacheTest {
    static class MemoryCache implements MetadataLookupCache {
        Map<String,String> saved = new HashMap<>(); int calls;
        public <T> T getOrLoad(Lookup query, Codec<T> codec, Supplier<T> loader) {
            calls++; String key=query.source()+query.kind()+query.contract()+new TreeMap<>(query.parameters());
            try {
                if(saved.containsKey(key))return codec.decode(saved.get(key));
                T value=loader.get(); if(codec.cacheable(value)) saved.put(key,codec.encode(value)); return value;
            }catch(Exception e){throw new IllegalStateException("测试 codec 失败",e);}
        }
    }
    static class Http extends JjwxcHttpClient {
        int html,json; boolean failWap, empty;
        Http(boolean authenticated){super(authenticated ? "fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8):null);}
        @Override public String fetchHtml(String url) {
            html++;
            if(failWap && url.contains("/book2"))throw new IllegalStateException("fixture error");
            if(empty)return "";
            if(url.contains("assort"))return "<a href=\"/book2/123\">测试作品</a> --- <a href=\"/wapauthor/1\">作者</a>";
            if(url.contains("onebook"))return "<div itemprop='articleSection'>源站标题</div><div id='novelintro'>公开简介</div><div itemprop='author'>作者</div>";
            return "《源站标题》<li id=\"novelintro\">公开简介</li>";
        }
        @Override public String fetchJson(String url){json++;return url.contains("review") ? "cb({\"status\":200,\"data\":{\"scoreData\":{\"avgscore\":\"9.2\"},\"novelReviewList\":[{\"nickname\":\"读者\",\"truescore\":5,\"commentbody\":\"评价\"}]}})":"{\"status\":200,\"data\":[]}";}
    }
    private ScrapeCandidate seed(String title) {return new ScrapeCandidate("jjwxc","123",title,"种子简介",null,List.of(),List.of(),Map.of());}
    @Test void searchReuseAcrossClientInstances(){
        var cache=new MemoryCache();var http=new Http(false);
        assertEquals(1,new JjwxcSearchClient(http,cache).search("测试作品",null).size());
        assertEquals(1,new JjwxcSearchClient(http,cache).search("测试作品",null).size());
        assertEquals(1,http.html);assertEquals(1,cache.saved.size());
    }
    @Test void authenticatedSearchNeverConsultsPublicCache(){
        var cache=new MemoryCache();var http=new Http(true);
        var client=new JjwxcSearchClient(http,cache);client.search("测试作品",null);client.search("测试作品",null);
        assertEquals(0,cache.calls);assertEquals(2,http.html);
    }
    @Test void emptySearchIsNotCached(){
        var cache=new MemoryCache();var http=new Http(false);http.empty=true;
        var client=new JjwxcSearchClient(http,cache);client.search("无结果",null);client.search("无结果",null);
        assertTrue(cache.saved.isEmpty());assertEquals(2,http.html);assertEquals(2,http.json);
    }
    @Test void completeDetailRoundTripPreservesReviewsAndIndependentMutableLists(){
        var cache=new MemoryCache();var http=new Http(false);
        var first=new JjwxcDetailClient(http,cache).fetchDetail(seed("甲"));
        var second=new JjwxcDetailClient(http,cache).fetchDetail(seed("乙"));
        assertEquals("源站标题",second.getCandidate().title());assertEquals(2,http.html);assertEquals(1,http.json);
        assertEquals(9.2,second.getDetail().getRating());assertEquals("评价",second.getDetail().getReviews().get(0).getComment());
        first.getDetail().addAuthor("修改");assertFalse(second.getDetail().getAuthors().contains("修改"));assertTrue(second.isComplete());
    }
    @Test void partialDetailFailureNeverCached(){
        var cache=new MemoryCache();var http=new Http(false);http.failWap=true;
        var first=new JjwxcDetailClient(http,cache).fetchDetail(seed("甲"));new JjwxcDetailClient(http,cache).fetchDetail(seed("乙"));
        assertFalse(first.isComplete());assertTrue(cache.saved.isEmpty());assertEquals(4,http.html);
    }
    @Test void authenticatedDetailNeverConsultsPublicCache(){
        var cache=new MemoryCache();var http=new Http(true);new JjwxcDetailClient(http,cache).fetchDetail(seed("甲"));
        assertEquals(0,cache.calls);assertTrue(cache.saved.isEmpty());
    }
}
