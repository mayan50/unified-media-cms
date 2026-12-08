package com.unifiedmedia.cms.pipeline.nodes.scraper.qimao;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.jsoup.Jsoup;
import java.util.*;
import java.io.IOException;

final class QimaoClient extends PublicNovelClient {
    static final String BASE = "https://www.qimao.com";
    QimaoClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("qimao", cache, cancel, fetcher); }
    protected String cacheContract() { return "public-v2"; }
    protected Page searchPage(String query) {
        try {
            var root = JSON.readTree(page(BASE + "/api/search/result?keyword=" + query(query) + "&page=1"));
            if (root == null || !root.path("data").path("search_list").isArray()) throw invalid();
            var books = new ArrayList<Book>();
            for (var row : root.path("data").path("search_list")) {
                String id = row.path("book_id").asText();
                String category = row.path("category2_name").asText();
                books.add(new Book(id, plain(row.path("title").asText()), row.path("author").asText(),
                        plain(row.path("intro").asText()), row.path("image_link").asText(null),
                        category.isBlank() ? List.of() : List.of(category), List.of(),
                        status(row.path("is_over_txt").asText()), BASE + "/shuku/" + id + "/"));
            }
            return new Page(books, root.path("data").path("page_data").path("count").asInt(-1) > books.size());
        } catch (IOException error) { throw invalid(); }
    }
    protected Book detailPage(String id) {
        String url = BASE + "/shuku/" + id + "/";
        var doc = Jsoup.parse(page(url), url);
        var info = doc.selectFirst(".book-information");
        if (info == null) throw invalid();
        var author = info.selectFirst("a[href*=/zuozhe/]");
        var cover = info.selectFirst(".wrap-pic img[src]");
        var categories = info.select(".tags-wrap a").eachText();
        return new Book(id, text(doc, ".book-information .title .txt"), author == null ? null : author.text().strip(),
                text(doc, ".book-introduction-item .intro"), cover == null ? null : cover.absUrl("src"),
                categories, List.of(), status(text(doc, ".book-information .tags-wrap > .green, .book-information .tags-wrap > .orange")), url);
    }
}
