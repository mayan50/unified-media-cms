package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import lombok.extern.slf4j.Slf4j;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 晋江搜索客户端。
 * <p>
 * 使用 wap 站 /assort 页面进行搜索（覆盖面广、100 条/页），
 * AJAX 接口作为 fallback（最多 5 条、部分书搜不到）。
 */
@Slf4j
public class JjwxcSearchClient {

    private static final String WAP_SEARCH_URL = "https://wap.jjwxc.net/assort";
    private static final String AJAX_SEARCH_URL = "https://www.jjwxc.net/search/search_ajax.php";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** wap 搜索结果行的正则：/book2/NOVELID>TITLE --- /wapauthor/AUTHORID>AUTHOR */
    private static final Pattern WAP_RESULT_PATTERN = Pattern.compile(
            "<a[^>]*href=\"/book2/(\\d+)\"[^>]*>([^<]+)</a>[^<]*---[^<]*<a[^>]*href=\"/wapauthor/(\\d+)\"[^>]*>([^<]+)</a>");

    private final JjwxcHttpClient httpClient;

    public JjwxcSearchClient(JjwxcHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    /**
     * 搜索作品，优先 wap，失败则 fallback 到 AJAX。
     * 结果按 externalId 去重（wap 搜索可能返回重复条目）。
     * 精确匹配优先：标题完全匹配的结果排在前面。
     *
     * @param title  作品名（必填）
     * @param author 作者名（可选，用于结果过滤）
     * @return 搜索结果列表（已去重，精确匹配优先）
     */
    public List<ScrapeCandidate> search(String title, String author) {
        List<ScrapeCandidate> results = searchViaWap(title, author);
        if (results.isEmpty()) {
            log.info("[JjwxcSearch] WAP search returned 0 results, falling back to AJAX");
            results = searchViaAjax(title, author);
        }
        // 按 externalId 去重（保留首次出现）
        Map<String, ScrapeCandidate> deduped = new LinkedHashMap<>();
        for (ScrapeCandidate c : results) {
            deduped.putIfAbsent(c.externalId(), c);
        }
        List<ScrapeCandidate> list = new ArrayList<>(deduped.values());
        if (list.size() < results.size()) {
            log.info("[JjwxcSearch] Deduplicated: {} → {} results", results.size(), list.size());
        }

        // 精确匹配优先排序：标题完全匹配的排在前面
        String normalizedTitle = normalizeTitle(title);
        list.sort((a, b) -> {
            boolean aExact = normalizedTitle.equals(normalizeTitle(a.title()));
            boolean bExact = normalizedTitle.equals(normalizeTitle(b.title()));
            if (aExact && !bExact) return -1;
            if (!aExact && bExact) return 1;
            return 0;
        });

        return list;
    }

    /** 标准化标题用于比较（去掉书名号、空格等） */
    private String normalizeTitle(String title) {
        if (title == null) return "";
        return title.replaceAll("[《》【】\\[\\]()（）\\s]", "").trim();
    }

    // ────────────────── wap 搜索（主力） ──────────────────

    private List<ScrapeCandidate> searchViaWap(String title, String author) {
        try {
            // wap 站搜索关键字需要 GBK 编码
            String encodedKeyword = URLEncoder.encode(title, Charset.forName("gbk"));
            String url = WAP_SEARCH_URL
                    + "?fw0=0&fbsj0=0&novelbefavoritedcount0=0&yc0=0&xx0=0&mainview0=0&sd0=0&lx0=0"
                    + "&collectiontypes=ors&notlikecollectiontypes=ors&bq=&removebq="
                    + "&searchkeywords=" + encodedKeyword;

            String html = httpClient.fetchHtml(url);
            List<ScrapeCandidate> results = parseWapResults(html, author);
            log.info("[JjwxcSearch] WAP search found {} results for '{}'", results.size(), title);
            return results;
        } catch (Exception e) {
            log.warn("[JjwxcSearch] WAP search failed: {}", e.getMessage());
            return List.of();
        }
    }

    List<ScrapeCandidate> parseWapResults(String html, String author) {
        List<ScrapeCandidate> results = new ArrayList<>();
        Matcher m = WAP_RESULT_PATTERN.matcher(html);
        while (m.find()) {
            String novelId = m.group(1);
            String novelName = m.group(2).trim();
            String authorId = m.group(3);
            String authorName = m.group(4).trim();

            if (!matchesAuthor(authorName, author)) continue;

            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("jjwxcNovelId", novelId);
            extra.put("authorId", authorId);

            results.add(new ScrapeCandidate(
                    "jjwxc", novelId, novelName, null, null,
                    List.of(authorName), null, extra));
        }
        return results;
    }

    // ────────────────── AJAX 搜索（fallback） ──────────────────

    private List<ScrapeCandidate> searchViaAjax(String title, String author) {
        try {
            String url = AJAX_SEARCH_URL
                    + "?action=search&keywords=" + URLEncoder.encode(title, StandardCharsets.UTF_8)
                    + "&type=1&version=1&getfull=1";

            String json = httpClient.fetchJson(url);
            List<ScrapeCandidate> results = parseAjaxResults(json, author);
            log.info("[JjwxcSearch] AJAX search found {} results for '{}'", results.size(), title);
            return results;
        } catch (Exception e) {
            log.warn("[JjwxcSearch] AJAX search failed: {}", e.getMessage());
            return List.of();
        }
    }

    List<ScrapeCandidate> parseAjaxResults(String json, String author) {
        List<ScrapeCandidate> results = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.path("status").asInt(0) != 200) return results;

            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) return results;

            for (JsonNode item : data) {
                String novelId = item.path("novelid").asText(null);
                String novelName = item.path("novelname").asText(null);
                String authorName = item.path("authorname").asText(null);
                String authorId = item.path("authorid").asText(null);

                if (novelId == null || novelName == null) continue;
                if (!matchesAuthor(authorName, author)) continue;

                Map<String, String> extra = new LinkedHashMap<>();
                extra.put("jjwxcNovelId", novelId);
                extra.put("authorId", authorId != null ? authorId : "");

                results.add(new ScrapeCandidate(
                        "jjwxc", novelId, novelName, null, null,
                        authorName != null ? List.of(authorName) : null, null, extra));
            }
        } catch (Exception e) {
            log.warn("[JjwxcSearch] AJAX parse failed: {}", e.getMessage());
        }
        return results;
    }

    // ────────────────── 工具方法 ──────────────────

    /**
     * 判断搜索结果中的作者名是否与目标作者匹配（模糊匹配）。
     * 任一方包含对方即视为匹配；目标作者为空则不过滤。
     */
    private boolean matchesAuthor(String resultAuthor, String targetAuthor) {
        if (targetAuthor == null || targetAuthor.isBlank()) return true;
        if (resultAuthor == null) return false;
        return resultAuthor.contains(targetAuthor) || targetAuthor.contains(resultAuthor);
    }
}
