package com.unifiedmedia.cms.pipeline.nodes.scraper.zongheng;

import com.unifiedmedia.cms.booksources.*;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.jsoup.Jsoup;
import java.io.IOException;
import java.util.*;

final class ZonghengClient extends PublicNovelClient {
    static final String BASE = "https://www.zongheng.com";
    ZonghengClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("zongheng", cache, cancel, fetcher); }
    protected Page searchPage(String query) {
        try {
            var root = JSON.readTree(page("https://search.zongheng.com/search/book?keyword=" + query(query)
                    + "&pageNo=1&pageNum=20&isFromHuayu=0"));
            if (root == null || root.path("code").asInt(-1) != 0 || !root.path("data").path("datas").path("list").isArray()) throw invalid();
            var data = root.path("data").path("datas"); var books = new ArrayList<Book>();
            for (var row : data.path("list")) {
                String id = row.path("bookId").asText(), cover = row.path("coverUrl").asText();
                if (!cover.startsWith("/cover/")) throw invalid();
                String genre = row.path("catePName").asText(), keywords = row.path("keyword").asText();
                books.add(new Book(id, plain(row.path("name").asText()), row.path("authorName").asText(),
                        row.path("description").asText(null), "https://static.zongheng.com/upload" + cover,
                        genre.isBlank() ? List.of() : List.of(genre), keywords.isBlank() ? List.of() : List.of(keywords.split("、")),
                        null, BASE + "/detail/" + id));
            }
            return new Page(books, data.path("totalPage").asInt(1) > 1);
        } catch (IOException error) { throw invalid(); }
    }
    protected Book detailPage(String id) {
        String url = BASE + "/detail/" + id;
        var doc = Jsoup.parse(page(url), url);
        var root = NuxtState.read(doc);
        // The public state has the full description even when the introductory tab is client-rendered.
        var queue = new ArrayDeque<com.fasterxml.jackson.databind.JsonNode>(); queue.add(root);
        com.fasterxml.jackson.databind.JsonNode book = null;
        while (!queue.isEmpty()) {
            var node = queue.removeFirst();
            if (node.isObject() && id.equals(node.path("bookId").asText()) && node.has("description")) { book = node; break; }
            if (node.isContainerNode()) node.elements().forEachRemaining(queue::addLast);
        }
        if (book == null) throw invalid();
        var cover = doc.selectFirst("img.book-info--coverImage-img[src]");
        var tags = doc.select(".book-info--tags > span:not([class])").eachText();
        String genre = text(doc, ".book-info--tags .cateFineId");
        return new Book(id, text(doc, ".book-info--title > span"), text(doc, ".author-info--name"),
                plain(book.path("description").asText(null)), cover == null ? null : cover.absUrl("src"),
                genre == null ? List.of() : List.of(genre), tags, status(text(doc, ".book-info--tags .serialStatus")), url);
    }
}
