package com.unifiedmedia.cms.booksources;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;

/** Shared typed publication data and bounded transport; site parsing stays in each source plugin. */
public abstract class PublicationClient {
    public record Edition(String isbn,String publisher,String date,Integer pages,String language,String price,Map<String,String> notes) {
        public Edition { notes=Map.copyOf(notes); }
        public static Edition empty(){return new Edition(null,null,null,null,null,null,Map.of());}
        public Map<String,Object> fields(){
            var fields=new LinkedHashMap<String,Object>();
            if(isbn!=null)fields.put("isbn",isbn);if(publisher!=null&&!publisher.isBlank())fields.put("publisher",publisher);
            if(date!=null)fields.put("publishedDate",date);if(pages!=null)fields.put("pages",pages);
            if(language!=null)fields.put("language",language);if(price!=null&&!price.isBlank())fields.put("price",price);
            fields.putAll(notes);return Map.copyOf(fields);
        }
    }
    public record Book(String id,String title,String url,List<String> authors,List<String> translators,String summary,String cover,
                       Edition edition,List<String> categories,List<String> tags) {
        public Book {if(id==null||id.isBlank()||title==null||title.isBlank()||url==null)throw PublicNovelClient.invalid();
            authors=List.copyOf(authors);translators=List.copyOf(translators);categories=List.copyOf(categories);tags=List.copyOf(tags);}
        public com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate candidate(String source){return new com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate(source,id,title,summary,cover,authors,tags,Map.of());}
    }
    public record Page(List<Book> books,boolean more){public Page{books=List.copyOf(books);}}
    public interface Factory {PublicationClient create(MetadataLookupCache cache,Runnable cancellation);}
    @FunctionalInterface public interface Fetcher {String fetch(String url,String body)throws IOException;}
    protected final String source;
    private final MetadataLookupCache cache;private final Runnable cancellation;private final Fetcher fetcher;
    protected PublicationClient(String source,MetadataLookupCache cache,Runnable cancellation,Fetcher fetcher){this.source=source;this.cache=cache;this.cancellation=cancellation;this.fetcher=fetcher;}
    public final Page search(String title,String author,String isbn){
        String name=title==null?"":TitleMatchUtil.cleanSearchQuery(title).strip(),writer=author==null?"":author.strip();
        if(name.isBlank()&&writer.isBlank()&&isbn==null)return new Page(List.of(),false);
        return cached("search",Map.of("title",name,"author",writer,"isbn",isbn==null?"":isbn),Page.class,()->searchPage(name,writer,isbn));
    }
    public final Book detail(String id){return cached("detail",Map.of("bookId",id),Book.class,()->detailPage(id));}
    protected String cacheContract(){return "publication-v1";}
    protected abstract Page searchPage(String title,String author,String isbn);
    protected abstract Book detailPage(String id);
    private <T>T cached(String kind,Map<String,String> query,Class<T> type,java.util.function.Supplier<T> loader){
        cancellation.run();
        return cache.getOrLoad(new MetadataLookupCache.Lookup(source,kind,cacheContract(),query,"出版书目"),new MetadataLookupCache.Codec<T>(){
            public String encode(T value)throws Exception{return PublicNovelClient.JSON.writeValueAsString(value);}
            public T decode(String value)throws Exception{return PublicNovelClient.JSON.readValue(value,type);}
            public boolean cacheable(T value){return value!=null;}
        },loader);
    }
    protected final String page(String url,String body){
        cancellation.run();
        try{String value=fetcher.fetch(url,body);cancellation.run();MetadataSourceAccessGuard.check(value,url);return value;}
        catch(SocketTimeoutException error){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(InterruptedIOException error){Thread.currentThread().interrupt();throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);}
        catch(IOException error){throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    protected final JsonNode json(String url,String body){return parseJson(page(url,body));}
    protected static JsonNode parseJson(String value){try{var parsed=PublicNovelClient.JSON.readTree(value);if(parsed==null)throw PublicNovelClient.invalid();return parsed;}catch(IOException failure){throw PublicNovelClient.invalid();}}
    public static String fetch(String url,String body)throws IOException{
        var request=Jsoup.connect(url).userAgent("Mozilla/5.0 (compatible; UnifiedMediaCMS-MetadataCheck/1.0)").timeout(15000).maxBodySize(1500000).followRedirects(false).ignoreContentType(true).ignoreHttpErrors(true);
        if(body!=null)request.requestBody(body).header("Content-Type","application/json").method(org.jsoup.Connection.Method.POST);
        var response=request.execute();
        if(response.statusCode()==202)throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        if(response.statusCode()!=200)throw MetadataSourceException.httpStatus(response.statusCode());
        return response.body();
    }
    public static List<String> strings(JsonNode node){
        if(node.isMissingNode()||node.isNull())return List.of();if(node.isTextual())return node.asText().isBlank()?List.of():List.of(node.asText().strip());
        if(!node.isArray())throw PublicNovelClient.invalid();var result=new ArrayList<String>();
        for(var value:node){if(!value.isTextual())throw PublicNovelClient.invalid();if(!value.asText().isBlank())result.add(value.asText().strip());}return result.stream().distinct().toList();
    }
    public static String first(JsonNode node,String key){return strings(node.path(key)).stream().findFirst().orElse(null);}
    public static String date(String raw){
        if(raw==null)return null;var match=java.util.regex.Pattern.compile("^([12][0-9]{3})(?:[-年]([0-9]{1,2})(?:[-月]([0-9]{1,2})日?|月)?)?(?:[ T]00:00:00)?$").matcher(raw.strip());if(!match.matches())return null;
        int year=Integer.parseInt(match.group(1));if(match.group(2)==null)return match.group(1);int month=Integer.parseInt(match.group(2));if(month<1||month>12)return null;
        if(match.group(3)==null)return "%04d-%02d".formatted(year,month);int day=Integer.parseInt(match.group(3));return java.time.YearMonth.of(year,month).isValidDay(day)?java.time.LocalDate.of(year,month,day).toString():null;
    }
}
