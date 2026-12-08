package com.unifiedmedia.cms.pipeline.nodes.scraper.fanqie;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.jsoup.Jsoup;
import java.io.IOException;
import java.util.*;

final class FanqieClient extends PublicNovelClient {
    static final String BASE = "https://fanqienovel.com";
    FanqieClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("fanqie", cache, cancel, fetcher); }
    protected Page searchPage(String query) {
        try {
            var root = JSON.readTree(page("https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/"
                    + "?device_platform=android&parent_enterfrom=novel_channel_search.tab.&offset=0&aid=1967&q=" + query(query)));
            if (root == null || root.path("code").asInt(-1) != 0 || !root.path("data").path("ret_data").isArray()) throw invalid();
            var books = new LinkedHashMap<String, Book>();
            for (var row : root.path("data").path("ret_data")) {
                String id = row.path("book_id").asText();
                String category = row.path("category").asText();
                books.putIfAbsent(id, new Book(id, plain(row.path("title").asText()), row.path("author").asText(),
                        row.path("abstract").asText(null), row.path("thumb_url").asText(null),
                        category.isBlank() ? List.of() : List.of(category), List.of(), null, BASE + "/page/" + id));
            }
            return new Page(List.copyOf(books.values()), root.path("data").path("has_more").asBoolean());
        } catch (IOException error) { throw invalid(); }
    }
    protected Book detailPage(String id) {
        String url = BASE + "/page/" + id;
        var doc = Jsoup.parse(page(url), url);
        String marker = "window.__INITIAL_STATE__=";
        var script = doc.select("script").stream().filter(s -> s.data().contains(marker)).findFirst().orElseThrow(PublicNovelClient::invalid);
        try {
            String json = script.data().substring(script.data().indexOf(marker) + marker.length());
            var data = JSON.readTree(json).path("page");
            if (!id.equals(data.path("bookId").asText())) throw invalid();
            var categories = new ArrayList<String>(); var tags = new ArrayList<String>();
            String rawCategories = data.path("categoryV2").asText("[]");
            for (var category : JSON.readTree(rawCategories)) {
                String name = category.path("Name").asText();
                if (category.path("MainCategory").asBoolean()) categories.add(name); else tags.add(name);
            }
            var cover = doc.selectFirst("img.book-cover-img[src]");
            return new Book(id, data.path("bookName").asText(), data.path("author").asText(), data.path("abstract").asText(null),
                    cover == null ? null : cover.absUrl("src"), categories, tags,
                    status(text(doc, ".info-label-yellow")), url);
        } catch (IOException error) { throw invalid(); }
    }
}
