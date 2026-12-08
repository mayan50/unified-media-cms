package com.unifiedmedia.cms.search.brave;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class BraveSearchProviderTest {
    @Test void connectionCheckIsOneDeclaredMeteredSearchWithoutAccountRequirement() throws Exception {
        var json=new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"type\":\"search\"}");
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var provider=new BraveSearchProvider((uri,headers)->{calls.incrementAndGet();assertTrue(uri.getQuery().contains("count=1"));return json;});
        assertTrue(provider.supportsConnectionCheck());assertTrue(provider.connectionCheckConsumesSearch());
        assertNull(provider.checkConnection(new byte[]{1}));assertEquals(1,calls.get());
    }
    @Test void exactQueryAndCredentialHeaderWithSafeResults() throws Exception {
        var json=new ObjectMapper().readTree("""
            {"type":"search","web":{"results":[
              {"title":"贤妻良妇GL / 蓝_汐","url":"https://example.org/book","description":"简介","extra_snippets":["状态完结"]},
              {"title":"unsafe","url":"javascript:alert(1)"}]}}
            """);
        var provider=new BraveSearchProvider((uri,headers)->{
            assertEquals("api.search.brave.com",uri.getHost());
            assertTrue(uri.getRawQuery().contains(WebSearchHttp.encode("\"贤妻良妇\" \"蓝_汐\"")));
            assertTrue(uri.getQuery().contains("spellcheck=false"));
            assertFalse(uri.toString().contains("fixture-key"));
            assertEquals("fixture-key",headers.get("X-Subscription-Token"));return json;
        });
        var results=provider.search(new WebSearchProvider.Query("\"贤妻良妇\" \"蓝_汐\"","brave",10),"fixture-key".getBytes(StandardCharsets.UTF_8));
        assertEquals(1,results.size());assertEquals("状态完结",results.get(0).snippets().get(0));
    }
    @Test void emptyAndMalformedAreDifferent() throws Exception {
        var empty=new ObjectMapper().readTree("{\"type\":\"search\"}");
        assertTrue(new BraveSearchProvider((u,h)->empty).search(new WebSearchProvider.Query("book","brave",1),new byte[]{1}).isEmpty());
        var malformed=new ObjectMapper().readTree("{\"type\":\"search\",\"web\":{\"results\":{}}}");
        var error=assertThrows(WebSearchException.class,()->new BraveSearchProvider((u,h)->malformed).search(new WebSearchProvider.Query("book","brave",1),new byte[]{1}));
        assertEquals(WebSearchException.Code.INVALID_RESPONSE,error.code());
    }
    @Test void unsupportedEngineNeverSendsRequest() {
        var provider=new BraveSearchProvider((u,h)->{fail("must not call");return null;});
        assertThrows(IllegalArgumentException.class,()->provider.search(new WebSearchProvider.Query("book","google",1),new byte[]{1}));
    }
    @Test void nonemptyButUnusableResultsAreNotReportedAsAnEmptySearch()throws Exception{
        var json=new ObjectMapper().readTree("{\"type\":\"search\",\"web\":{\"results\":[{\"title\":\"Book\",\"url\":\"javascript:invalid\"}]}}");
        assertEquals(WebSearchException.Code.INVALID_RESPONSE,assertThrows(WebSearchException.class,()->
                new BraveSearchProvider((u,h)->json).search(new WebSearchProvider.Query("book","brave",1),new byte[]{1})).code());
    }
}
