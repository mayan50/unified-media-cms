package com.unifiedmedia.cms.pipeline.nodes.scraper.changpei;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import java.io.IOException;
import java.util.*;

final class ChangpeiClient extends PublicNovelClient {
    static final String BASE = "https://www.gongzicp.com";
    ChangpeiClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("changpei", cache, cancel, fetcher); }
    protected Page searchPage(String query) {
        try {
            var root = JSON.readTree(page(BASE + "/webapi/search/novels?k=" + query(query) + "&page=1"));
            if (root == null || root.path("code").asInt() != 200 || !root.path("data").path("list").isArray()) throw invalid();
            var books = new ArrayList<Book>();
            for (var row : root.path("data").path("list")) {
                String id = row.path("novel_id").asText(), genre = row.path("novel_type").asText();
                books.add(new Book(id, row.path("novel_name").asText(), row.path("novel_author").asText(),
                        plain(row.path("novel_desc").asText(null)), row.path("novel_cover").asText(null),
                        genre.isBlank() ? List.of() : List.of(genre), List.of(), null, BASE + "/novel-" + id + ".html"));
            }
            return new Page(books, root.path("data").path("count").asInt() > books.size());
        } catch (IOException error) { throw invalid(); }
    }
    protected Book detailPage(String id) {
        try {
            var root = JSON.readTree(page(BASE + "/webapi/novel/novelInfo?id=" + id));
            if (root == null || root.path("code").asInt() != 200 || !id.equals(root.path("data").path("novel_id").asText())) throw invalid();
            var data = root.path("data"); var genres = new ArrayList<String>(); var tags = new ArrayList<String>();
            if (!data.path("type_list").isArray() || !data.path("tag_list").isArray()) throw invalid();
            data.path("type_list").forEach(n -> genres.add(n.asText())); data.path("tag_list").forEach(n -> tags.add(n.asText()));
            return new Book(id, data.path("novel_name").asText(), data.path("author_nickname").asText(),
                    plain(data.path("novel_info").asText(null)), data.path("novel_cover").asText(null), genres, tags,
                    status(data.path("novel_process").asText()), BASE + "/novel-" + id + ".html");
        } catch (IOException error) { throw invalid(); }
    }
}
