package com.unifiedmedia.cms.pipeline.nodes.scraper.zongheng;
import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ZonghengLiveTest {
 @Test @EnabledIfSystemProperty(named="novel.sources.live",matches="true")
 void officialSearchDetailAndCacheThenManualSearch() {
  var records=new HashMap<MetadataLookupCache.Lookup,String>();var requests=new java.util.concurrent.atomic.AtomicInteger();
  MetadataLookupCache cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup lookup,Codec<T> codec,java.util.function.Supplier<T> loader){
   try{if(records.containsKey(lookup))return codec.decode(records.get(lookup));T value=loader.get();if(codec.cacheable(value))records.put(lookup,codec.encode(value));return value;}catch(RuntimeException e){throw e;}catch(Exception e){throw new AssertionError(e);}
  }};
  PublicNovelClient.Fetcher fetcher=url->{requests.incrementAndGet();return PublicNovelClient.fetch(url);};
  var source=new ZonghengMetadataPlugin(fetcher);
  var input=new BookMetadataPlugin.Input("剑来","烽火戏诸侯",null,null,cache,()->null,()->{});
  var result=source.lookup(input);assertEquals(BookMetadataPlugin.Status.FOUND,result.status());
  assertEquals("烽火戏诸侯",result.fields().get("author").value());assertTrue(result.complete());assertNotNull(result.coverUrl());
  int initial=requests.get();source.lookup(input);assertEquals(initial,requests.get());
  var manual=new ZonghengSearchProvider(fetcher);manual.setMetadataLookupCache(cache);var query=new ScraperSearchRequest();query.setTitle("剑来");query.setAuthor("烽火戏诸侯");
  var matches=manual.search(query);assertFalse(matches.isEmpty());
  int afterManual=requests.get();manual.search(query);assertEquals(afterManual,requests.get());
  assertTrue(result.fields().get("summary").value().toString().length()>30);
  System.out.println("NOVEL_SOURCE_OK zongheng summary="+result.fields().get("summary").value().toString().length()+" calls="+initial+" cached="+records.size());
 }
}
