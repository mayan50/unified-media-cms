package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JjwxcDetailFailureTest {
    private ScrapeCandidate seed(){return new ScrapeCandidate("jjwxc","123","种子书名",null,null,List.of("作者"),null,Map.of());}
    @Test void bothCoreRequestsFailInsteadOfPublishingSeedAsScrapedDetail() {
        try(var http=new JjwxcHttpClient(){
            @Override public String fetchHtml(String url){throw MetadataSourceException.httpStatus(503);}
            @Override public String fetchJson(String url){throw new AssertionError("Do not request reviews after total detail failure");}
        }) {
            var failure=assertThrows(MetadataSourceException.class,()->new JjwxcDetailClient(http).fetchDetail(seed()));
            assertEquals(MetadataSourceException.Reason.UPSTREAM_UNAVAILABLE,failure.getReason());
        }
    }
    @Test void deniedCoreRequestStopsImmediatelyWithoutAlternativeRequests() {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        try(var http=new JjwxcHttpClient(){
            @Override public String fetchHtml(String url){calls.incrementAndGet();throw MetadataSourceException.httpStatus(403);}
            @Override public String fetchJson(String url){throw new AssertionError("No request after denial");}
        }) {
            assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,assertThrows(MetadataSourceException.class,
                    ()->new JjwxcDetailClient(http).fetchDetail(seed())).getReason());assertEquals(1,calls.get());
        }
    }
    @Test void missingReviewsKeepCoreFieldsWithExplicitSafeWarnings() {
        try(var http=new JjwxcHttpClient(){
            @Override public String fetchHtml(String url){return "<div itemprop='articleSection'>源站书名</div><div itemprop='author'>作者</div>";}
            @Override public String fetchJson(String url){throw new IllegalStateException("fixture-private-cookie");}
        }) {
            var result=new JjwxcDetailClient(http).fetchDetail(seed());
            assertEquals("源站书名",result.getCandidate().title());assertFalse(result.isComplete());
            assertEquals(1,result.getWarnings().size());assertTrue(result.getWarnings().get(0).startsWith("评分与评论："));
            assertFalse(result.getWarnings().toString().contains("fixture"));
            assertThrows(UnsupportedOperationException.class,()->result.getWarnings().add("x"));
        }
    }
    @Test void interruptedReviewCannotBecomePartialSuccess() {
        try(var http=new JjwxcHttpClient(){
            @Override public String fetchHtml(String url){return "<div itemprop='articleSection'>源站书名</div>";}
            @Override public String fetchJson(String url) throws Exception {throw new InterruptedException("fixture-private");}
        }) {
            assertEquals(MetadataSourceException.Reason.INTERRUPTED,assertThrows(MetadataSourceException.class,
                    ()->new JjwxcDetailClient(http).fetchDetail(seed())).getReason());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {Thread.interrupted();}
    }
}
