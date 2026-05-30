package com.unifiedmedia.cms.pipeline.nodes.scraper;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.Extension;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Slf4j
@Extension
@NodeDef(name = "JjwxcScraperNode", label = "晋江刮削", icon = "📖",
        type = NodeType.PROCESSING, description = "从晋江文学城自动补全小说元数据")
public class JjwxcScraperNode extends BaseProcessingNode implements EntityDataOperator {

    private static final String JJWXC_SEARCH_URL = "https://www.jjwxc.net/search.php";
    private static final String JJWXC_BOOK_URL = "https://www.jjwxc.net/onebook.php";
    private static final int TIMEOUT_MS = 15000;

    private static final String[] USER_AGENTS = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:121.0) Gecko/20100101 Firefox/121.0",
    };

    public JjwxcScraperNode() {
        super("JjwxcScraperNode", "晋江刮削", "📖",
                "从晋江文学城自动补全小说元数据",
                List.of(
                        ConfigFieldDef.text("cookie", "Cookie", "可选：晋江文学城登录后的 Cookie")
                ),
                List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        return draft != null && draft.getTitle() != null && !draft.getTitle().isBlank();
    }

    @Override
    public void execute(TaskContext context) throws Exception {
        AssetDraft draft = context.getAssetDraft();
        String title = cleanSearchQuery(draft.getTitle());
        String author = draft.getCurrentCreators().getOrDefault("作者", List.of())
                .stream().findFirst().orElse(null);
        String cookie = context.getPipelineData("cookie", String.class);

        log.info("[JjwxcScraperNode] Scraping jjwxc for: {} (author: {})", title, author);
        context.addLog("info", "晋江搜索: '" + title + "'" + (author != null ? " 作者: " + author : ""));

        List<ScrapeCandidate> candidates = searchJjwxc(title, author, cookie);

        if (candidates.isEmpty()) {
            context.addLog("warn", "晋江搜索: '" + title + "' → 无结果");
            log.warn("[JjwxcScraperNode] No results found for: {}", title);
            return;
        }

        if (candidates.size() == 1) {
            ScrapeCandidate enriched = fetchDetail(candidates.get(0), cookie);
            context.setPipelineData(PipelineKeys.SELECTED_RESULT, enriched);
            applyResult(context, enriched);
            context.addLog("ok", "晋江搜索: '" + title + "' → 1个结果, 标题=" + enriched.title());
            return;
        }

        throw new ArbitrationRequiredException(getNodeName(),
                "Found " + candidates.size() + " candidates for: " + title,
                Map.of("aiSuggestion", Map.of("title", title,
                                "author", author != null ? author : ""),
                        "candidates", candidates));
    }

    List<ScrapeCandidate> searchJjwxc(String title, String author, String cookie) {
        List<ScrapeCandidate> results = new ArrayList<>();
        try {
            StringBuilder url = new StringBuilder(JJWXC_SEARCH_URL);
            url.append("?t=1&k=").append(URLEncoder.encode(title, StandardCharsets.UTF_8));
            if (author != null && !author.isBlank()) {
                url.append("&a=").append(URLEncoder.encode(author, StandardCharsets.UTF_8));
            }

            Document doc = Jsoup.connect(url.toString())
                    .userAgent(getRandomUA())
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Referer", "https://www.jjwxc.net/")
                    .timeout(TIMEOUT_MS)
                    .cookie("cookie", cookie != null ? cookie : "")
                    .get();

            Elements items = doc.select("table.cy_table tr[id^=tr_]");
            for (Element item : items) {
                String bookTitle = null;
                String bookUrl = null;
                String bookAuthor = null;

                Element titleLink = item.selectFirst("a[href*=onebook]");
                if (titleLink != null) {
                    bookTitle = titleLink.text().trim();
                    bookUrl = titleLink.attr("href");
                }

                Element authorLink = item.selectFirst("a[href*=author]");
                if (authorLink != null) {
                    bookAuthor = authorLink.text().trim();
                }

                if (bookTitle == null) continue;

                String novelId = extractNovelId(bookUrl);
                Map<String, String> extra = new HashMap<>();
                extra.put("jjwxcUrl", bookUrl != null ? bookUrl : "");
                extra.put("author", bookAuthor != null ? bookAuthor : "");

                results.add(new ScrapeCandidate("jjwxc", novelId, bookTitle, null, null,
                        bookAuthor != null ? List.of(bookAuthor) : null, null, extra));
            }

            if (results.isEmpty()) {
                Elements altItems = doc.select(".search_result_item");
                for (Element item : altItems) {
                    Element link = item.selectFirst("a");
                    if (link == null) continue;
                    String bookTitle = link.text().trim();
                    String bookUrl = link.attr("href");
                    String novelId = extractNovelId(bookUrl);

                    Map<String, String> extra = new HashMap<>();
                    extra.put("jjwxcUrl", bookUrl);
                    results.add(new ScrapeCandidate("jjwxc", novelId, bookTitle, null, null, null, null, extra));
                }
            }
        } catch (Exception e) {
            log.error("[JjwxcScraperNode] Search failed: {}", e.getMessage());
        }
        return results;
    }

    ScrapeCandidate fetchDetail(ScrapeCandidate candidate, String cookie) {
        String novelId = candidate.externalId();
        if (novelId == null || novelId.isBlank()) return candidate;

        try {
            String url = JJWXC_BOOK_URL + "?novelid=" + novelId;
            Document doc = Jsoup.connect(url)
                    .userAgent(getRandomUA())
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Referer", "https://www.jjwxc.net/")
                    .timeout(TIMEOUT_MS)
                    .cookie("cookie", cookie != null ? cookie : "")
                    .get();

            String title = candidate.title();
            String summary = null;
            String coverUrl = null;
            String author = candidate.authors() != null && !candidate.authors().isEmpty()
                    ? candidate.authors().get(0) : null;
            List<String> tags = new ArrayList<>();
            String completionStatus = null;

            Element titleEl = doc.selectFirst("h1, .novel_title, .book_title");
            if (titleEl != null) title = titleEl.text().trim();

            Element summaryEl = doc.selectFirst(".novel_intro, .book_intro, #novel_intro, .intro");
            if (summaryEl != null) summary = summaryEl.text().trim();

            Element coverEl = doc.selectFirst("img.novel_cover, .book_cover img, .novelimg img");
            if (coverEl != null) coverUrl = coverEl.attr("src");

            Elements tagEls = doc.select(".novel_tag a, .book_tag a, .tag_list a");
            for (Element tagEl : tagEls) {
                String tag = tagEl.text().trim();
                if (!tag.isBlank()) tags.add(tag);
            }

            Element statusEl = doc.selectFirst(".novel_status, .book_status, .novelinfo_status");
            if (statusEl != null) {
                String statusText = statusEl.text().trim();
                if (statusText.contains("连载")) completionStatus = "ongoing";
                else if (statusText.contains("完结")) completionStatus = "completed";
            }

            Map<String, String> extra = new HashMap<>(candidate.extraData());
            extra.put("jjwxcUrl", url);
            extra.put("jjwxcNovelId", novelId);
            if (completionStatus != null) extra.put("completionStatus", completionStatus);

            List<String> authorList = author != null ? List.of(author) : null;

            return new ScrapeCandidate("jjwxc", novelId, title, summary, coverUrl,
                    authorList, tags.isEmpty() ? null : tags, extra);

        } catch (Exception e) {
            log.warn("[JjwxcScraperNode] Detail fetch failed for novelId={}: {}", novelId, e.getMessage());
            return candidate;
        }
    }

    private void applyResult(TaskContext context, ScrapeCandidate result) {
        AssetDraft draft = context.getAssetDraft();

        if (result.title() != null && (draft.getTitle() == null || draft.getTitle().isBlank())) {
            draft.setTitle(result.title());
        }
        if (result.summary() != null && (draft.getSummary() == null || draft.getSummary().isBlank())) {
            draft.setSummary(result.summary());
        }
        if (result.coverUrl() != null && (draft.getCoverUrl() == null || draft.getCoverUrl().isBlank())) {
            draft.setCoverUrl(result.coverUrl());
        }
        if (result.authors() != null && !result.authors().isEmpty()) {
            draft.addCreator("作者", result.authors().get(0));
        }
        if (result.tags() != null) {
            for (String tag : result.tags()) {
                draft.addTag(tag);
            }
        }

        if (context.getDetailDraft() == null) {
            context.setDetailDraft(new BookDetailDraft());
        }
        if (context.getDetailDraft() instanceof BookDetailDraft bd) {
            Map<String, String> extra = result.extraData();
            if (extra != null) {
                String status = extra.get("completionStatus");
                if (status != null) bd.setCompletionStatus(status);
            }
        }

        if (result.externalId() != null) {
            Map<String, String> extData = new HashMap<>();
            extData.put("source", "jjwxc");
            extData.put("novelId", result.externalId());
            context.setPipelineData("jjwxcExternalId", extData);
        }
    }

    private String extractNovelId(String url) {
        if (url == null) return null;
        int idx = url.indexOf("novelid=");
        if (idx >= 0) {
            String sub = url.substring(idx + 8);
            int end = sub.indexOf('&');
            if (end >= 0) sub = sub.substring(0, end);
            return sub.trim();
        }
        return null;
    }

    private String getRandomUA() {
        return USER_AGENTS[new Random().nextInt(USER_AGENTS.length)];
    }

    private String cleanSearchQuery(String query) {
        if (query == null) return "";
        return query.replaceAll("[《》\\[\\]()（）]", " ").replaceAll("\\s+", " ").trim();
    }
}