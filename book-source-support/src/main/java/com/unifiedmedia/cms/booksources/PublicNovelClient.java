package com.unifiedmedia.cms.booksources;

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

/** Shared transport and cache boundary for independent public novel-source plugins. */
public abstract class PublicNovelClient {
    @FunctionalInterface public interface Fetcher { String fetch(String url) throws IOException; }
    @FunctionalInterface public interface Factory { PublicNovelClient create(MetadataLookupCache cache, Runnable cancellation); }
    public record Book(String id, String title, String author, String summary, String cover,
                       List<String> categories, List<String> tags, String status, String url) {
        public Book {
            if (id == null || !id.matches("[0-9]{1,20}") || title == null || title.isBlank()
                    || author == null || author.isBlank() || url == null)
                throw invalid();
            categories = List.copyOf(categories); tags = List.copyOf(tags);
        }
        public ScrapeCandidate candidate(String source) {
            return new ScrapeCandidate(source, id, title, summary, cover, List.of(author), tags, Map.of());
        }
    }
    public record Page(List<Book> books, boolean hasMore) {
        public Page { books = List.copyOf(books); }
    }
    public static final ObjectMapper JSON = new ObjectMapper();
    private static final MetadataLookupCache.Codec<Page> PAGE_CODEC = new MetadataLookupCache.Codec<>() {
        public String encode(Page value) throws Exception { return JSON.writeValueAsString(value); }
        public Page decode(String value) throws Exception { return JSON.readValue(value, Page.class); }
        public boolean cacheable(Page value) { return value != null; }
    };
    private static final MetadataLookupCache.Codec<Book> BOOK_CODEC = new MetadataLookupCache.Codec<>() {
        public String encode(Book value) throws Exception { return JSON.writeValueAsString(value); }
        public Book decode(String value) throws Exception { return JSON.readValue(value, Book.class); }
        public boolean cacheable(Book value) { return value != null; }
    };
    public final String source;
    private final MetadataLookupCache cache;
    private final Runnable cancellation;
    private final Fetcher fetcher;
    protected PublicNovelClient(String source, MetadataLookupCache cache, Runnable cancellation, Fetcher fetcher) {
        this.source = source; this.cache = cache; this.cancellation = cancellation; this.fetcher = fetcher;
    }
    public final Page search(String title) {
        String query = TitleMatchUtil.cleanSearchQuery(title == null ? "" : title).strip();
        cancellation.run();
        if (query.isEmpty()) return new Page(List.of(), false);
        return cache.getOrLoad(new MetadataLookupCache.Lookup(source, "search", cacheContract(),
                Map.of("title", query), "网文书目查询"), PAGE_CODEC, () -> searchPage(query));
    }
    public final Book detail(String id) {
        if (id == null || !id.matches("[0-9]{1,20}")) throw new IllegalArgumentException("作品标识无效");
        cancellation.run();
        Book book = cache.getOrLoad(new MetadataLookupCache.Lookup(source, "detail", cacheContract(),
                Map.of("bookId", id), "网文作品详情"), BOOK_CODEC, () -> detailPage(id));
        if (!id.equals(book.id())) throw invalid();
        return book;
    }
    protected abstract Page searchPage(String query);
    protected abstract Book detailPage(String id);
    protected String cacheContract() { return "public-v1"; }
    protected final String page(String url) {
        cancellation.run();
        try {
            String text = fetcher.fetch(url);
            cancellation.run();
            MetadataSourceAccessGuard.check(text, url);
            return text;
        } catch (SocketTimeoutException error) { throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT); }
        catch (InterruptedIOException error) {
            Thread.currentThread().interrupt(); throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);
        } catch (IOException error) { throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED); }
    }
    public static String fetch(String url) throws IOException {
        var response = Jsoup.connect(url).userAgent("Mozilla/5.0 (compatible; UnifiedMediaCMS-MetadataCheck/1.0)")
                .timeout(15000).maxBodySize(1500000).followRedirects(false).ignoreContentType(true).ignoreHttpErrors(true).execute();
        if (response.statusCode() == 202) throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        if (response.statusCode() != 200) throw MetadataSourceException.httpStatus(response.statusCode());
        return response.body();
    }
    public static String query(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    public static String plain(String html) {
        return html == null ? null : Jsoup.parse(html.replaceAll("(?i)<br\\s*/?>|</p>", "\n")).wholeText().strip();
    }
    public static String text(Document doc, String selector) {
        var element = doc.selectFirst(selector); return element == null ? null : element.text().strip();
    }
    public static String status(String text) {
        if (text == null) return null;
        return switch (text.strip()) {
            case "完结", "已完结", "完本", "完本小说", "已完本" -> "完结";
            case "连载", "连载中", "连载小说" -> "连载";
            default -> null;
        };
    }
    public static MetadataSourceException invalid() { return new MetadataSourceException(MetadataSourceException.Reason.INVALID_RESPONSE); }
    public static Map<String, FieldValue> fields(String source, Book book) {
        var fields = new LinkedHashMap<String, FieldValue>();
        fields.put("title", FieldValue.of(book.title(), Confidence.HIGH));
        fields.put("author", FieldValue.of(book.author(), Confidence.HIGH));
        fields.put("creators", FieldValue.of(List.of(Map.of("name", book.author(), "role", "AUTHOR")), Confidence.HIGH));
        if (book.summary() != null && !book.summary().isBlank()) fields.put("summary", FieldValue.of(book.summary(), Confidence.HIGH));
        if (!book.categories().isEmpty()) fields.put("categories", FieldValue.of(book.categories(), Confidence.HIGH));
        if (!book.tags().isEmpty()) fields.put("tags", FieldValue.of(book.tags(), Confidence.HIGH));
        if (book.status() != null) fields.put("completionStatus", FieldValue.of(book.status(), Confidence.HIGH));
        fields.put("externalIds", FieldValue.of(List.of(Map.of("source", source, "identifier", book.id(), "url", book.url())), Confidence.HIGH));
        return Map.copyOf(fields);
    }
}
