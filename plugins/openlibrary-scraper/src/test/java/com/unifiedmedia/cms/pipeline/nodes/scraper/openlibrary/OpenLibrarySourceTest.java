package com.unifiedmedia.cms.pipeline.nodes.scraper.openlibrary;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class OpenLibrarySourceTest {
    @Test void publicationDatesKeepPrecisionAndRejectInvalidCalendarDates(){
        assertEquals("2016-06-01",OpenLibraryMetadataPlugin.publicationDate("Jun 01, 2016"));
        assertEquals("1988-10-01",OpenLibraryMetadataPlugin.publicationDate("October 1, 1988"));
        assertEquals("2017",OpenLibraryMetadataPlugin.publicationDate("2017"));assertEquals("2017-09",OpenLibraryMetadataPlugin.publicationDate("2017-9"));
        assertNull(OpenLibraryMetadataPlugin.publicationDate("2019-02-29"));assertNull(OpenLibraryMetadataPlugin.publicationDate("Foo 1, 2016"));assertNull(OpenLibraryMetadataPlugin.publicationDate("日期不详"));
    }
    private static final String ISBN="9787229100605";
    private static final String SEARCH="""
        {"numFound":1,"docs":[{"title":"三体","author_name":["刘慈欣","翻译者"],"editions":{"numFound":46,"docs":[{"key":"/books/OL1M","title":"三体"}]}}]}
        """;
    private static final String EDITION="""
        {"key":"/books/OL1M","title":"三体","works":[{"key":"/works/OL1W"}],"authors":[{"key":"/authors/OL1A"}],
         "publishers":["重庆出版社"],"publish_date":"2016-06-01","isbn_13":["9787229100605"],"number_of_pages":299,"languages":[{"key":"/languages/chi"}],"covers":[10479498]}
        """;
    private static final String WORK="""
        {"key":"/works/OL1W","title":"三体","description":{"value":"有明确来源的作品简介"},"subjects":["Science fiction"],"authors":[{"author":{"key":"/authors/OL1A"}},{"author":{"key":"/authors/OL2A"}}]}
        """;
    private static String fixture(String url){
        if(url.contains("/search.json?"))return SEARCH;
        if(url.endsWith("/books/OL1M.json"))return EDITION;
        if(url.endsWith("/works/OL1W.json"))return WORK;
        if(url.endsWith("/authors/OL1A.json"))return "{\"key\":\"/authors/OL1A\",\"name\":\"刘慈欣\",\"alternate_names\":[\"Cixin Liu\"],\"bio\":\"科幻作家\"}";
        throw new AssertionError("unexpected request");
    }
    private static BookMetadataPlugin.Input input(String isbn,String id,MetadataLookupCache cache){return new BookMetadataPlugin.Input("三体","刘慈欣",isbn,id,cache,()->{throw new AssertionError("anonymous source must not request credentials");},()->{});}
    @Test void authorOnlySearchChecksEditionAuthorAliasesRatherThanAggregatedContributors(){
        var provider=new OpenLibrarySearchProvider(OpenLibrarySourceTest::fixture);
        assertEquals(1,provider.search(ScraperSearchRequest.builder().author("Cixin Liu").build()).size());
        assertTrue(provider.search(ScraperSearchRequest.builder().author("翻译者").build()).isEmpty());
    }
    @Test void workIdentityDoesNotAdoptPublicationOrAggregatedCreators(){
        var result=new OpenLibraryMetadataPlugin(OpenLibrarySourceTest::fixture).lookup(input(null,null,MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.FOUND,result.status());
        assertFalse(result.fields().containsKey("isbn"));assertFalse(result.fields().containsKey("publisher"));assertFalse(result.fields().containsKey("pages"));assertFalse(result.fields().containsKey("externalIds"));
        assertEquals("刘慈欣",result.fields().get("author").value());
        assertEquals(List.of(Map.of("name","刘慈欣","role","AUTHOR")),result.fields().get("creators").value());
    }
    @Test void isbnAndExplicitEditionPermitEditionFieldsButMismatchRequiresSelection(){
        var source=new OpenLibraryMetadataPlugin(OpenLibrarySourceTest::fixture);
        for(var request:List.of(input(ISBN,null,MetadataLookupCache.none()),input(null,"OL1M",MetadataLookupCache.none()))){
            var result=source.lookup(request);assertEquals(BookMetadataPlugin.Status.FOUND,result.status());
            assertEquals(ISBN,result.fields().get("isbn").value());assertEquals("重庆出版社",result.fields().get("publisher").value());assertEquals(299,result.fields().get("pages").value());
        }
        var mismatch=source.lookup(input("9780140328721","OL1M",MetadataLookupCache.none()));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,mismatch.status());assertTrue(mismatch.fields().isEmpty());
    }
    @Test void automaticAndManualCallsShareSerializedCache(){
        var storage=new HashMap<MetadataLookupCache.Lookup,String>();
        MetadataLookupCache cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup key,Codec<T> codec,java.util.function.Supplier<T> loader){
            try{if(storage.containsKey(key))return codec.decode(storage.get(key));T value=loader.get();storage.put(key,codec.encode(value));return value;}
            catch(RuntimeException failure){throw failure;}catch(Exception failure){throw new AssertionError(failure);}
        }};
        var reads=new AtomicInteger();PublicNovelClient.Fetcher fetcher=url->{reads.incrementAndGet();return fixture(url);};
        var source=new OpenLibraryMetadataPlugin(fetcher);source.lookup(input(null,null,cache));assertEquals(4,reads.get());
        var provider=new OpenLibrarySearchProvider(fetcher);provider.setMetadataLookupCache(cache);
        var result=provider.search(ScraperSearchRequest.builder().title("三体").author("刘慈欣").build());
        assertEquals(4,reads.get());assertEquals(1,result.size());assertEquals("刘慈欣",result.get(0).getAssetDraft().getAuthor());
        assertEquals(ISBN,result.get(0).getExtraData().get("isbn"));assertFalse(result.get(0).getWarnings().isEmpty());
        assertEquals(0,provider.getSearchFields().stream().filter(SearchFieldDef::isRequired).count());
    }
    @Test void unknownPagesDoNotBecomeEmptyResultsAndBadIdsNeverReachNetwork(){
        var source=new OpenLibraryMetadataPlugin(url->"{}");assertThrows(MetadataSourceException.class,()->source.lookup(input(null,null,MetadataLookupCache.none())));
        var empty=new OpenLibraryMetadataPlugin(url->"{\"numFound\":0,\"docs\":[]}");assertEquals(BookMetadataPlugin.Status.NOT_FOUND,empty.lookup(input(null,null,MetadataLookupCache.none())).status());
        var client=new OpenLibraryClient(MetadataLookupCache.none(),()->{},url->{throw new AssertionError("unexpected network");});assertThrows(IllegalArgumentException.class,()->client.book("../../1"));
        var cancelled=new OpenLibraryClient(MetadataLookupCache.none(),()->{throw new IllegalStateException("cancelled");},OpenLibrarySourceTest::fixture);assertThrows(IllegalStateException.class,()->cancelled.search("三体",null));
    }
    @Test void missingEditionAuthorsDoNotCopyMultipleWorkContributors(){
        var client=new OpenLibraryClient(MetadataLookupCache.none(),()->{},url->url.contains("/books/")?EDITION.replace("\"authors\":[{\"key\":\"/authors/OL1A\"}],",""):fixture(url));
        assertTrue(client.book("OL1M").authors().isEmpty());
    }
}
