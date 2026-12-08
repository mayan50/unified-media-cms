package com.unifiedmedia.cms.booksources.googlebooks;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.core.BookIsbn;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchHttp;
import org.jsoup.Jsoup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.StreamSupport;

final class GoogleBooksClient {
    static final String SOURCE = "googlebooks";
    static final String API_KEY = "apiKey";
    private static final String VOLUMES = "https://www.googleapis.com/books/v1/volumes";
    private static final int PAGE_SIZE = 10;
    private static final Set<String> COVER_HOSTS = Set.of("books.google.com", "books.googleusercontent.com");

    record Book(String id, String title, List<String> authors, String summary, String cover, String publisher,
                String publishedDate, String language, Integer pages, List<String> isbns, List<String> subjects) {
        String url() {
            return "https://books.google.com/books?id=" + id;
        }

        String isbn() {
            return isbns.isEmpty() ? null : isbns.get(0);
        }
    }

    record Page(List<Book> books, boolean more) {}

    private final WebSearchHttp.Transport transport;
    private final MetadataLookupCache cache;
    private final byte[] apiKey;
    private final Runnable checkpoint;

    GoogleBooksClient(WebSearchHttp.Transport transport, MetadataLookupCache cache, byte[] apiKey, Runnable checkpoint) {
        this.transport = transport;
        this.cache = cache;
        this.apiKey = apiKey;
        this.checkpoint = checkpoint;
    }

    Page search(String title, String author, String isbn) {
        String bookTitle = title == null ? "" : title.strip();
        String authorName = author == null ? "" : author.strip();
        if (isbn == null && bookTitle.isEmpty() && authorName.isEmpty()) return new Page(List.of(), false);

        Map<String, String> parameters = isbn == null
                ? Map.of("title", bookTitle, "author", authorName) : Map.of("isbn", isbn);
        return cached("search", parameters, "Google Books 书目查询", Page.class, () -> {
            String query = isbn == null ? (term("intitle", bookTitle) + " " + term("inauthor", authorName)).strip() : "isbn:" + isbn;
            var response = get(VOLUMES + "?printType=books&maxResults=" + PAGE_SIZE + "&q=" + WebSearchHttp.encode(query));
            var total = response.path("totalItems");
            var items = response.path("items");
            if (!total.isIntegralNumber() || !total.canConvertToInt() || total.asInt() < 0
                    || (!items.isArray() && !(items.isMissingNode() && total.asInt() == 0))) throw PublicNovelClient.invalid();
            if (items.isArray() && items.isEmpty() != (total.asInt() == 0)) throw PublicNovelClient.invalid();
            var books = StreamSupport.stream(items.spliterator(), false).map(GoogleBooksClient::book).toList();
            return new Page(books, total.asInt() > books.size());
        });
    }

    Book detail(String id) {
        if (!validId(id)) throw new IllegalArgumentException("Google Books 条目 ID 无效");
        return cached("detail", Map.of("volumeId", id), "Google Books 条目详情", Book.class, () -> {
            Book book = book(get(VOLUMES + "/" + id));
            if (!id.equals(book.id())) throw PublicNovelClient.invalid();
            return book;
        });
    }

    private <T> T cached(String kind, Map<String, String> parameters, String label, Class<T> type, Supplier<T> loader) {
        checkpoint.run();
        return cache.getOrLoad(new MetadataLookupCache.Lookup(SOURCE, kind, "volumes-v1", parameters, label),
                new MetadataLookupCache.Codec<>() {
                    @Override public String encode(T value) throws Exception {
                        return PublicNovelClient.JSON.writeValueAsString(value);
                    }
                    @Override public T decode(String value) throws Exception {
                        return PublicNovelClient.JSON.readValue(value, type);
                    }
                    @Override public boolean cacheable(T value) {
                        return value != null;
                    }
                }, loader);
    }

    private JsonNode get(String url) {
        checkpoint.run();
        if (apiKey == null || apiKey.length == 0) {
            throw new MetadataSourceException(MetadataSourceException.Reason.AUTHENTICATION);
        }
        var response = transport.get(URI.create(url), Map.of("X-Goog-Api-Key", new String(apiKey, StandardCharsets.UTF_8)));
        checkpoint.run();
        return response;
    }

