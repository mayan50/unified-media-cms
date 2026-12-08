package com.unifiedmedia.cms.booksources.googlebooks;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import com.unifiedmedia.cms.pipeline.core.BookIsbn;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.SearchFieldDef;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataCacheAware;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.pipeline.spi.WebSearchHttp;
import org.pf4j.Extension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.unifiedmedia.cms.booksources.googlebooks.GoogleBooksClient.API_KEY;
import static com.unifiedmedia.cms.booksources.googlebooks.GoogleBooksClient.SOURCE;

@Extension
public final class GoogleBooksSource implements BookMetadataPlugin, ScraperSearchProvider, MetadataCacheAware {
    private static final String CONFIGURATION_ID = "GoogleBooksMetadataSource";
    private static final String NAME = "Google Books";
    private static final Result NOT_FOUND = new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);

    private final WebSearchHttp.Transport transport;
    private volatile MetadataLookupCache manualCache = MetadataLookupCache.none();

    public GoogleBooksSource() {
        this(GoogleBooksClient::fetch);
    }

    GoogleBooksSource(WebSearchHttp.Transport transport) {
        this.transport = transport;
    }

    @Override public String sourceId() { return SOURCE; }
    @Override public String getSource() { return SOURCE; }
    @Override public String getLabel() { return NAME; }
    @Override public String getConfigurationNodeTypeId() { return CONFIGURATION_ID; }
    @Override public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }

    @Override
    public Declaration declaration() {
        var schema = new PluginConfigurationSpec(
                List.of(ConfigFieldDef.secret(API_KEY, "API Key"), ConfigFieldDef.sourcePriority()), Set.of(API_KEY));
        return new Declaration(CONFIGURATION_ID, NAME, true, schema, Set.of(), "bibliography", false);
    }

    @Override
    public List<SearchFieldDef> getSearchFields() {
        return List.of(
                new SearchFieldDef("title", "书名或 ISBN", SearchFieldDef.FieldType.TEXT, false, "按书名或 ISBN 查询"),
                new SearchFieldDef("author", "作者", SearchFieldDef.FieldType.TEXT, false, "作者名"));
    }

    @Override
    public void setMetadataLookupCache(MetadataLookupCache cache) {
        manualCache = cache;
    }

    @Override
    public Result lookup(Input input) {
        try (var configuration = input.configuration().get()) {
            return lookupConfigured(input, configuration);
        }
    }

    @Override
    public Result lookupConfigured(Input input, PluginCallConfiguration configuration) {
        var client = client(configuration, input.cache(), input.cancellationCheckpoint());
        String isbn = BookIsbn.canonical(input.isbn());
        if (input.isbn() != null && !input.isbn().isBlank() && isbn == null) throw new IllegalArgumentException("ISBN 校验失败");

        if (input.externalId() != null && !input.externalId().isBlank()) {
            var book = client.detail(input.externalId().strip());
            if (isbn != null && !book.isbns().contains(isbn)) {
                return selection(input, List.of(book), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED);
            }
            return found(book, true, isbn);
        }

        var page = client.search(input.title(), input.author(), isbn);
        if (isbn != null) {
            var matches = page.books().stream().filter(book -> book.isbns().contains(isbn)).toList();
            if (matches.isEmpty()) return NOT_FOUND;
            if (matches.size() > 1 || page.more()) {
                return selection(input, matches, TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS);
            }
            return found(matches.get(0), true, isbn);
        }

        var candidates = page.books().stream().map(GoogleBooksSource::candidate).toList();
        var match = TitleMatchUtil.match(input.title(), input.author(), candidates);
        if (match.reason() == TitleMatchUtil.MatchReason.NO_TITLE_MATCH) return NOT_FOUND;
        if (match.candidate() == null) return selection(input, page.books(), match.reason());
        if (page.more() && match.reason() == TitleMatchUtil.MatchReason.UNIQUE_TITLE) {
            return selection(input, page.books(), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES);
        }
        var book = page.books().stream().filter(item -> item.id().equals(match.candidate().externalId())).findFirst().orElseThrow();
        return found(book, false, null);
    }

    @Override
    public List<ScraperSearchResult> search(ScraperSearchRequest request) {
        throw new MetadataSourceException(MetadataSourceException.Reason.AUTHENTICATION);
    }

    @Override
    public List<ScraperSearchResult> searchConfigured(ScraperSearchRequest request, PluginCallConfiguration configuration) {
        var client = client(configuration, manualCache, GoogleBooksSource::checkInterrupted);
        String identifier = request.getExternalId();
        if (identifier != null && !identifier.isBlank() && BookIsbn.canonical(identifier) == null) {
            return List.of(searchResult(client.detail(identifier.strip()), null));
        }
        String title = request.getTitle() == null ? request.getQuery() : request.getTitle();
        String isbn = BookIsbn.canonical(identifier == null || identifier.isBlank() ? title : identifier);
        var page = client.search(title, request.getAuthor(), isbn);
        return page.books().stream().filter(book -> isbn == null || book.isbns().contains(isbn)).map(book -> {
            var result = searchResult(book, isbn);
            if (page.more()) result.setWarnings(List.of("仅显示 Google Books 搜索首页，可用 ISBN 缩小范围"));
            return result;
        }).toList();
    }

    @Override
    public void checkConfiguredConnectivity(PluginCallConfiguration configuration) {
        client(configuration, MetadataLookupCache.none(), GoogleBooksSource::checkInterrupted).search(null, null, "9780140328721");
    }

    private GoogleBooksClient client(PluginCallConfiguration configuration, MetadataLookupCache cache, Runnable checkpoint) {
        return new GoogleBooksClient(transport, cache, configuration.secret(API_KEY), checkpoint);
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);
    }

    private static ScraperSearchResult searchResult(GoogleBooksClient.Book book, String matchedIsbn) {
        var draft = new AssetDraft();
        draft.setTitle(book.title());
        draft.setSummary(book.summary());
        draft.setCoverUrl(book.cover());
        book.authors().forEach(name -> draft.addCreator(CreatorRole.AUTHOR, name));
        book.subjects().forEach(draft::addTag);

        var detail = new BookDetailDraft();
        detail.setPublisher(book.publisher());
        detail.setPublishedDate(book.publishedDate());
        detail.setLanguage(book.language());
        detail.setPages(book.pages());
        var facts = editionFacts(book, matchedIsbn);
        detail.setExtraData(facts);
        var display = new LinkedHashMap<String, String>();
        facts.forEach((key, value) -> {
            if (value instanceof String || value instanceof Integer) display.put(key, value.toString());
        });
        return new ScraperSearchResult(SOURCE, book.id(), book.url(), draft, detail, Map.copyOf(display));
    }

    private static Result found(GoogleBooksClient.Book book, boolean editionVerified, String matchedIsbn) {
        var fields = new LinkedHashMap<String, FieldValue>();
        fields.put("title", FieldValue.of(book.title(), Confidence.HIGH));
        if (book.summary() != null && !book.summary().isBlank()) fields.put("summary", FieldValue.of(book.summary(), Confidence.HIGH));
        if (!book.authors().isEmpty()) {
            fields.put("author", FieldValue.of(book.authors().get(0), Confidence.HIGH));
            var authors = book.authors().stream().map(name -> Map.of("name", name, "role", "AUTHOR")).toList();
            fields.put("creators", FieldValue.of(authors, Confidence.HIGH));
        }
        if (!book.subjects().isEmpty()) fields.put("tags", FieldValue.of(book.subjects(), Confidence.HIGH));
        // A title match identifies the work. A selected volume or matching ISBN identifies its edition.
        if (editionVerified) {
            var facts = editionFacts(book, matchedIsbn);
            facts.forEach((key, value) -> {
                if (!"isbns".equals(key)) fields.put(key, FieldValue.of(value, Confidence.HIGH));
            });
            fields.put("extraData", FieldValue.of(facts, Confidence.HIGH));
            fields.put("externalIds", FieldValue.of(List.of(
                    Map.of("source", SOURCE, "identifier", book.id(), "url", book.url())), Confidence.HIGH));
        }
        return new Result(Status.FOUND, fields, editionVerified ? book.cover() : null,
                fields.containsKey("summary"), List.of(), null);
    }

    private static Map<String, Object> editionFacts(GoogleBooksClient.Book book, String matchedIsbn) {
        var facts = new LinkedHashMap<String, Object>();
        if (book.publisher() != null) facts.put("publisher", book.publisher());
        if (book.publishedDate() != null) facts.put("publishedDate", book.publishedDate());
        if (book.pages() != null) facts.put("pages", book.pages());
        if (book.language() != null) facts.put("language", book.language());
        if (book.isbn() != null) {
            facts.put("isbn", matchedIsbn == null ? book.isbn() : matchedIsbn);
            facts.put("isbns", book.isbns());
        }
        return Map.copyOf(facts);
    }

    private static ScrapeCandidate candidate(GoogleBooksClient.Book book) {
        return new ScrapeCandidate(SOURCE, book.id(), book.title(), book.summary(), book.cover(),
                book.authors(), book.subjects(), Map.of());
    }

    private static Result selection(Input input, List<GoogleBooksClient.Book> books, TitleMatchUtil.MatchReason reason) {
        var summaries = books.stream().map(book -> new SourceArbitrationRequest.CandidateSummary(
                SOURCE, book.id(), book.title(), book.authors(), book.summary(),
                SourceArbitrationRequest.CandidateSummary.buildEditionLabel(book.publisher(), book.publishedDate(), book.isbn()),
                book.isbn(), book.publisher(), book.publishedDate(), book.language(), book.pages(), null, List.of(), book.subjects())).toList();
        var titles = books.stream().map(GoogleBooksClient.Book::title).limit(5).toList();
        return new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                new SourceArbitrationRequest(SOURCE, input.title(), input.author(), books.size(), titles, reason, summaries));
    }
}
