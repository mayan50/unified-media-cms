package com.unifiedmedia.cms.booksources.googlebooks;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class GoogleBooksSourceTest {
    private static final String ISBN = "9780140328721";
    private static final String KEY = "example-test-key";
    private static final String VOLUME = """
            {"id":"Matilda_v1","volumeInfo":{
              "title":"Matilda","authors":["Roald Dahl"],"description":"<p>A story.</p>",
              "publisher":"Puffin","publishedDate":"2007-08","pageCount":240,"language":"en",
              "categories":["Juvenile Fiction"],
              "industryIdentifiers":[{"type":"ISBN_10","identifier":"0140328726"},{"type":"ISBN_13","identifier":"9780140328721"}],
              "imageLinks":{"large":"https://example.com/invalid.jpg","thumbnail":"http://books.google.com/books/content?id=Matilda_v1"}
            }}
            """;

    @Test
    void sourceIsOptInAndUsesManagedKey() {
        var source = new GoogleBooksSource();
        var declaration = source.declaration();
        assertFalse(declaration.defaultEnabled());
        assertTrue(declaration.configuration().required().contains("apiKey"));
        assertTrue(declaration.configuration().fields().stream().anyMatch(field -> "apiKey".equals(field.key()) && field.sensitive()));
    }

    @Test
    void authorAndTitleSearchUsesOneRequestAndOffersEditionForManualAdoption() {
        var calls = new AtomicInteger();
        var source = new GoogleBooksSource((uri, headers) -> {
            calls.incrementAndGet();
            assertEquals("www.googleapis.com", uri.getHost());
            assertEquals("/books/v1/volumes", uri.getPath());
            assertTrue(URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8).contains("intitle:\"Matilda\" inauthor:\"Roald Dahl\""));
            assertEquals(KEY, headers.get("X-Goog-Api-Key"));
            assertFalse(uri.toString().contains(KEY));
            return page(1, VOLUME);
        });
        try (var configuration = configuration()) {
            var results = source.searchConfigured(ScraperSearchRequest.builder().title("Matilda").author("Roald Dahl").build(), configuration);
            assertEquals(1, calls.get());
            var result = results.get(0);
            assertEquals("Matilda_v1", result.getExternalId());
            assertEquals("A story.", result.getAssetDraft().getSummary());
            assertEquals("https://books.google.com/books/content?id=Matilda_v1", result.getAssetDraft().getCoverUrl());
            assertEquals(ISBN, result.getExtraData().get("isbn"));
            assertEquals("2007-08", result.getExtraData().get("publishedDate"));
        }
    }

    @Test
    void sharesPublicCacheAndKeepsEditionFieldsOutOfTitleOnlyAutomaticMatches() {
        var reads = new AtomicInteger();
        var cache = serializedCache();
        var source = new GoogleBooksSource((uri, headers) -> {
            reads.incrementAndGet();
            return page(1, VOLUME);
        });
        source.setMetadataLookupCache(cache);
        try (var configuration = configuration()) {
            var result = source.lookupConfigured(input(null, null, cache), configuration);
            assertEquals(BookMetadataPlugin.Status.FOUND, result.status());
            assertEquals("Roald Dahl", result.fields().get("author").value());
            assertFalse(result.fields().containsKey("isbn"));
            assertFalse(result.fields().containsKey("publisher"));
            assertFalse(result.fields().containsKey("externalIds"));
            assertNull(result.coverUrl());
            assertEquals(1, source.searchConfigured(ScraperSearchRequest.builder()
                    .title("Matilda").author("Roald Dahl").build(), configuration).size());
            assertEquals(1, reads.get());
        }
    }

    @Test
    void isbnSearchAndExplicitVolumeLookupCanAdoptEditionFacts() {
        var isbns = new AtomicInteger();
        var details = new AtomicInteger();
        var source = new GoogleBooksSource((uri, headers) -> {
            if (uri.getPath().endsWith("/Matilda_v1")) {
                details.incrementAndGet();
                return json(VOLUME);
            }
            isbns.incrementAndGet();
            assertTrue(URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8).contains("q=isbn:" + ISBN));
            return page(1, VOLUME);
        });
        try (var configuration = configuration()) {
            var found = source.lookupConfigured(input("0-14-032872-6", null, MetadataLookupCache.none()), configuration);
            assertEquals(ISBN, found.fields().get("isbn").value());
            assertEquals("Puffin", found.fields().get("publisher").value());
            assertEquals(240, found.fields().get("pages").value());
            assertNotNull(found.coverUrl());
            assertEquals(1, source.searchConfigured(ScraperSearchRequest.builder().externalId(ISBN).build(), configuration).size());
            var manual = source.searchConfigured(ScraperSearchRequest.builder().externalId("Matilda_v1").build(), configuration);
            assertEquals("Matilda_v1", manual.get(0).getExternalId());
            var mismatch = source.lookupConfigured(input("9787536692930", "Matilda_v1", MetadataLookupCache.none()), configuration);
            assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION, mismatch.status());
            assertEquals(TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED, mismatch.selection().matchReason());
            assertTrue(mismatch.fields().isEmpty());
            assertEquals(2, isbns.get());
            assertEquals(2, details.get());
        }
    }

    @Test
    void duplicateIsbnRequiresDecisionAndUnrelatedCandidateStaysUnmatched() {
        var multiple = new GoogleBooksSource((uri, headers) -> page(2, VOLUME + "," + VOLUME.replace("Matilda_v1", "Matilda_v2")));
        var unrelated = new GoogleBooksSource((uri, headers) -> page(1, VOLUME.replace(ISBN, "9787536692930").replace("0140328726", "invalid")));
        try (var configuration = configuration()) {
            var result = multiple.lookupConfigured(input(ISBN, null, MetadataLookupCache.none()), configuration);
            assertEquals(TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS, result.selection().matchReason());
            assertEquals(2, result.selection().candidates().size());
            assertEquals(BookMetadataPlugin.Status.NOT_FOUND,
                    unrelated.lookupConfigured(input(ISBN, null, MetadataLookupCache.none()), configuration).status());
            assertTrue(unrelated.searchConfigured(ScraperSearchRequest.builder().externalId(ISBN).build(), configuration).isEmpty());
        }
    }

    @Test
    void emptyResponseIsDistinctFromMalformedJsonMissingKeyAndRateLimit() {
        var request = ScraperSearchRequest.builder().title("Matilda").build();
        try (var configuration = configuration(); var missing = new PluginCallConfiguration(Map.of(), Map.of())) {
            var empty = new GoogleBooksSource((uri, headers) -> json("{\"totalItems\":0}"));
            assertTrue(empty.searchConfigured(request, configuration).isEmpty());
            var malformed = new GoogleBooksSource((uri, headers) -> json("{}"));
            assertEquals(MetadataSourceException.Reason.INVALID_RESPONSE,
                    assertThrows(MetadataSourceException.class, () -> malformed.searchConfigured(request, configuration)).getReason());
            assertEquals(MetadataSourceException.Reason.AUTHENTICATION,
                    assertThrows(MetadataSourceException.class, () -> empty.searchConfigured(request, missing)).getReason());
            var limited = new GoogleBooksSource((uri, headers) -> {
                throw MetadataSourceException.httpStatus(429);
            });
            assertEquals(MetadataSourceException.Reason.RATE_LIMITED,
                    assertThrows(MetadataSourceException.class, () -> limited.checkConfiguredConnectivity(configuration)).getReason());
        }
    }

    @Test
    void transportClassifiesGoogleInvalidKeyWithoutDisclosingTheResponse() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/volumes", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}],
                        "message":"Do not expose this diagnostic"}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/volumes");
            var error = assertThrows(MetadataSourceException.class,
                    () -> GoogleBooksClient.fetch(url, Map.of("X-Goog-Api-Key", KEY)));
            assertEquals(MetadataSourceException.Reason.AUTHENTICATION, error.getReason());
            assertFalse(error.getMessage().contains("Do not expose"));
            assertNull(error.getCause());
        } finally {
            server.stop(0);
        }
    }

    private static PluginCallConfiguration configuration() {
        return new PluginCallConfiguration(Map.of(), Map.of("apiKey", KEY.getBytes(StandardCharsets.UTF_8)));
    }

    private static BookMetadataPlugin.Input input(String isbn, String id, MetadataLookupCache cache) {
        return new BookMetadataPlugin.Input("Matilda", "Roald Dahl", isbn, id, cache, () -> null, () -> {});
    }

    private static com.fasterxml.jackson.databind.JsonNode page(int total, String items) {
        return json("{\"totalItems\":" + total + ",\"items\":[" + items + "]}");
    }

    private static com.fasterxml.jackson.databind.JsonNode json(String body) {
        try {
            return PublicNovelClient.JSON.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new AssertionError(error);
        }
    }

    private static MetadataLookupCache serializedCache() {
        return new MetadataLookupCache() {
            private final Map<Lookup, String> values = new HashMap<>();

            @Override public <T> T getOrLoad(Lookup key, Codec<T> codec, Supplier<T> loader) {
                try {
                    if (values.containsKey(key)) return codec.decode(values.get(key));
                    T value = loader.get();
                    values.put(key, codec.encode(value));
                    return value;
                } catch (RuntimeException error) {
                    throw error;
                } catch (Exception error) {
                    throw new AssertionError(error);
                }
            }
        };
    }
}
