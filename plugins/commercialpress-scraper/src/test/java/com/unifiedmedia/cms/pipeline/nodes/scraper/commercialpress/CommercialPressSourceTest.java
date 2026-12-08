package com.unifiedmedia.cms.pipeline.nodes.scraper.commercialpress;
import com.unifiedmedia.cms.booksources.*;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CommercialPressSourceTest {
 private static String read(String name)throws java.io.IOException{try(var stream=CommercialPressSourceTest.class.getResourceAsStream("/"+name)){return new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}}
 private static String fixture(String url,String body)throws java.io.IOException{return url.contains("search.dhtml")?read("search.html"):read("detail.html");}
 private static BookMetadataPlugin.Input input(String isbn,String id,MetadataLookupCache cache){return new BookMetadataPlugin.Input("从一到无穷大","乔治·伽莫夫",isbn,id,cache,()->{throw new AssertionError("anonymous source must not borrow credentials");},()->{});}
 @Test void versionFactsAndCreatorRolesStaySeparate(){
  var source=new CommercialPressMetadataPlugin(CommercialPressSourceTest::fixture);var result=source.lookup(input("9787100165709","85e74154-7",MetadataLookupCache.none()));
  assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertEquals("9787100165709",result.fields().get("isbn").value());assertEquals("商务印书馆",result.fields().get("publisher").value());
  assertTrue(result.fields().get("creators").value().toString().contains("TRANSLATOR"));
  var mismatch=source.lookup(input("9780140328721","85e74154-7",MetadataLookupCache.none()));assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION,mismatch.status());assertTrue(mismatch.fields().isEmpty());
 }
 @Test void workLookupDoesNotBindUnverifiedEditionAndCacheIsShared(){
  var stored=new HashMap<MetadataLookupCache.Lookup,String>();var reads=new java.util.concurrent.atomic.AtomicInteger();
  MetadataLookupCache cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup key,Codec<T> codec,java.util.function.Supplier<T> loader){try{if(stored.containsKey(key))return codec.decode(stored.get(key));T value=loader.get();stored.put(key,codec.encode(value));return value;}catch(Exception failure){throw new AssertionError(failure);}}};
  PublicationClient.Fetcher fetch=(url,body)->{reads.incrementAndGet();return fixture(url,body);};
  var result=new CommercialPressMetadataPlugin(fetch).lookup(input(null,null,cache));assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertFalse(result.fields().containsKey("isbn"));assertFalse(result.fields().containsKey("publisher"));assertFalse(result.fields().containsKey("externalIds"));
  int before=reads.get();var provider=new CommercialPressSearchProvider(fetch);provider.setMetadataLookupCache(cache);var matches=provider.search(ScraperSearchRequest.builder().title("从一到无穷大").author("乔治·伽莫夫").build());assertEquals(1,matches.size());assertEquals(before,reads.get());
  assertEquals("9787100165709",matches.get(0).getExtraData().get("isbn"));
 }
 @Test void unknownResponsesAndInvalidIdsDoNotMasqueradeAsEmptyBooks(){
  var client=new CommercialPressClient(MetadataLookupCache.none(),()->{},(url,body)->"{}");assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,()->client.search("从一到无穷大",null,null));
  assertThrows(IllegalArgumentException.class,()->client.detail("../../outside"));
 }
 @Test @EnabledIfSystemProperty(named="publication.sources.live",matches="true") void livePublicationSearchAndExactVersion(){
  var client=new CommercialPressClient(MetadataLookupCache.none(),()->{},PublicationClient::fetch);var page=client.search("从一到无穷大",null,null);assertFalse(page.books().isEmpty());
  var book=client.detail("85e74154-7");assertEquals("9787100165709",book.edition().isbn());assertEquals("商务印书馆",book.edition().publisher());assertFalse(book.authors().isEmpty());assertFalse(book.translators().isEmpty());
  var automatic=new CommercialPressMetadataPlugin().lookup(input("9787100165709","85e74154-7",MetadataLookupCache.none()));assertEquals(BookMetadataPlugin.Status.FOUND,automatic.status());assertEquals("9787100165709",automatic.fields().get("isbn").value());
  System.out.println("PUBLICATION_SOURCE commercialpress "+book.title()+" "+book.edition().isbn()+" "+book.edition().publisher()+" "+book.edition().pages());
 }
}
