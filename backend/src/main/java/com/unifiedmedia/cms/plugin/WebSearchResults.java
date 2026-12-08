package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Host boundary shared by direct tests and composed searches, independent of provider brands. */
final class WebSearchResults {
    private static final int MAX_RECORD_CHARS = 64 * 1024;
    private static final Pattern MARKUP = Pattern.compile("(?is)<(?:/?[a-z][a-z0-9:-]*(?:\\s[^<>]*)?\\s*/?>|!--)");
    private WebSearchResults() { }

    static List<WebSearchProvider.Result> normalize(List<WebSearchProvider.Result> raw, int count) {
        if (raw == null || raw.size() > count) throw invalid();
        var results = new ArrayList<WebSearchProvider.Result>();
        for (var item : raw) {
            if (item == null || item.snippets().size() > 32) throw invalid();
            long size = length(item.title()) + length(item.description());
            for (String snippet : item.snippets()) size += length(snippet);
            if (size > MAX_RECORD_CHARS) throw invalid();
            String url = InternetSearchService.canonical(item.url());
            String title = text(item.title());
            if (url == null || title.isBlank()) continue;
            if (title.length() > 500) throw invalid();
            var snippets = new LinkedHashSet<String>();
            for (String snippet : item.snippets()) {
                String value = text(snippet);
                if (!value.isBlank()) snippets.add(value);
            }
            results.add(new WebSearchProvider.Result(title, url, text(item.description()), List.copyOf(snippets)));
        }
        // Invalid provider data is not a legitimate empty search, and must not spend the next account.
        if (!raw.isEmpty() && results.isEmpty()) throw invalid();
        return List.copyOf(results);
    }

    private static long length(String value) { return value == null ? 0L : value.length(); }
    private static String text(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String value;
        if (MARKUP.matcher(raw).find()) {
            var body = Jsoup.parseBodyFragment(raw).body();
            body.select("script,style,noscript,template,iframe,object,embed").remove();
            value = body.wholeText();
        } else value = Parser.unescapeEntities(raw, false);
        // Preserve words/punctuation and Unicode identity; do not rewrite titles or infer missing data.
        return value.replaceAll("[\\p{Z}\\s]+", " ").replaceAll("[\\p{Cc}\\p{Cf}]", "").strip();
    }
    private static WebSearchException invalid() {
        return new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
    }
}
