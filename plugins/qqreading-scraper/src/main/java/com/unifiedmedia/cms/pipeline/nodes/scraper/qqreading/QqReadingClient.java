package com.unifiedmedia.cms.pipeline.nodes.scraper.qqreading;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.jsoup.Jsoup;
import java.io.IOException;
import java.util.*;

final class QqReadingClient extends PublicNovelClient {
    static final String BASE = "https://book.qq.com";
    QqReadingClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("qqreading", cache, cancel, fetcher); }
    protected Page searchPage(String query) {
        try {
            var root = JSON.readTree(page(BASE + "/api/booksearch/query?keyWord=" + query(query) + "&pageNo=1&pageSize=10"));
            if (root == null || root.path("code").asInt(-1) != 0 || !root.path("data").path("bookList").isArray()) throw invalid();
            var books = new ArrayList<Book>();
            for (var row : root.path("data").path("bookList")) {
                String id = row.path("bid").asText(), genre = row.path("category3Name").asText();
                books.add(new Book(id, row.path("title").asText(), row.path("author").asText(), row.path("intro").asText(null),
                        null, genre.isBlank() ? List.of() : List.of(genre), List.of(), null, BASE + "/book-detail/" + id));
            }
            return new Page(books, root.path("data").path("hasNext").asBoolean());
        } catch (IOException error) { throw invalid(); }
    }
    protected Book detailPage(String id) {
        String url = BASE + "/book-detail/" + id;
        var doc = Jsoup.parse(page(url), url);
        try {
            for (var script : doc.select("script[type=application/ld+json]")) {
                var root = JSON.readTree(script.data());
                if (root == null) throw invalid();
                for (var book : root.path("@graph")) {
                    if (!"Book".equals(book.path("@type").asText()) || !url.equals(book.path("url").asText())) continue;
                    if (!id.equals(book.path("identifier").path("value").asText())) throw invalid();
                    String genre = book.path("genre").asText(), state = null;
                    for (var field : book.path("additionalProperty"))
                        if ("连载状态".equals(field.path("name").asText())) state = status(field.path("value").asText());
                    return new Book(id, book.path("name").asText(), book.path("author").path("name").asText(),
                            book.path("description").asText(null), book.path("image").asText(null),
                            genre.isBlank() ? List.of() : List.of(genre), List.of(), state, url);
                }
            }
        } catch (IOException error) { throw invalid(); }
        throw invalid();
    }
}
