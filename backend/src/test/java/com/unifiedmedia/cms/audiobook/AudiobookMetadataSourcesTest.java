package com.unifiedmedia.cms.audiobook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class AudiobookMetadataSourcesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void appleSearchPreservesSeparateRecordingsAndUsesLocalMetadataWhenUnknown() {
        var sources = new AudiobookMetadataSources((uri, headers) -> {
            assertEquals("itunes.apple.com", uri.getHost());
            assertEquals("/search", uri.getPath());
            assertEquals("media=audiobook&entity=audiobook&limit=10&country=GB&term=Pride+and+Prejudice+Jane+Austen", uri.getQuery());
            assertTrue(headers.isEmpty());
            return json("""
                    {"resultCount":3,"results":[
                      {"wrapperType":"audiobook","collectionId":9,"collectionName":"Pride and Prejudice",
                       "artistName":"Jane Austen","releaseDate":"2020-09-03T07:00:00Z",
                       "description":"<b>Synopsis</b><script>hide me</script>",
                       "collectionViewUrl":"https://books.apple.com/gb/audiobook/id9",
                       "artworkUrl100":"https://is1-ssl.mzstatic.com/cover.jpg","trackCount":1},
                      {"wrapperType":"audiobook","collectionId":9,"collectionName":"Pride and Prejudice"},
                      {"wrapperType":"audiobook","collectionId":12,"collectionName":"Pride and Prejudice",
                       "narratorName":"Different reader","collectionViewUrl":"https://books.apple.com@another.test/book"}
                    ]}
                    """);
        });

        var matches = sources.search(" Pride and Prejudice ", "Jane Austen", "gb");

        assertEquals(2, matches.size());
        var first = matches.get(0);
        assertEquals("apple-books", first.source());
        assertEquals("9", first.externalId());
        assertEquals("Jane Austen", first.author());
        assertEquals("2020-09-03", first.publishedDate());
        assertEquals("Synopsis", first.description());
        assertEquals("https://books.apple.com/gb/audiobook/id9", first.url());
        assertNull(first.narrator());
        assertNull(first.coverUrl());
        assertNull(first.durationMillis());
        assertEquals("Different reader", matches.get(1).narrator());
        assertNull(matches.get(1).url());
    }

    @Test
    void defaultRegionAndChineseQueriesAreEncodedBeforeTransport() {
        var sources = new AudiobookMetadataSources((uri, headers) -> {
            assertTrue(uri.getRawQuery().contains("country=US&term=%E4%B8%89%E4%BD%93%26limit%3D1000"));
            return json("{\"resultCount\":0,\"results\":[]}");
        });

        assertTrue(sources.search("三体&limit=1000", "", null).isEmpty());
    }

    @Test
    void outageMalformedResponseAndEmptyResultsHaveDistinctStates() {
        var limited = new AudiobookMetadataSources((uri, headers) -> {
            throw new WebSearchException(WebSearchException.Code.RATE_LIMIT);
        });
        assertEquals(HttpStatus.TOO_MANY_REQUESTS,
                assertThrows(ResponseStatusException.class, () -> limited.search("三体", null, "CN")).getStatusCode());
        var timeout = new AudiobookMetadataSources((uri, headers) -> {
            throw new WebSearchException(WebSearchException.Code.TIMEOUT);
        });
        assertEquals(HttpStatus.GATEWAY_TIMEOUT,
                assertThrows(ResponseStatusException.class, () -> timeout.search("三体", null, "CN")).getStatusCode());
        var malformed = new AudiobookMetadataSources((uri, headers) -> json("{\"resultCount\":4,\"results\":[{}]}"));
        assertEquals(HttpStatus.BAD_GATEWAY,
                assertThrows(ResponseStatusException.class, () -> malformed.search("三体", null, "CN")).getStatusCode());
        var empty = new AudiobookMetadataSources((uri, headers) -> json("{\"resultCount\":0,\"results\":[]}"));
        assertTrue(empty.search("三体", null, "CN").isEmpty());
    }

    @Test
    void invalidQueryNeverReachesSource() {
        var sources = new AudiobookMetadataSources((uri, headers) -> fail("invalid query reached source"));
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> sources.search("", null, "US")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> sources.search("สาม", null, "US&limit=200")).getStatusCode());
    }

    private static JsonNode json(String content) {
        try {
            return MAPPER.readTree(content);
        } catch (JsonProcessingException failure) {
            throw new AssertionError(failure);
        }
    }
}