    static JsonNode fetch(URI uri, Map<String, String> headers) {
        try {
            var response = Jsoup.connect(uri.toString()).headers(headers).header("Accept", "application/json")
                    .timeout(10000).maxBodySize(1500000).followRedirects(false)
                    .ignoreContentType(true).ignoreHttpErrors(true).execute();
            int status = response.statusCode();
            if (status == 400 && invalidKey(response.body())) {
                throw new MetadataSourceException(MetadataSourceException.Reason.AUTHENTICATION);
            }
            if (status != 200) throw MetadataSourceException.httpStatus(status);
            var json = PublicNovelClient.JSON.readTree(response.body());
            if (json == null || !json.isObject()) throw PublicNovelClient.invalid();
            return json;
        } catch (SocketTimeoutException error) {
            throw new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT);
        } catch (InterruptedIOException error) {
            Thread.currentThread().interrupt();
            throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw PublicNovelClient.invalid();
        } catch (IOException error) {
            throw new MetadataSourceException(MetadataSourceException.Reason.REQUEST_FAILED);
        }
    }

    private static boolean invalidKey(String body) {
        try {
            var json = PublicNovelClient.JSON.readTree(body);
            if (json == null) return false;
            for (var detail : json.path("error").path("details")) {
                if ("API_KEY_INVALID".equals(detail.path("reason").asText())) return true;
            }
            return false;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return false;
        }
    }

    private static Book book(JsonNode volume) {
        String id = text(volume.path("id"));
        var info = volume.path("volumeInfo");
        String title = text(info.path("title"));
        if (!validId(id) || title == null) throw PublicNovelClient.invalid();

        var isbns = new LinkedHashSet<String>();
        for (var identifier : info.path("industryIdentifiers")) {
            if (Set.of("ISBN_13", "ISBN_10").contains(identifier.path("type").asText())) {
                String isbn = BookIsbn.canonical(text(identifier.path("identifier")));
                if (isbn != null) isbns.add(isbn);
            }
        }
        var imageLinks = info.path("imageLinks");
        String cover = List.of("extraLarge", "large", "medium", "small", "thumbnail", "smallThumbnail").stream()
                .map(key -> coverUrl(text(imageLinks.path(key)))).filter(java.util.Objects::nonNull).findFirst().orElse(null);
        var pageCount = info.path("pageCount");
        Integer pages = pageCount.isIntegralNumber() && pageCount.canConvertToInt() && pageCount.asInt() > 0
                ? pageCount.asInt() : null;
        return new Book(id, title, strings(info.path("authors")), PublicNovelClient.plain(text(info.path("description"))),
                cover, text(info.path("publisher")), publicationDate(text(info.path("publishedDate"))),
                text(info.path("language")), pages, List.copyOf(isbns), strings(info.path("categories")));
    }

    private static String term(String operator, String value) {
        return value.isEmpty() ? "" : operator + ":\"" + value.replace('"', ' ') + "\"";
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-zA-Z0-9_-]{1,128}");
    }

    private static List<String> strings(JsonNode node) {
        if (!node.isArray()) return List.of();
        return StreamSupport.stream(node.spliterator(), false)
                .map(GoogleBooksClient::text).filter(java.util.Objects::nonNull).distinct().toList();
    }

    private static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText().strip() : null;
    }

    private static String publicationDate(String date) {
        if (date == null) return null;
        try {
            return switch (date.length()) {
                case 4 -> Year.parse(date).toString();
                case 7 -> YearMonth.parse(date).toString();
                case 10 -> LocalDate.parse(date).toString();
                default -> null;
            };
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String coverUrl(String value) {
        if (value == null) return null;
        try {
            var uri = URI.create(value);
            if (uri.getHost() == null || !COVER_HOSTS.contains(uri.getHost().toLowerCase(java.util.Locale.ROOT))
                    || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getFragment() != null) return null;
            if ("https".equalsIgnoreCase(uri.getScheme())) return uri.toASCIIString();
            return "http".equalsIgnoreCase(uri.getScheme()) ? "https" + uri.toASCIIString().substring(4) : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
