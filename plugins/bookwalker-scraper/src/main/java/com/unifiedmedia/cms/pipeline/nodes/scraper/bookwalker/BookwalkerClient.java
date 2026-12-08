package com.unifiedmedia.cms.pipeline.nodes.scraper.bookwalker;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.*;
import com.ibm.icu.text.Transliterator;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Parses only publicly returned catalogue metadata, never viewer files or reading chapters. */
final class BookwalkerClient {
    static final String BASE="https://www.bookwalker.com.tw";
    @FunctionalInterface interface Fetcher { Document fetch(String url,byte[] cookie)throws IOException; }
    record Hit(String id,String title,List<String> authors) {
        Hit { if(id==null||!id.matches("[0-9]{1,12}")||title==null||title.isBlank())throw invalid();authors=List.copyOf(authors); }
    }
    record SearchPage(List<Hit> books,boolean hasMore) { SearchPage{books=List.copyOf(books);} }
    record Book(String id,String title,String summary,String cover,List<String> authors,List<String> translators,
                List<String> illustrators,List<String> categories,List<String> tags,String publisher,Integer pages,
                String paperIsbn,String ebookIsbn,String saleDate,String completion,String series,
                String profileName,String biography,boolean audio) {
        Book {
            if(id==null||!id.matches("[0-9]{1,12}")||title==null||title.isBlank())throw invalid();
            authors=List.copyOf(authors);translators=List.copyOf(translators);illustrators=List.copyOf(illustrators);
            categories=List.copyOf(categories);tags=List.copyOf(tags);
        }
    }
    @JsonIgnoreProperties(ignoreUnknown=true) record Page(String component,Props props) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Props(@JsonProperty("product_id") String id,@JsonProperty("productData") Product product,List<Crumb> breadcrumb) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Crumb(String name,String url) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Person(String name) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Tag(String name) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Intro(String name,String introduction) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Info(String illustrator,String publisher,String pages,
            @JsonProperty("publisher_isbn") String paperIsbn,@JsonProperty("publisher_eisbn") String ebookIsbn,
            @JsonProperty("sell_date_start") String saleDate) {}
    @JsonIgnoreProperties(ignoreUnknown=true) record Product(
            @JsonProperty("product_name") String title,@JsonProperty("product_image") String image,
            List<Person> author,List<Person> translator,@JsonProperty("type_tag") List<Tag> tags,
            @JsonProperty("product_label") List<String> labels,@JsonProperty("product_series_name") String series,
            @JsonProperty("product_detail") Intro intro,@JsonProperty("author_detail") Intro profile,
            @JsonProperty("product_detail_info") Info info,@JsonProperty("is_audio_product") boolean audio) {}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final ThreadLocal<Transliterator> SIMPLIFIED=ThreadLocal.withInitial(()->Transliterator.getInstance("Traditional-Simplified"));
    private static final MetadataLookupCache.Codec<SearchPage> SEARCH_CODEC=new MetadataLookupCache.Codec<>(){
        public String encode(SearchPage value)throws Exception{return JSON.writeValueAsString(value);}
        public SearchPage decode(String value)throws Exception{return JSON.readValue(value,SearchPage.class);}
        public boolean cacheable(SearchPage value){return value!=null;}
    };
    private static final MetadataLookupCache.Codec<Book> DETAIL_CODEC=new MetadataLookupCache.Codec<>(){
        public String encode(Book value)throws Exception{return JSON.writeValueAsString(value);}
        public Book decode(String value)throws Exception{return JSON.readValue(value,Book.class);}
        public boolean cacheable(Book value){return value!=null;}
    };
    private final MetadataLookupCache cache;
    private final Fetcher fetcher;
    private final byte[] cookie;
    private final Runnable cancellation;
    BookwalkerClient(MetadataLookupCache cache,Fetcher fetcher,byte[] cookie,Runnable cancellation){this.cache=cookie==null||cookie.length==0?cache:MetadataLookupCache.none();this.fetcher=fetcher;this.cookie=cookie;this.cancellation=cancellation;}
    SearchPage search(String title) {
        String query=TitleMatchUtil.cleanSearchQuery(title==null?"":title).strip();
        if(query.isEmpty())return new SearchPage(List.of(),false);
        return cache.getOrLoad(new MetadataLookupCache.Lookup("bookwalker","search","catalog-v1",Map.of("title",query),"BOOK☆WALKER书目查询"),SEARCH_CODEC,()->uncachedSearch(query));
    }
    SearchPage uncachedSearch(String query) {
        Document doc=page(BASE+"/search?w="+URLEncoder.encode(query,StandardCharsets.UTF_8)+"&detail=1");
        var hits=new LinkedHashMap<String,Hit>();
        for(var item:doc.select(".bookdesc")) {
            var heading=item.selectFirst(".bookdata h2 a[href]");
            if(heading==null)throw invalid();
            var match=java.util.regex.Pattern.compile("^/product/([0-9]{1,12})/?$").matcher(URI.create(heading.absUrl("href")).getPath());
            if(!match.matches())throw invalid();
            var authors=new ArrayList<String>();
            for(var role:item.select(".writer_data li"))if(role.ownText().replaceAll("[\\s:：]","").equals("作者"))
                for(var name:role.select("span"))if(!name.text().isBlank())authors.add(name.text().strip());
            String id=match.group(1);hits.putIfAbsent(id,new Hit(id,heading.text().strip(),authors));
        }
        if(hits.isEmpty()&&doc.select("h2.text-center.colorbrown").stream().noneMatch(e->e.text().equals("很抱歉，我們沒有找到相關的內容")))throw invalid();
        boolean more=doc.select("a[href]").stream().anyMatch(e->e.absUrl("href").startsWith(BASE+"/search?")&&e.attr("href").matches(".*[?&]page=[2-9][0-9]*.*"));
        return new SearchPage(List.copyOf(hits.values()),more);
    }
    Book detail(String id) {
        if(id==null||!id.matches("[0-9]{1,12}"))throw new IllegalArgumentException("BOOK☆WALKER书目ID不合法");
        return cache.getOrLoad(new MetadataLookupCache.Lookup("bookwalker","detail","catalog-v1",Map.of("bookId",id),"BOOK☆WALKER作品详情"),DETAIL_CODEC,()->{
            Document doc=page(BASE+"/product/"+id);var app=doc.selectFirst("#app[data-page]");
            if(app==null)throw invalid();
            Page data;
            try{data=JSON.readValue(app.attr("data-page"),Page.class);}catch(com.fasterxml.jackson.core.JsonProcessingException failure){throw invalid();}
            if(!"Product/index".equals(data.component())||data.props()==null||!id.equals(data.props().id())||data.props().product()==null)throw invalid();
            var product=data.props().product();var info=product.info();
            if(info==null||product.author()==null||product.author().isEmpty()||data.props().breadcrumb()==null)throw invalid();
            var categories=new ArrayList<String>();
            for(var crumb:data.props().breadcrumb())if(crumb.url()!=null&&crumb.url().startsWith(BASE+"/search?")&&crumb.url().contains("&s=")
                    &&!crumb.url().contains("&series=")&&crumb.name()!=null&&!crumb.name().isBlank())categories.add(crumb.name());
            var tags=product.tags()==null?List.<String>of():product.tags().stream().map(Tag::name).filter(Objects::nonNull).filter(s->!s.isBlank()).distinct().toList();
            var authors=product.author().stream().map(Person::name).filter(Objects::nonNull).filter(s->!s.isBlank()).toList();
            if(authors.isEmpty())throw invalid();
            var translators=product.translator()==null?List.<String>of():product.translator().stream().map(Person::name).filter(Objects::nonNull).filter(s->!s.isBlank()).toList();
            var illustrators=info.illustrator()==null||info.illustrator().isBlank()?List.<String>of():Arrays.stream(info.illustrator().split("、")).map(String::strip).filter(s->!s.isBlank()).toList();
            Integer pages=info.pages()!=null&&info.pages().matches("[0-9]{1,6}")?Integer.valueOf(info.pages()):null;
            String completion=product.labels()!=null&&product.labels().contains("已完結")?"completed":null;
            return new Book(id,product.title(),product.intro()==null?null:plain(product.intro().introduction()),product.image(),authors,translators,illustrators,categories,tags,
                    info.publisher(),pages,BookIsbn.canonical(info.paperIsbn()),BookIsbn.canonical(info.ebookIsbn()),info.saleDate(),completion,product.series(),
                    product.profile()==null?null:product.profile().name(),product.profile()==null?null:plain(product.profile().introduction()),product.audio());
        });
    }
    private Document page(String url) {
        cancellation.run();
        try{var doc=fetcher.fetch(url,cookie);cancellation.run();MetadataSourceAccessGuard.check(doc.outerHtml(),url);return doc;}
        catch(SocketTimeoutException failure){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(InterruptedIOException failure){Thread.currentThread().interrupt();throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);}
        catch(IOException failure){throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);}
    }
    static Document fetch(String url,byte[] cookie)throws IOException {
        // The site's public catalogue responds normally over HTTP/2; the old
        // HttpURLConnection transport received HTTP 202 for the same public URL.
        URI target=URI.create(url);
        try{
            for(int redirects=0;redirects<=3;redirects++) {
                var request=HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(15))
                        .header("User-Agent","Mozilla/5.0 (compatible; UnifiedMediaCMS-MetadataCheck/1.0)").GET();
                if(cookie!=null&&cookie.length>0)request.header("Cookie",new String(cookie,StandardCharsets.UTF_8));
                var response=HTTP.send(request.build(),ignored->new BoundedBody());
                if(Set.of(301,302,303,307,308).contains(response.statusCode())) {
                    if(redirects==3)throw invalid();
                    target=catalogueRedirect(target,response.headers().firstValue("Location").orElse(null));
                    continue;
                }
                if(response.statusCode()==202)throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
                if(response.statusCode()!=200)throw MetadataSourceException.httpStatus(response.statusCode());
                return Jsoup.parse(new String(response.body(),StandardCharsets.UTF_8),target.toString());
            }
            throw invalid();
        }catch(HttpTimeoutException failure){throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);}
        catch(InterruptedException failure){Thread.currentThread().interrupt();throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);}
    }
    static URI catalogueRedirect(URI current,String location) {
        if(location==null||location.isBlank())throw invalid();
        URI target;
        try{target=current.resolve(location.startsWith("?")?current.getRawPath()+location:location);}catch(IllegalArgumentException failure){throw invalid();}
        if(!"https".equalsIgnoreCase(target.getScheme())||!"www.bookwalker.com.tw".equalsIgnoreCase(target.getHost())
                ||target.getUserInfo()!=null||(target.getPort()!=-1&&target.getPort()!=443))throw invalid();
        return target;
    }
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> done=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody(){return done;}
        public void onSubscribe(Flow.Subscription value){subscription=value;value.request(Long.MAX_VALUE);}
        public void onNext(List<ByteBuffer> buffers){
            for(var buffer:buffers){
                if(bytes.size()+buffer.remaining()>2200000){subscription.cancel();done.completeExceptionally(new IOException("Book metadata response too large"));return;}
                byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
            }
        }
        public void onError(Throwable failure){done.completeExceptionally(failure);}
        public void onComplete(){done.complete(bytes.toByteArray());}
    }
    static String plain(String value){return value==null?null:Jsoup.parseBodyFragment(value.replaceAll("(?i)<br\\s*/?>","\n")).wholeText().strip();}
    static String key(String value){return SIMPLIFIED.get().transliterate(Normalizer.normalize(value==null?"":value,Normalizer.Form.NFKC)).replaceAll("[\\s\\p{Z}]+","").toLowerCase(Locale.ROOT);}
    static String workTitle(String value) {
        String title=key(value).replaceAll("[（(]限制级[）)]$","")
                .replaceAll("(?:【上下】|\\[上下\\])?套书不分售$","")
                .replaceFirst("^[a-z][a-z0-9 .'-]*(?=\\p{IsHan})","");
        return TitleMatchUtil.normalizeForMatch(title);
    }
    static MetadataSourceException invalid(){return new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE);}
}
