package com.unifiedmedia.cms.booksources;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class NuxtStateTest {
    @Test void numericExponentsAreNotBindingNames() {
        var node = NuxtState.read(Jsoup.parse("<script>window.__NUXT__=(function(e){return {quantity:1e3,bound:e}}(7));</script>"));
        assertEquals(1000, node.path("quantity").asInt());
        assertEquals(7, node.path("bound").asInt());
    }
    @Test void expandsBindingsWithoutReplacingKeysOrStringContents() {
        var node = NuxtState.read(Jsoup.parse("""
            <script>window.__NUXT__=(function(a,b){return {a:a,book:{title:b,text:"a;return {not code}"}}}(42,"作品"));</script>
            """));
        assertEquals(42, node.path("a").asInt());
        assertEquals("作品", node.path("book").path("title").asText());
        assertEquals("a;return {not code}", node.path("book").path("text").asText());
    }
    @Test void refusesExecutableOrUnexpectedStatements() {
        for (String code : new String[]{
                "window.__NUXT__=(function(a){a.title=fetch(\"https://example.invalid\");return {book:a}}({}));",
                "window.__NUXT__=(function(a){alert(1);return {book:a}}({}));", "window.__NUXT__={book:42}",
                "window.__NUXT__=(function(a){a.title=42;return {book:a}}({}));"})
            assertThrows(RuntimeException.class, () -> NuxtState.read(Jsoup.parse("<script>" + code + "</script>")));
    }
}
