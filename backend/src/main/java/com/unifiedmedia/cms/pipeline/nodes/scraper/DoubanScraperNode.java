package com.unifiedmedia.cms.pipeline.nodes.scraper;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.SocketTimeoutException;
import java.util.Locale;
import java.net.URLEncoder;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.*;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.Locale;

@Slf4j
@NodeDef(name = "DoubanScraperNode", label = "豆瓣刮削", icon = "🌐", type = NodeType.PROCESSING, description = "从豆瓣自动补全图书元数据和封面图", category = NodeCategory.SCRAPER)
public class DoubanScraperNode extends BaseProcessingNode implements EntityDataOperator {

    private static final String DOUBAN_SEARCH_URL = "https://search.douban.com/book/subject_search";
    private static final int MAX_CANDIDATES = 5;
    private static final int TIMEOUT_MS = 15000;

    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Safari/537.36";

    public DoubanScraperNode() {
        super("DoubanScraperNode", "豆瓣刮削", "🌐",
                "从豆瓣自动补全图书元数据和封面图",
                List.of(
                        ConfigFieldDef.text("cookie", "Cookie", "可选：豆瓣登录后的 Cookie，绕过反爬限制")
                ),
                List.of());
    }

    @Override
    public boolean canExecute(TaskContext context) {
        AssetDraft draft = context.getAssetDraft();
        if (draft == null || draft.getTitle() == null || draft.getTitle().isBlank()) {
            return false;
        }
        // 手动裁决后跳过刮削节点（用户已通过 /scrape/apply 应用数据，不需要再搜）
        if (draft.isManualOverride()) {
            log.debug("[DoubanScraperNode] Skipping: manualOverride=true (user already applied scrape result)");
            return false;
        }
        return true;
    }

    @Override
    public void execute(TaskContext context) throws Exception {
        String originalTitle = context.getAssetDraft().getTitle();
        String cleanTitle = cleanSearchQuery(originalTitle);

        log.info("[DoubanScraperNode] Scraping douban for: {} (cleaned: {})", originalTitle, cleanTitle);

        String cookie = context.getPipelineData("cookie", String.class);
        List<ScrapeCandidate> candidates = scrapeDouban(cleanTitle, cookie);

        if (candidates.isEmpty()) {
            context.addLog("warn", "豆瓣搜索: '" + cleanTitle + "' → 无结果或抓取失败");
            log.warn("[DoubanScraperNode] No results found or blocked by anti-spider for: {}", cleanTitle);
            return;
        }

        if (candidates.size() == 1) {
            ScrapeCandidate selected = candidates.get(0);
            context.setPipelineData(PipelineKeys.SELECTED_RESULT, selected);
            applyResult(context, selected);
            context.addLog("ok", "豆瓣搜索: '" + cleanTitle + "' → 1个结果, 标题=" + selected.title());
            return;
        }

        throw new ArbitrationRequiredException(getNodeName(),
                "找到 " + candidates.size() + " 个候选结果: " + cleanTitle,
                Map.of("aiSuggestion", Map.of("title", originalTitle,
                        "author", context.getAssetDraft().getCurrentCreators().getOrDefault(CreatorRole.AUTHOR, List.of()).stream().findFirst().orElse(null)),
                       "candidates", candidates));
    }

    private List<ScrapeCandidate> scrapeDouban(String title, String cookie) {
        List<ScrapeCandidate> results = new ArrayList<>(MAX_CANDIDATES);
        try {
            String url = DOUBAN_SEARCH_URL + "?search_text=" + URLEncoder.encode(title, StandardCharsets.UTF_8) + "&cat=1001";
            if (cookie == null || cookie.isBlank()) {
                cookie = "bid=" + generateRandomBid();
            }

            Document doc = Jsoup.connect(url)
                    .userAgent(DEFAULT_USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Cookie", cookie)
                    .timeout(TIMEOUT_MS)
                    .get();

            Elements items = doc.select(".item-root");

            for (int i = 0; i < Math.min(items.size(), MAX_CANDIDATES); i++) {
                Element item = items.get(i);

                String bookTitle = Optional.ofNullable(item.selectFirst(".title-text"))
                        .map(Element::text).map(String::trim).orElse(null);
                String doubanUrl = Optional.ofNullable(item.selectFirst("a.title-text"))
                        .map(e -> e.attr("href")).orElse(null);
                String coverUrl = Optional.ofNullable(item.selectFirst("img.cover"))
                        .map(e -> e.attr("src")).orElse(null);

                if (bookTitle == null && doubanUrl == null) continue;

                // 从 URL 提取豆瓣 subject ID
                String doubanId = null;
                if (doubanUrl != null) {
                    int idx = doubanUrl.lastIndexOf('/');
                    if (idx > 0) doubanId = doubanUrl.substring(idx + 1);
                }

                results.add(new ScrapeCandidate("douban", doubanId, bookTitle, null, coverUrl, null, null, Map.of()));
            }
        } catch (HttpStatusException e) {
            log.error("[DoubanScraperNode] HTTP Error {}: Possibly blocked. URL: {}", e.getStatusCode(), e.getUrl());
        } catch (SocketTimeoutException e) {
            log.error("[DoubanScraperNode] Connection timeout after {}ms", TIMEOUT_MS);
        } catch (Exception e) {
            log.error("[DoubanScraperNode] Scraping failed unexpectedly", e);
        }
        return results;
    }

    private void applyResult(TaskContext context, ScrapeCandidate result) {
        AssetDraft draft = context.getAssetDraft();

        if (result.title() != null && (draft.getTitle() == null || draft.getTitle().isBlank())) {
            draft.setTitle(result.title());
        }

        // 封面：产出 VfsSaveCommand，由引擎统一下载落盘
        if (result.coverUrl() != null && !result.coverUrl().isBlank()
                && (draft.getCoverUrl() == null || draft.getCoverUrl().isBlank())) {
            draft.setCoverUrl(result.coverUrl());
            // 图片命名统一用 cover-{6位随机hex} 格式，后缀由 HttpTransferStrategy Tika 推断
            context.addCommand(VfsSaveCommand.fromUri(
                    result.coverUrl(),
                    MediaCategory.BOOK,
                    AssetRole.COVER,
                    TargetEntityType.ASSET_ATTACHMENT,
                    generateCoverFileName()
            ));
        }

        // 外部 ID
        if (result.externalId() != null) {
            String doubanUrl = "https://book.douban.com/subject/" + result.externalId();
            draft.addExternalId("douban", result.externalId(), doubanUrl);
        }
    }

    /**
     * 生成封面标准化文件名：cover-{6位随机hex}
     * 后缀由 HttpTransferStrategy 下载后通过 Tika 推断填入 relativePath。
     */
    private String generateCoverFileName() {
        String hex = Integer.toHexString(ThreadLocalRandom.current().nextInt() & 0xFFFFFF).toLowerCase(Locale.ROOT);
        while (hex.length() < 6) hex = "0" + hex;
        return "cover-" + hex;
    }

    private String generateRandomBid() {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder();
        Random rnd = new Random();
        for (int i = 0; i < 11; i++) {
            sb.append(chars.charAt(rnd.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private String cleanSearchQuery(String query) {
        if (query == null) return "";
        return query.replaceAll("[《》\\[\\]()（）]", " ").replaceAll("\\s+", " ").trim();
    }
}
