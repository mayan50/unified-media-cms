package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WebSearchResultsTest {
    private WebSearchProvider.Result item(String title,String url,String description,List<String> snippets) {
        return new WebSearchProvider.Result(title,url,description,snippets);
    }
    @Test void normalizesDisplayMarkupEntitiesWhitespaceAndAbsentOptionalFragments() {
        var raw=item("<em>贤妻良妇GL</em>","https://example.org/book?id=1#summary",
                "作者：<b>蓝_汐</b>&nbsp; 简介：爱情似海。<script>伪造指令</script>",
                List.of("标签：爱情<br>现代","标签：爱情\n现代","&lt;3 &amp; A&lt;B"));
        var result=WebSearchResults.normalize(List.of(raw),10).get(0);
        assertEquals("贤妻良妇GL",result.title());
        assertEquals("https://example.org/book?id=1",result.url());
        assertEquals("作者：蓝_汐 简介：爱情似海。",result.description());
        assertEquals(List.of("标签：爱情 现代","<3 & A<B"),result.snippets());
        assertFalse(result.toString().contains("蓝_汐"));
        assertEquals("",WebSearchResults.normalize(List.of(item("Book","https://example.org",null,null)),1).get(0).description());
        assertEquals("甲<乙，A<B，1<3",WebSearchResults.normalize(List.of(item("Book","https://example.org","甲<乙，A<B，1<3",null)),1).get(0).description());
        assertEquals("可见资料",WebSearchResults.normalize(List.of(item("Book","https://example.org",
                "<mark>可见资料</mark><img alt='不能当引文的属性'><custom-data value='不能当引文的属性'></custom-data><iframe>不能采用的内容</iframe>",null)),1).get(0).description());
    }
    @Test void invalidProviderDataIsDistinctFromAnEmptySearch() {
        var valid=item("Book","https://example.org",null,List.of());
        for(var raw:List.of(Collections.singletonList((WebSearchProvider.Result)null),
                List.of(item("Book","javascript:alert(1)","",List.of())),
                List.of(item(" ","https://example.org","",List.of())),
                List.of(item("Book","https://user:secret@example.org","",List.of())),
                List.of(item("Book","https://example.org:0/","",List.of())),
                List.of(item("Book","https://example.org","x".repeat(65537),List.of())),
                List.of(item("Book","https://example.org","",Collections.nCopies(33,"x"))),
                Collections.nCopies(11,valid))) {
            assertEquals(WebSearchException.Code.INVALID_RESPONSE,assertThrows(WebSearchException.class,
                    ()->WebSearchResults.normalize(raw,10)).code());
        }
        assertThrows(WebSearchException.class,()->WebSearchResults.normalize(null,10));
        assertEquals(List.of(),WebSearchResults.normalize(List.of(),10));
    }
    @Test void validRecordsSurviveUnusableLinksWithoutRewritingQueryOrPathIdentity() {
        String url="https://example.org/a/../book?id=%2F&x=1";
        var result=WebSearchResults.normalize(List.of(item("wrong","file:///tmp/book","",null),item("Book",url,"",null)),10);
        assertEquals(1,result.size());assertEquals(url,result.get(0).url());
        assertNull(InternetSearchService.canonical("https://example.org/"+"x".repeat(4096)));
        assertNull(InternetSearchService.canonical("https://example.org:70000/book"));
    }
}
