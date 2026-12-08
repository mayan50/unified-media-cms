package com.unifiedmedia.cms.audiobook;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchHttp;
import org.jsoup.Jsoup;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** An on-demand recording lookup. Import and playback rely on the local media. */
@Service
public class AudiobookMetadataSources {
    private static final String SOURCE = "apple-books";
    private static final String SEARCH_URL = "https://itunes.apple.com/search";
    private static final int LIMIT = 10;
    private static final Set<String> STORE_HOSTS = Set.of("books.apple.com", "itunes.apple.com");

    private final WebSearchHttp.Transport transport;

    public AudiobookMetadataSources() {
        this(WebSearchHttp.transport());
    }

    AudiobookMetadataSources(WebSearchHttp.Transport transport) {
        this.transport = transport;
    }

    public List<Candidate> search(String title, String author, String region) {
        String searchTerm = String.join(" ", title == null ? "" : title.strip(), author == null ? "" : author.strip()).strip();
        String country = region == null || region.isBlank() ? "US" : region.strip().toUpperCase(Locale.ROOT);
        if (searchTerm.isEmpty() || searchTerm.length() > 300 || !country.matches("[A-Z]{2}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供书名或作者及有效的 Apple Books 地区");
        }
        var uri = URI.create(SEARCH_URL + "?media=audiobook&entity=audiobook&limit=" + LIMIT
                + "&country=" + country + "&term=" + WebSearchHttp.encode(searchTerm));

        JsonNode response;
        try {
            response = transport.get(uri, Map.of());
        } catch (WebSearchException failure) {
            throw switch (failure.code()) {
                case TIMEOUT -> new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Apple Books 查询超时，请稍后重试");
                case RATE_LIMIT, QUOTA -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Apple Books 查询暂时受限，请稍后重试");
                default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Apple Books 暂时无法查询，请稍后重试");
            };
        }

        JsonNode count = response.path("resultCount");
        JsonNode results = response.path("results");
        if (!count.isIntegralNumber() || !count.canConvertToInt() || count.asInt() < 0 || !results.isArray()
                || (count.asInt() == 0) != results.isEmpty()) {
            throw invalidResponse();
        }

        var candidates = new LinkedHashMap<String, Candidate>();
        for (JsonNode item : results) {
            if (!"audiobook".equals(item.path("wrapperType").asText())) continue;
            String resultTitle = text(item.path("collectionName"));
            var id = item.path("collectionId");
            if (resultTitle == null || !id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) continue;
            String externalId = id.asText();
            String description = text(item.path("description"));
            candidates.putIfAbsent(externalId, new Candidate(SOURCE, externalId, resultTitle,
                    text(item.path("artistName")), text(item.path("narratorName")),
                    description == null ? null : Jsoup.parse(description).text(),
                    null, publicationDate(text(item.path("releaseDate"))), null,
                    storeUrl(text(item.path("collectionViewUrl")))));
            if (candidates.size() == LIMIT) break;
        }
        if (count.asInt() > 0 && candidates.isEmpty()) throw invalidResponse();
        return List.copyOf(candidates.values());
    }

    private static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText().strip() : null;
    }

    private static String publicationDate(String date) {
        if (date == null) return null;
        try {
            return OffsetDateTime.parse(date).toLocalDate().toString();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    static String storeUrl(String value) {
        if (value == null || value.length() > 4096) return null;
        try {
            var uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getPort() != -1 || !STORE_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))) return null;
            return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Apple Books 返回无法识别的有声书资料");
    }

    public record Candidate(String source, String externalId, String title, String author, String narrator,
                            String description, String coverUrl, String publishedDate, Long durationMillis, String url) {}
}
