package com.unifiedmedia.cms.pipeline.nodes.scraper.seventeenk;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import java.util.*;

final class SeventeenKClient extends PublicNovelClient {
    static final String BASE = "https://www.17k.com";
    SeventeenKClient(MetadataLookupCache cache, Runnable cancel, Fetcher fetcher) { super("seventeen-k", cache, cancel, fetcher); }
    protected String cacheContract() { return "public-v2"; }
    protected Page searchPage(String query) {
        String url = "https://search.17k.com/search.xhtml?c.st=0&c.q=" + query(query);
        var doc = readDocument(url);
        var books = new LinkedHashMap<String, Book>();
        for (var row : doc.select(".search-list .textlist:has(dt a[href*=/book/])")) {
            var link = row.selectFirst("dt a[href*=/book/]");
            if (link == null) throw invalid();
            var id = java.util.regex.Pattern.compile("/book/([0-9]+)\\.html").matcher(link.attr("href"));
            if (!id.find()) throw invalid();
            var author = row.selectFirst(".bq .ls a");
            var category = row.selectFirst(".bq a[href*=/all/book/]");
            books.putIfAbsent(id.group(1), new Book(id.group(1), link.text().strip(), author == null ? null : author.text().strip(),
                    null, null, category == null ? List.of() : List.of(category.text().strip()), List.of(), null,
                    BASE + "/book/" + id.group(1) + ".html"));
        }
        if (books.isEmpty() && !doc.text().contains("没有找到") && !doc.text().contains("暂无搜索结果")) throw invalid();
        boolean more = doc.select("a[href]").stream().anyMatch(a -> a.text().strip().equals("下一页"));
        return new Page(List.copyOf(books.values()), more);
    }
    protected Book detailPage(String id) {
        String url = BASE + "/book/" + id + ".html";
        var doc = readDocument(url);
        var canonical = doc.selectFirst("meta[property=og:url]");
        if (canonical == null || !url.equals(canonical.attr("content"))) throw invalid();
        var genre = doc.select(".infoPath a, #bookInfo a").stream()
                .filter(a -> a.attr("href").startsWith("/all/book/")).map(a -> a.text().strip()).toList();
        var tags = doc.select("#bookInfo a[href*='c.st=3']").eachText();
        var cover = doc.selectFirst("#bookCover img[src]");
        String state = null;
        for (var label : doc.select(".BookInfo .Info > .label a")) { String parsed = status(label.text()); if (parsed != null) state = parsed; }
        return new Book(id, text(doc, ".BookInfo .Info h1"), text(doc, "div.author a.name"),
                text(doc, "#bookInfo .intro"), cover == null ? null : cover.absUrl("src"), genre, tags, state, url);
    }

    private Document readDocument(String url) {
        var document = Jsoup.parse(page(url), url);
        boolean browserChallenge = document.select("script").stream().anyMatch(script ->
                script.data().contains("acw_sc__v2") && script.data().contains("document.cookie"));
        if (browserChallenge) throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        return document;
    }
}
