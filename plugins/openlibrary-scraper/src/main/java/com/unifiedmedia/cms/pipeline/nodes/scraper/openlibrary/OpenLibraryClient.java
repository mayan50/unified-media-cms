package com.unifiedmedia.cms.pipeline.nodes.scraper.openlibrary;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.core.BookIsbn;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.io.*;
import java.util.*;
import java.util.function.Supplier;

final class OpenLibraryClient {
    static final String BASE="https://openlibrary.org";
    record Person(String id,String name,List<String> aliases,String biography) {}
    record Hit(String editionId,String title,List<String> authorHints,int editionCount) {}
    record Page(List<Hit> hits,boolean more) {}
    record Book(String id,String workId,String title,List<Person> authors,List<String> translators,String summary,
                String cover,String publisher,String publicationDate,Integer pages,List<String> isbns,String language,List<String> subjects) {
        List<String> authorHints(){return authors.stream().flatMap(person->java.util.stream.Stream.concat(java.util.stream.Stream.of(person.name()),person.aliases().stream())).distinct().toList();}
    }
    private final MetadataLookupCache cache;
    private final Runnable cancellation;
    private final PublicNovelClient.Fetcher fetcher;
    private static long lastRequestNanos;
    OpenLibraryClient(MetadataLookupCache cache,Runnable cancellation,PublicNovelClient.Fetcher fetcher){this.cache=cache;this.cancellation=cancellation;this.fetcher=fetcher;}
    // Anonymous public clients are limited to one request per second. Cache hits do not call this boundary.
    static synchronized String fetch(String url)throws IOException {
        long remaining=1_100_000_000L-(System.nanoTime()-lastRequestNanos);
        if(remaining>0)try{Thread.sleep((remaining+999_999)/1_000_000);}catch(InterruptedException error){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        lastRequestNanos=System.nanoTime();return PublicNovelClient.fetch(url);
    }
    Page search(String title,String author){
        String text=title==null?"":title.strip(),name=author==null?"":author.strip();
        if(text.isBlank()&&name.isBlank())return new Page(List.of(),false);
        return cached("search",Map.of("title",text,"author",name),Page.class,()->{
            String isbn=BookIsbn.canonical(text);
            String url=BASE+"/search.json?limit=10&lang=zh&fields=key,title,author_name,editions";
            if(!text.isBlank())url+=(isbn==null?"&title=":"&isbn=")+PublicNovelClient.query(isbn==null?text:isbn);
            if(!name.isBlank())url+="&author="+PublicNovelClient.query(name);
            var root=json(url);
            if(!root.path("docs").isArray()||!root.path("numFound").canConvertToInt())throw invalid();
            var hits=new ArrayList<Hit>();
            for(var work:root.path("docs")){
                var editions=work.path("editions");
                if(!editions.path("docs").isArray())throw invalid();
                for(var edition:editions.path("docs")){
                    String id=id(edition.path("key"),"books","M"),bookTitle=edition.path("title").asText();
                    if(bookTitle.isBlank())throw invalid();
                    hits.add(new Hit(id,bookTitle,strings(work.path("author_name")),editions.path("numFound").asInt(1)));
                }
            }
            return new Page(List.copyOf(hits),root.path("numFound").asInt()>root.path("docs").size());
        });
    }
    Book book(String editionId){
        if(editionId==null||!editionId.matches("OL[0-9]{1,12}M"))throw new IllegalArgumentException("出版版本标识无效");
        return cached("detail",Map.of("edition",editionId),Book.class,()->{
            var edition=json(BASE+"/books/"+editionId+".json");
            if(!editionId.equals(id(edition.path("key"),"books","M")))throw invalid();
            JsonNode work=PublicNovelClient.JSON.createObjectNode();String workId=null;
            if(edition.path("works").isArray()&&!edition.path("works").isEmpty()){
                workId=id(edition.path("works").get(0).path("key"),"works","W");
                final String selectedWork=workId;
                // Only a typed description and subject list are retained, never the supplier's full JSON document.
                work=json(BASE+"/works/"+selectedWork+".json");
                if(!selectedWork.equals(id(work.path("key"),"works","W")))throw invalid();
            }
            var authors=new ArrayList<Person>();
            if(edition.path("authors").isArray()){
                for(var entry:edition.path("authors"))authors.add(person(id(entry.path("key"),"authors","A")));
            }else if(work.path("authors").isArray()&&work.path("authors").size()==1){
                // Work-level author aggregates can also include translators and illustrators. Never copy all of them.
                authors.add(person(id(work.path("authors").get(0).path("author").path("key"),"authors","A")));
            }
            var translators=new ArrayList<String>();
            for(var entry:edition.path("contributions")){
                String role=entry.path("role").asText(),name=entry.path("name").asText();
                if(!name.isBlank()&&Set.of("translator","translation","译者","翻譯").contains(role.toLowerCase(Locale.ROOT)))translators.add(name);
            }
            for(var entry:edition.path("contributors")){
                String role=entry.path("role").asText(),name=entry.path("name").asText();
                if(!name.isBlank()&&Set.of("translator","translation","译者","翻譯").contains(role.toLowerCase(Locale.ROOT)))translators.add(name);
            }
            var isbns=new LinkedHashSet<String>();
            for(String key:List.of("isbn_13","isbn_10"))for(String raw:strings(edition.path(key))){String isbn=BookIsbn.canonical(raw);if(isbn!=null)isbns.add(isbn);}
            String title=edition.path("title").asText();if(title.isBlank())throw invalid();
            String summary=text(edition.path("description"));if(summary==null)summary=text(work.path("description"));
            String language=null;
            if(edition.path("languages").isArray()&&!edition.path("languages").isEmpty()){
                language=edition.path("languages").get(0).path("key").asText().replace("/languages/","");
                language=Map.of("chi","zh","zho","zh","eng","en").getOrDefault(language,language);
            }
            Integer pages=edition.path("number_of_pages").canConvertToInt()&&edition.path("number_of_pages").asInt()>0?edition.path("number_of_pages").asInt():null;
            String cover=null;
            for(var entry:edition.path("covers"))if(entry.canConvertToLong()&&entry.asLong()>0){cover="https://covers.openlibrary.org/b/id/"+entry.asLong()+"-L.jpg?default=false";break;}
            return new Book(editionId,workId,title,List.copyOf(authors),List.copyOf(translators),summary,cover,
                    String.join("、",strings(edition.path("publishers"))),edition.path("publish_date").asText(null),pages,List.copyOf(isbns),language,
                    strings(work.path("subjects")).stream().limit(12).toList());
        });
    }
    private Person person(String authorId){return cached("detail",Map.of("author",authorId),Person.class,()->{
        var root=json(BASE+"/authors/"+authorId+".json");
        if(!authorId.equals(id(root.path("key"),"authors","A"))||root.path("name").asText().isBlank())throw invalid();
        return new Person(authorId,root.path("name").asText(),strings(root.path("alternate_names")),text(root.path("bio")));
    });}
    private <T>T cached(String kind,Map<String,String> query,Class<T> type,Supplier<T> loader){
        cancellation.run();
        return cache.getOrLoad(new MetadataLookupCache.Lookup("openlibrary",kind,"publication-v1",query,
                kind.equals("search")?query.toString():"Open Library "+query.values().iterator().next()),new MetadataLookupCache.Codec<>(){
            public String encode(T value)throws Exception{return PublicNovelClient.JSON.writeValueAsString(value);}
            public T decode(String value)throws Exception{return PublicNovelClient.JSON.readValue(value,type);}
            public boolean cacheable(T value){return value!=null;}
        },loader);
    }
    private JsonNode json(String url){
        cancellation.run();
        try{String body=fetcher.fetch(url);cancellation.run();MetadataSourceAccessGuard.check(body,url);var value=PublicNovelClient.JSON.readTree(body);if(value==null||!value.isObject())throw invalid();return value;}
        catch(java.net.SocketTimeoutException error){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(InterruptedIOException error){Thread.currentThread().interrupt();throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);}
        catch(com.fasterxml.jackson.core.JsonProcessingException error){throw invalid();}
        catch(IOException error){throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    private static String id(JsonNode node,String collection,String suffix){
        String key=node.asText();if(!key.matches("/"+collection+"/OL[0-9]{1,12}"+suffix))throw invalid();return key.substring(key.lastIndexOf('/')+1);
    }
    private static List<String> strings(JsonNode node){var values=new ArrayList<String>();if(node.isArray())for(var item:node)if(item.isTextual()&&!item.asText().isBlank())values.add(item.asText().strip());return List.copyOf(values);}
    private static String text(JsonNode node){String value=node.isTextual()?node.asText():node.path("value").asText(null);return value==null||value.isBlank()?null:PublicNovelClient.plain(value);}
    private static MetadataSourceException invalid(){return new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);}
}
