package com.unifiedmedia.cms.search.serpapi;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SerpApiSearchProviderTest {
    @Test void accountCheckUsesOfficialFreeEndpointAndProjectsOnlySafeFields() throws Exception {
        var json=new ObjectMapper().readTree("""
            {"account_status":"Active","api_key":"do-not-return-this","account_email":"private@example.org",
             "total_searches_left":249,"searches_per_month":250,"this_month_usage":1,
             "account_rate_limit_per_hour":50,"this_hour_searches":0,"plan_renewal_date":"2026-11-15"}
            """);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var provider=new SerpApiSearchProvider((uri,headers)->{
            calls.incrementAndGet();assertEquals("/account.json",uri.getPath());assertFalse(uri.getQuery().contains("engine="));assertFalse(uri.getQuery().contains("q="));return json;
        });
        assertTrue(provider.supportsConnectionCheck());
        var account=provider.checkConnection(new byte[]{1});
        assertEquals(249,account.remaining());assertEquals(250,account.monthlyLimit());assertEquals(1,calls.get());
        String safe=new ObjectMapper().writeValueAsString(account);
        assertFalse(safe.contains("do-not-return-this"));assertFalse(safe.contains("private@example.org"));
    }
    @Test void inactiveAccountFailsButOptionalUsageMayBeMissing() throws Exception {
        for(String body:new String[]{"{\"account_status\":\"Inactive\",\"total_searches_left\":20}"}) {
            var json=new ObjectMapper().readTree(body);
            assertThrows(WebSearchException.class,()->new SerpApiSearchProvider((u,h)->json).checkConnection(new byte[]{1}));
        }
        for(String body:new String[]{"{\"account_status\":\"Active\"}","{\"account_status\":\"Active\",\"total_searches_left\":-1,\"plan_renewal_date\":\"unknown\"}"}) {
            var json=new ObjectMapper().readTree(body);
            assertNull(new SerpApiSearchProvider((u,h)->json).checkConnection(new byte[]{1}).remaining());
        }
    }
    @Test void allThreeEnginesNormalizeOrganicResults() throws Exception {
        var json=new ObjectMapper().readTree("""
            {"search_metadata":{"status":"Success"},"organic_results":[
             {"title":"Book","link":"https://example.org/book","snippet":"Author"},
             {"title":"Unsafe","link":"https://user:secret@example.org/book"}]}
            """);
        for(String engine:new String[]{"google","baidu","bing"}) {
            var provider=new SerpApiSearchProvider((uri,headers)->{
                assertEquals("serpapi.com",uri.getHost());assertTrue(uri.getQuery().contains("engine="+engine));return json;
            });
            var results=provider.search(new WebSearchProvider.Query("book",""+engine,10),new byte[]{1});
            assertEquals(1,results.size());assertEquals("Author",results.get(0).description());
        }
    }
    @Test void errorsAreClassifiedWithoutLeakingVendorText() throws Exception {
        String[] messages={"Invalid API key. secret=fixture","You have run out of searches.","Unknown engine error secret=fixture"};
        WebSearchException.Code[] codes={WebSearchException.Code.AUTH,WebSearchException.Code.QUOTA,WebSearchException.Code.INVALID_RESPONSE};
        for(int i=0;i<messages.length;i++) {
            var json=new ObjectMapper().createObjectNode().put("error",messages[i]);
            var error=assertThrows(WebSearchException.class,()->new SerpApiSearchProvider((u,h)->json).search(new WebSearchProvider.Query("book","google",1),new byte[]{1}));
            assertEquals(codes[i],error.code());assertFalse(error.toString().contains("fixture"));assertNull(error.getCause());
        }
    }
    @Test void legitimateEmptyAndMalformed() throws Exception {
        var json=new ObjectMapper().readTree("{\"search_metadata\":{\"status\":\"Success\"}}");
        assertTrue(new SerpApiSearchProvider((u,h)->json).search(new WebSearchProvider.Query("book","baidu",1),new byte[]{1}).isEmpty());
        var bad=new ObjectMapper().readTree("{\"organic_results\":[]}");
        assertThrows(WebSearchException.class,()->new SerpApiSearchProvider((u,h)->bad).search(new WebSearchProvider.Query("book","bing",1),new byte[]{1}));
    }
    @Test void nonemptyButUnusableResultsAreNotReportedAsAnEmptySearch()throws Exception{
        var json=new ObjectMapper().readTree("{\"search_metadata\":{\"status\":\"Success\"},\"organic_results\":[{\"title\":\"Book\",\"link\":\"javascript:invalid\"}]}");
        assertEquals(WebSearchException.Code.INVALID_RESPONSE,assertThrows(WebSearchException.class,()->
                new SerpApiSearchProvider((u,h)->json).search(new WebSearchProvider.Query("book","google",1),new byte[]{1})).code());
    }
    @Test void originalQueryAndChineseLanguageAreExplicitWithoutInventedPagination()throws Exception {
        var response=new ObjectMapper().readTree("{\"search_metadata\":{\"status\":\"Success\"}}");
        for(String engine:new String[]{"google","baidu","bing"}) {
            var provider=new SerpApiSearchProvider((uri,headers)->{
                var params=new java.util.HashMap<String,String>();
                for(String pair:uri.getRawQuery().split("&")){var parts=pair.split("=",2);params.put(parts[0],java.net.URLDecoder.decode(parts[1],java.nio.charset.StandardCharsets.UTF_8));}
                assertEquals("\"贤妻良妇\" 蓝_汐",params.get("q"));
                if(engine.equals("google")){assertEquals("1",params.get("nfpr"));assertEquals("zh-cn",params.get("hl"));}
                if(engine.equals("baidu"))assertEquals("10",params.get("rn"));
                assertFalse(params.containsKey("num"));assertFalse(params.containsKey("count"));return response;
            });provider.search(new WebSearchProvider.Query("\"贤妻良妇\" 蓝_汐",engine,10),new byte[]{1});
        }
        new SerpApiSearchProvider((uri,headers)->{assertTrue(uri.getQuery().contains("nfpr=1"));assertFalse(uri.getQuery().contains("hl="));return response;})
                .search(new WebSearchProvider.Query("English title","google",10),new byte[]{1});
    }

}
