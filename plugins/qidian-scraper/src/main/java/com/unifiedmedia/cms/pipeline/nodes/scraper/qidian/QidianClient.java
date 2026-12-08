package com.unifiedmedia.cms.pipeline.nodes.scraper.qidian;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Public book metadata only. Search and automatic lookup share parsing and host-owned caches. */
final class QidianClient {
    static final String BASE="https://m.qidian.com";
    @FunctionalInterface interface Fetcher { Document fetch(String url,byte[] cookie) throws IOException; }
    record Book(String id,String title,String author,String summary,String cover,List<String> categories,String status) {
        Book {
            if(id==null||!id.matches("[0-9]{1,20}")||title==null||title.isBlank())
                throw new IllegalArgumentException("起点书目缺少有效标识或书名");
            categories=List.copyOf(categories);
        }
        ScrapeCandidate candidate(){return new ScrapeCandidate("qidian",id,title,summary,cover,
                author==null||author.isBlank()?List.of():List.of(author),List.of(),Map.of());}
    }
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final MetadataLookupCache.Codec<List<Book>> CODEC=new MetadataLookupCache.Codec<>() {
        public String encode(List<Book> value)throws Exception{return JSON.writeValueAsString(value);}
        public List<Book> decode(String value)throws Exception{return JSON.readValue(value,new TypeReference<>(){});}
        public boolean cacheable(List<Book> value){return value!=null;}
    };
    private final MetadataLookupCache cache;
    private final Fetcher fetcher;
    private final byte[] cookie;
    private final Runnable cancellation;
    QidianClient(MetadataLookupCache cache,Fetcher fetcher,byte[] cookie,Runnable cancellation){
        this.cache=cookie==null||cookie.length==0?cache:MetadataLookupCache.none();this.fetcher=fetcher;this.cookie=cookie;this.cancellation=cancellation;
    }
    List<Book> search(String title) {
        String query=TitleMatchUtil.cleanSearchQuery(title==null?"":title).strip();
        if(query.isEmpty())return List.of();
        return cache.getOrLoad(new MetadataLookupCache.Lookup("qidian","search","mobile-v1",Map.of("title",query),"起点作品查询"),CODEC,
                ()->uncachedSearch(query));
    }
    List<Book> uncachedSearch(String query) {
        String url=BASE+"/soushu/"+URLEncoder.encode(query,StandardCharsets.UTF_8).replace("+","%20")+".html";
        Document doc=page(url);var books=new LinkedHashMap<String,Book>();
        for(var item:doc.select(".y-list__item a[data-bid]")) {
            var heading=item.selectFirst("h2");
            if(heading==null||heading.text().isBlank())throw invalid();
            var author=item.selectFirst("[class*=searchBookAuthor]");
            var intro=item.selectFirst("[class*=searchBookDesc]");
            var image=item.selectFirst("img[data-src], img[src]");
            String cover=image==null?null:image.absUrl(image.hasAttr("data-src")?"data-src":"src");
            var categories=new ArrayList<String>();String status=null;
            for(var tag:item.select("[class*=tags] p")) {
                String value=tag.text().strip();
                if(Set.of("完本","完结","已完结","连载","连载中").contains(value))status=completion(value);
                else if(!value.isBlank()&&!value.matches("[0-9.]+[万亿]?字"))categories.add(value);
            }
            String id=item.attr("data-bid");
            if(!id.matches("[0-9]{1,20}"))throw invalid();
            books.putIfAbsent(id,new Book(id,heading.text().strip(),author==null?null:author.text().strip(),
                    intro==null?null:intro.text().strip(),cover,categories,status));
        }
        // The observed site returns related books even for unmatched queries. An unknown
        // empty document is not evidence of a successful zero-result search.
        if(books.isEmpty())throw invalid();
        return List.copyOf(books.values());
    }
    Book detail(String id) {
        // External IDs enter here from persisted source references as well as search results.
        if(id==null||!id.matches("[0-9]{1,20}"))throw new IllegalArgumentException("起点作品ID不合法");
        var result=cache.getOrLoad(new MetadataLookupCache.Lookup("qidian","detail","mobile-v1",Map.of("bookId",id),"起点作品详情"),CODEC,()->{
            Document doc=page(BASE+"/book/"+id+"/");var meta=new HashMap<String,String>();
            for(var element:doc.select("meta[property][content]"))meta.put(element.attr("property"),element.attr("content").strip());
            String title=meta.get("og:novel:book_name");
            if(!"novel".equals(meta.get("og:type"))||title==null||title.isBlank())throw invalid();
            var reference=doc.selectFirst("meta[property=og:novel:read_url]");
            if(reference==null||!reference.absUrl("content").replaceAll("/$","").equals(BASE+"/book/"+id))throw invalid();
            var image=doc.selectFirst("meta[property=og:image]");
            String genre=meta.get("og:novel:category");
            return List.of(new Book(id,title,meta.get("og:novel:author"),meta.get("og:description"),image==null?null:image.absUrl("content"),
                    genre==null||genre.isBlank()?List.of():List.of(genre),completion(meta.get("og:novel:status"))));
        });
        if(result.size()!=1||!id.equals(result.get(0).id()))throw invalid();
        return result.get(0);
    }
    private Document page(String url) {
        cancellation.run();
        try {
            Document doc=fetcher.fetch(url,cookie);cancellation.run();
            MetadataSourceAccessGuard.check(doc.outerHtml(),url);return doc;
        }catch(SocketTimeoutException failure){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(InterruptedIOException failure){Thread.currentThread().interrupt();throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);}
        catch(IOException failure){throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    static Document fetch(String url,byte[] cookie)throws IOException {
        var request=Jsoup.connect(url).userAgent("Mozilla/5.0 (compatible; UnifiedMediaCMS-MetadataCheck/1.0)")
                .timeout(15000).maxBodySize(1500000).followRedirects(false).ignoreHttpErrors(true);
        if(cookie!=null&&cookie.length>0)request.header("Cookie",new String(cookie,StandardCharsets.UTF_8));
        var response=request.execute();
        // Qidian sometimes returns a challenge script with HTTP 202, not a metadata page.
        if(response.statusCode()==202)throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        if(response.statusCode()!=200)throw MetadataSourceException.httpStatus(response.statusCode());
        return response.parse();
    }
    private static String completion(String value) {
        if(value==null)return null;
        return switch(value){case "完本","完结","已完结"->"完结";case "连载","连载中"->"连载";default->null;};
    }
    static Map<String,FieldValue> fields(Book book) {
        var fields=new LinkedHashMap<String,FieldValue>();
        fields.put("title",FieldValue.of(book.title(),Confidence.HIGH));
        if(book.author()!=null&&!book.author().isBlank()){
            fields.put("author",FieldValue.of(book.author(),Confidence.HIGH));
            fields.put("creators",FieldValue.of(List.of(Map.of("name",book.author(),"role","AUTHOR")),Confidence.HIGH));
        }
        if(book.summary()!=null&&!book.summary().isBlank())fields.put("summary",FieldValue.of(book.summary(),Confidence.HIGH));
        if(!book.categories().isEmpty())fields.put("categories",FieldValue.of(book.categories(),Confidence.HIGH));
        if(book.status()!=null)fields.put("completionStatus",FieldValue.of(book.status(),Confidence.HIGH));
        fields.put("externalIds",FieldValue.of(List.of(Map.of("source","qidian","identifier",book.id(),"url",BASE+"/book/"+book.id()+"/")),Confidence.HIGH));
        return Map.copyOf(fields);
    }
    private static MetadataSourceException invalid(){return new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);}
}
