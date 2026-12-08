package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcHttpClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class JjwxcSearchProviderTest {
    @Test void candidatesCarryAuthorReferenceButNeverRequestAuthorHomepageBeforeSelection() {
        var provider=new JjwxcSearchProvider(){
            @Override JjwxcHttpClient createHttpClient(byte[] cookie){return new JjwxcHttpClient(){
                @Override public String fetchHtml(String url){
                    assertFalse(url.contains("oneauthor.php"));
                    if(url.contains("assort"))return "<a href=\"/book2/123\">测试书</a> --- <a href=\"/wapauthor/1\">作者</a>";
                    return "<div itemprop=articleSection>测试书</div><a href='https://www.jjwxc.net/oneauthor.php?authorid=456'><span itemprop=author>作者</span></a>";
                }
                @Override public String fetchJson(String url){return "{}";}
            };}
        };
        var result=provider.search(ScraperSearchRequest.builder().title("测试书").build()).get(0);
        var extras=((com.unifiedmedia.cms.pipeline.core.BookDetailDraft)result.getDetailDraft()).getExtraData();
        var profiles=(java.util.List<?>)extras.get("authorProfiles");assertNotNull(profiles);
        assertEquals("456",((java.util.Map<?,?>)profiles.get(0)).get("sourceId"));
    }
    @Test void manualSearchExposesSafePartialDetailWarningSeparatelyFromMetadata() {
        var provider=new JjwxcSearchProvider(){
            @Override JjwxcHttpClient createHttpClient(byte[] cookie){return new JjwxcHttpClient(){
                @Override public String fetchHtml(String url){
                    if(url.contains("assort")) return "<a href=\"/book2/123\">测试书</a> --- <a href=\"/wapauthor/1\">作者</a>";
                    return "<div itemprop='articleSection'>测试书</div><div itemprop='author'>作者</div>";
                }
                @Override public String fetchJson(String url){throw new IllegalStateException("fixture-private-cookie");}
            };}
        };
        var result=provider.search(ScraperSearchRequest.builder().title("测试书").build()).get(0);
        assertEquals(1,result.getWarnings().size());assertTrue(result.getWarnings().get(0).startsWith("评分与评论："));
        assertFalse(result.getWarnings().toString().contains("fixture"));
        assertFalse(result.getExtraData().containsKey("warnings"));
    }
    @Test void connectivityBypassesCacheAndDetailsAndClosesClient() {
        var closed=new AtomicBoolean();var fetched=new AtomicBoolean();
        var provider=new JjwxcSearchProvider() {
            @Override JjwxcHttpClient createHttpClient(byte[] cookie) {
                return new JjwxcHttpClient(cookie) {
                    @Override public String fetchHtml(String url) {throw new AssertionError("No details or fallback in probe");}
                    @Override public String fetchJson(String url) {
                        assertTrue(url.contains("search_ajax.php"));fetched.set(true);
                        return "{\"status\":200,\"data\":[]}";
                    }
                    @Override public void close() {super.close();closed.set(true);}
                };
            }
        };
        provider.setMetadataLookupCache(new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader) {
                throw new AssertionError("Connectivity must not use cached results");
            }
        });
        provider.checkConnectivity(null);assertTrue(fetched.get());assertTrue(closed.get());
    }
    @Test void authenticatedManualProviderUsesCredentialClientAndClosesItWithoutPublicCache() {
        var closed=new AtomicBoolean();var fetched=new AtomicBoolean();
        var provider=new JjwxcSearchProvider() {
            @Override JjwxcHttpClient createHttpClient(byte[] cookie) {
                assertEquals("session=fixture",new String(cookie,java.nio.charset.StandardCharsets.UTF_8));
                return new JjwxcHttpClient(cookie) {
                    @Override public String fetchHtml(String url) {
                        assertTrue(hasAuthentication());fetched.set(true);return "<html>没有匹配作品</html>";
                    }
                    @Override public String fetchJson(String url) {return "{\"status\":200,\"data\":[]}";}
                    @Override public void close() {super.close();closed.set(true);assertFalse(hasAuthentication());}
                };
            }
        };
        provider.setMetadataLookupCache(new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader) {
                throw new AssertionError("Authenticated search must not touch public cache");
            }
        });
        assertEquals("JjwxcScraperNode",provider.getConfigurationNodeTypeId());
        assertTrue(provider.search(ScraperSearchRequest.builder().title("测试书").build(),
                "session=fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8)).isEmpty());
        assertTrue(fetched.get());assertTrue(closed.get());
    }
}
