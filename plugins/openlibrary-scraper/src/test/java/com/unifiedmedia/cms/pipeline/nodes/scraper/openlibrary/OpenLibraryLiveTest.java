package com.unifiedmedia.cms.pipeline.nodes.scraper.openlibrary;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class OpenLibraryLiveTest {
    @Test @EnabledIfSystemProperty(named="publication.sources.live",matches="true")
    void chineseAndEnglishIsbnQueriesResolveSpecificEditionsAndReuseCache(){
        var values=new HashMap<MetadataLookupCache.Lookup,String>();
        MetadataLookupCache cache=new MetadataLookupCache(){public <T>T getOrLoad(Lookup key,Codec<T> codec,java.util.function.Supplier<T> loader){try{
            if(values.containsKey(key))return codec.decode(values.get(key));T value=loader.get();values.put(key,codec.encode(value));return value;
        }catch(RuntimeException failure){throw failure;}catch(Exception failure){throw new AssertionError(failure);}}};
        var reads=new AtomicInteger();var source=new OpenLibraryMetadataPlugin(url->{reads.incrementAndGet();return OpenLibraryClient.fetch(url);});
        for(String isbn:List.of("9787229100605","9780140328721")){
            var input=new BookMetadataPlugin.Input(null,null,isbn,null,cache,()->{throw new AssertionError("public source must not request credentials");},()->{});
            var result=source.lookup(input);assertEquals(BookMetadataPlugin.Status.FOUND,result.status());assertEquals(isbn,result.fields().get("isbn").value());
            assertNotNull(result.fields().get("publisher"));assertNotNull(result.fields().get("author"));int calls=reads.get();source.lookup(input);assertEquals(calls,reads.get());
            System.out.println("PUBLICATION_LIVE_OK "+isbn+" "+result.fields().get("title").value()+" publisher="+result.fields().get("publisher").value());
        }
    }
}
