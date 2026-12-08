package com.unifiedmedia.cms.booksources;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class NovelSourceTest {
    private static final PublicNovelClient.Book TARGET = new PublicNovelClient.Book("42", "同名小说", "正确作者", "这是有来源的完整简介。", "https://example.org/cover.jpg", List.of("都市"), List.of("成长"), "完结", "https://example.org/book/42");
    private static final PublicNovelClient.Book OTHER = new PublicNovelClient.Book("43", "同名小说", "另一作者", "不同作品", null, List.of(), List.of(), null, "https://example.org/book/43");
    private static NovelMetadataSource source(PublicNovelClient.Page page, PublicNovelClient.Book detail, AtomicInteger reads) {
        return new NovelMetadataSource("fixture", "FixtureSource", "测试来源", (cache, cancel) -> new PublicNovelClient("fixture", cache, cancel, url -> { throw new AssertionError("unexpected network"); }) {
            protected Page searchPage(String query) { reads.incrementAndGet(); return page; }
            protected Book detailPage(String id) { reads.incrementAndGet(); return detail; }
        }) {};
    }
    private static BookMetadataPlugin.Input input(String author, MetadataLookupCache cache, Runnable cancel) {
        return new BookMetadataPlugin.Input("同名小说", author, null, null, cache,
                () -> { throw new AssertionError("public source must not lease credentials"); }, cancel);
    }
    @Test void resolvesTheCorrectAuthorAmongSameTitlesEvenWithFurtherPages() {
        var source = source(new PublicNovelClient.Page(List.of(OTHER, TARGET), true), TARGET, new AtomicInteger());
        var result = source.lookup(input("正确作者", MetadataLookupCache.none(), () -> {}));
        assertEquals(BookMetadataPlugin.Status.FOUND, result.status());
        assertEquals("正确作者", result.fields().get("author").value());
        assertEquals(List.of("都市"), result.fields().get("categories").value());
        assertEquals(List.of("成长"), result.fields().get("tags").value());
        assertTrue(Collections.disjoint(result.fields().keySet(), Set.of("isbn", "publisher", "wordCount", "publishedDate")));
    }
    @Test void incompleteIdentityAndDetailConflictRequireSelection() {
        var page = new PublicNovelClient.Page(List.of(TARGET), true);
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,
                source(page, TARGET, new AtomicInteger()).lookup(input(null, MetadataLookupCache.none(), () -> {})).status());
        var changedAuthor = new PublicNovelClient.Book("42", "同名小说", "另一作者", "不同作品", null, List.of(), List.of(), null, "https://example.org/book/42");
        var conflict = source(page, changedAuthor, new AtomicInteger()).lookup(input("正确作者", MetadataLookupCache.none(), () -> {}));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION, conflict.status());
        assertTrue(conflict.fields().isEmpty());
        assertThrows(MetadataSourceException.class, () -> source(page, OTHER, new AtomicInteger())
                .lookup(input("正确作者", MetadataLookupCache.none(), () -> {})));
    }
    @Test void cachesPublicSearchAndDetailAsJsonAndChecksCancellationBeforeReading() {
        var values = new HashMap<MetadataLookupCache.Lookup, String>();
        MetadataLookupCache cache = new MetadataLookupCache() {
            public <T> T getOrLoad(Lookup key, Codec<T> codec, java.util.function.Supplier<T> loader) {
                try {
                    if (values.containsKey(key)) return codec.decode(values.get(key));
                    T value = loader.get(); if (codec.cacheable(value)) values.put(key, codec.encode(value)); return value;
                } catch (RuntimeException failure) { throw failure; }
                catch (Exception failure) { throw new AssertionError(failure); }
            }
        };
        var reads = new AtomicInteger(); var source = source(new PublicNovelClient.Page(List.of(TARGET), false), TARGET, reads);
        source.lookup(input("正确作者", cache, () -> {})); source.lookup(input("正确作者", cache, () -> {}));
        assertEquals(2, reads.get()); assertEquals(2, values.size());
        assertThrows(IllegalStateException.class, () -> source.lookup(input("正确作者", cache, () -> { throw new IllegalStateException("cancelled"); })));
        assertEquals(2, reads.get());
    }
    @Test void knownEmptyResultDoesNotFetchDetailsAndInvalidBooksAreRejected() {
        var reads = new AtomicInteger();
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, source(new PublicNovelClient.Page(List.of(), false), TARGET, reads)
                .lookup(input("正确作者", MetadataLookupCache.none(), () -> {})).status());
        assertEquals(1, reads.get());
        var recommendation = new PublicNovelClient.Book("44", "另一部推荐小说", "正确作者", "推荐内容", null, List.of(), List.of(), null, "https://example.org/book/44");
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND,
                source(new PublicNovelClient.Page(List.of(recommendation), true), TARGET, reads)
                        .lookup(input("正确作者", MetadataLookupCache.none(), () -> {})).status());
        assertEquals(2, reads.get());
        assertThrows(RuntimeException.class, () -> new PublicNovelClient.Book("../../1", "作品", "作者", null, null, List.of(), List.of(), null, "https://example.org"));
        assertThrows(RuntimeException.class, () -> new PublicNovelClient.Book("42", "作品", "", null, null, List.of(), List.of(), null, "https://example.org"));
    }
}
