package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.PcDetailParser;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.WapDetailParser;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.MergedDetail;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

/**
 * 晋江详情获取客户端。
 * <p>
 * 合并三个数据源：
 * <ul>
 *   <li>PC 详情页 — 封面图、连载开始日期</li>
 *   <li>wap 详情页 — 一句话简介、主角配角、签约状态</li>
 *   <li>评分 JSONP 接口 — 评分、评分人数、评论列表</li>
 * </ul>
 * <p>
 * extraData 仅存放源站特有字段（URL、主角配角、签约状态等），
 * 标准字段（评分、字数、完结状态、一句话简介→tagline、genre→categories等）
 * 由调用方写入 AssetDraft / BookDetailDraft。
 */
@Slf4j
public class JjwxcDetailClient {

    private static final String PC_BOOK_URL = "https://www.jjwxc.net/onebook.php";
    private static final String WAP_BOOK_URL = "https://wap.jjwxc.net/book2";
    private static final String REVIEW_URL = "https://www.jjwxc.net/novelreview.php";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 评论最大条数（取精评，避免过多） */
    private static final int MAX_REVIEWS = 5;

    private final JjwxcHttpClient httpClient;

    public JjwxcDetailClient(JjwxcHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    /**
     * 详情获取结果：同时提供 ScrapeCandidate 和 MergedDetail。
     * <p>
     * ScrapeCandidate 用于通用流程（搜索结果展示等），
     * MergedDetail 用于写入标准 Draft 字段（评分、评论等）。
     */
    public static class DetailResult {
        private final ScrapeCandidate candidate;
        private final MergedDetail detail;

        public DetailResult(ScrapeCandidate candidate, MergedDetail detail) {
            this.candidate = candidate;
            this.detail = detail;
        }

        public ScrapeCandidate getCandidate() { return candidate; }
        public MergedDetail getDetail() { return detail; }
    }

    /**
     * 获取作品详情，合并 PC + wap + 评分 三源数据。
     * 返回 DetailResult，同时包含 ScrapeCandidate 和 MergedDetail。
     */
    public DetailResult fetchDetail(ScrapeCandidate candidate) {
        String novelId = candidate.externalId();
        if (novelId == null || novelId.isBlank()) {
            return new DetailResult(candidate, new MergedDetail());
        }

        MergedDetail detail = new MergedDetail();

        // 1. PC 详情页（封面 + 连载日期）
        try {
            String pcUrl = PC_BOOK_URL + "?novelid=" + novelId;
            String pcHtml = httpClient.fetchHtml(pcUrl);
            PcDetailParser.parse(pcHtml, detail);
        } catch (Exception e) {
            log.warn("[JjwxcDetail] PC detail fetch failed for novelId={}: {}", novelId, e.getMessage());
        }

        // 2. wap 详情页（一句话简介 + 主角配角等）
        try {
            String wapUrl = WAP_BOOK_URL + "/" + novelId;
            String wapHtml = httpClient.fetchHtml(wapUrl);
            WapDetailParser.parse(wapHtml, detail);
        } catch (Exception e) {
            log.warn("[JjwxcDetail] WAP detail fetch failed for novelId={}: {}", novelId, e.getMessage());
        }

        // 3. 评分 JSONP 接口（评分 + 评论）
        try {
            fetchReview(novelId, detail);
        } catch (Exception e) {
            log.warn("[JjwxcDetail] Review fetch failed for novelId={}: {}", novelId, e.getMessage());
        }

        // 4. extraData — 仅保留源站特有且值得持久化的字段
        // URL/ID 已通过 pendingExternalIds 写入 external_ids 表，不再存 extraData
        // 主角/配角 → 待建角色表后迁移
        // signed → 暂不持久化

        // 5. 合并数据，构建 ScrapeCandidate
        String title = firstNonBlank(detail.getTitle(), candidate.title());
        String summary = firstNonBlank(detail.getSummary(), candidate.summary());
        String coverUrl = firstNonBlank(detail.getCoverUrl(), candidate.coverUrl());
        List<String> authors = firstNonEmpty(detail.getAuthors(), candidate.authors());
        List<String> tags = firstNonEmpty(detail.getTags(), candidate.tags());

        ScrapeCandidate merged = new ScrapeCandidate("jjwxc", novelId, title, summary, coverUrl,
                authors, tags, detail.getExtra());

        return new DetailResult(merged, detail);
    }

    // ────────────────── 评分获取 ──────────────────

    private void fetchReview(String novelId, MergedDetail detail) throws Exception {
        String url = REVIEW_URL + "?action=getByNovelid&novelid=" + novelId + "&callback=novelreviewCallback";
        String jsonp = httpClient.fetchJson(url);

        // 去掉 JSONP 包装：novelreviewCallback({...})
        int start = jsonp.indexOf('(');
        int end = jsonp.lastIndexOf(')');
        if (start < 0 || end < 0 || end <= start) return;

        String json = jsonp.substring(start + 1, end);
        JsonNode root = MAPPER.readTree(json);

        if (root.path("status").asInt(0) != 200) return;

        JsonNode scoreData = root.path("data").path("scoreData");

        // 评分
        String avgScore = scoreData.path("avgscore").asText(null);
        if (avgScore != null) {
            try {
                detail.setRating(Double.parseDouble(avgScore));
            } catch (NumberFormatException ignored) {}
        }

        // 评分人数
        String num = scoreData.path("num").asText(null);
        if (num != null) {
            try {
                detail.setRatingCount(Integer.parseInt(num));
            } catch (NumberFormatException ignored) {}
        }

        // 评论列表 — 最多取 MAX_REVIEWS 条，跳过空评论
        JsonNode reviewList = root.path("data").path("novelReviewList");
        if (reviewList.isArray()) {
            int count = 0;
            for (JsonNode item : reviewList) {
                if (count >= MAX_REVIEWS) break;

                String nickname = item.path("nickname").asText("");
                int score = item.path("truescore").asInt(0);
                // 优先用 filted 版本（已去掉表情图片HTML）
                String comment = item.path("commentbody_filted").asText(null);
                if (comment == null || comment.isBlank()) {
                    comment = item.path("commentbody").asText(null);
                }
                String date = item.path("dateline").asText(null);
                String avatarUrl = item.path("user_cover").asText(null);

                // 跳过空评论（只有表情没有文字的价值低）
                if (comment == null || comment.isBlank()) continue;

                detail.addReview(new MergedDetail.ReviewItem(nickname, score, comment, date, avatarUrl));
                count++;
            }
        }
    }

    // ────────────────── 工具 ──────────────────

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : b;
    }

    private static List<String> firstNonEmpty(List<String> a, List<String> b) {
        return (a != null && !a.isEmpty()) ? a : b;
    }
}
