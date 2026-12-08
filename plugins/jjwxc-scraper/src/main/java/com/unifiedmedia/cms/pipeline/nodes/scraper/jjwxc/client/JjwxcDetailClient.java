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
    private final com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cache;

    public JjwxcDetailClient(JjwxcHttpClient httpClient) {
        this(httpClient, com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none());
    }
    public JjwxcDetailClient(JjwxcHttpClient httpClient, com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cache) {
        this.httpClient = httpClient;
        this.cache = java.util.Objects.requireNonNull(cache);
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
        private final boolean complete;
        private final List<String> warnings;

        public DetailResult(ScrapeCandidate candidate, MergedDetail detail) {
            this(candidate, detail, false);
        }
        public DetailResult(ScrapeCandidate candidate, MergedDetail detail, boolean complete) {
            this(candidate,detail,complete,List.of());
        }
        public DetailResult(ScrapeCandidate candidate, MergedDetail detail, boolean complete,List<String> warnings) {
            this.candidate = candidate;
            this.detail = detail;
            this.complete = complete;
            this.warnings=List.copyOf(warnings);
        }

        public ScrapeCandidate getCandidate() { return candidate; }
        public MergedDetail getDetail() { return detail; }
        public boolean isComplete() { return complete; }
        public List<String> getWarnings() {return warnings;}
    }
    // 缓存源站详情本体，不缓存调用者搜索种子的 fallback（否则相同 ID 不同种子会串数据）。
    public record CachedDetail(MergedDetail detail, boolean complete,List<String> warnings) {
        public CachedDetail {warnings=warnings==null?List.of():List.copyOf(warnings);}
    }
    private static final ObjectMapper DETAIL_MAPPER = new ObjectMapper()
            .setVisibility(com.fasterxml.jackson.annotation.PropertyAccessor.ALL, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE)
            .setVisibility(com.fasterxml.jackson.annotation.PropertyAccessor.FIELD, com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.ANY);

    /**
     * 获取作品详情，合并 PC + wap + 评分 三源数据。
     * 返回 DetailResult，同时包含 ScrapeCandidate 和 MergedDetail。
     */
    public DetailResult fetchDetail(ScrapeCandidate candidate) {
        if (httpClient.hasAuthentication()) return fetchDetailUncached(candidate);
        com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.Lookup lookup;
        try {
            String label = firstNonBlank(candidate.title(), "晋江作品详情");
            lookup = new com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.Lookup("jjwxc", "detail", "jjwxc-detail-3",
                    Map.of("novelId", candidate.externalId()), label);
        } catch (IllegalArgumentException | NullPointerException e) { return fetchDetailUncached(candidate); }
        CachedDetail loaded = cache.getOrLoad(lookup, com.unifiedmedia.cms.pipeline.spi.MetadataJsonCodecs.<CachedDetail>of(
                DETAIL_MAPPER::writeValueAsString,
                json -> DETAIL_MAPPER.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<CachedDetail>() {}),
                value -> value.complete() && value.detail().getTitle() != null
                        && !value.detail().getTitle().isBlank()),
                () -> { var result = fetchDetailUncached(candidate); return new CachedDetail(result.getDetail(), result.isComplete(),result.getWarnings()); });
        MergedDetail detail = loaded.detail();
        return new DetailResult(new ScrapeCandidate("jjwxc", candidate.externalId(),
                firstNonBlank(detail.getTitle(), candidate.title()), firstNonBlank(detail.getSummary(), candidate.summary()),
                firstNonBlank(detail.getCoverUrl(), candidate.coverUrl()), firstNonEmpty(detail.getAuthors(), candidate.authors()),
                firstNonEmpty(detail.getTags(), candidate.tags()), detail.getExtra()), detail, loaded.complete(),loaded.warnings());
    }

    private DetailResult fetchDetailUncached(ScrapeCandidate candidate) {
        String novelId = candidate.externalId();
        if (novelId == null || novelId.isBlank()) {
            return new DetailResult(candidate, new MergedDetail());
        }

        MergedDetail detail = new MergedDetail();
        boolean complete = true;
        int coreResponses=0;
        var warnings=new ArrayList<String>();
        com.unifiedmedia.cms.pipeline.spi.MetadataSourceException firstFailure=null;

        // 1. PC 详情页（封面 + 连载日期）
        try {
            String pcUrl = PC_BOOK_URL + "?novelid=" + novelId;
            String pcHtml = httpClient.fetchHtml(pcUrl);
            PcDetailParser.parse(pcHtml, detail);
            coreResponses++;
        } catch (Exception e) {
            firstFailure=safeFailure(e);
            if(!firstFailure.retryable()) throw firstFailure;
            warnings.add("PC详情："+firstFailure.getMessage());
            complete = false;
            log.warn("[JjwxcDetail] PC detail fetch failed: {}", e.getClass().getSimpleName());
        }

        // 2. wap 详情页（一句话简介 + 主角配角等）
        try {
            String wapUrl = WAP_BOOK_URL + "/" + novelId;
            String wapHtml = httpClient.fetchHtml(wapUrl);
            WapDetailParser.parse(wapHtml, detail);
            coreResponses++;
        } catch (Exception e) {
            var failure=safeFailure(e);
            if(!failure.retryable()) throw failure;
            if(firstFailure==null) firstFailure=failure;
            warnings.add("手机版详情："+failure.getMessage());
            complete = false;
            log.warn("[JjwxcDetail] WAP detail fetch failed: {}", e.getClass().getSimpleName());
        }

        if(coreResponses==0) throw firstFailure;

        // 3. 评分 JSONP 接口（评分 + 评论）
        try {
            fetchReview(novelId, detail);
        } catch (Exception e) {
            var failure=safeFailure(e);
            if(failure.getReason()==com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INTERRUPTED) throw failure;
            warnings.add("评分与评论："+failure.getMessage());
            complete = false;
            log.warn("[JjwxcDetail] Review fetch failed: {}", e.getClass().getSimpleName());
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

        return new DetailResult(merged, detail, complete,warnings);
    }

    private static com.unifiedmedia.cms.pipeline.spi.MetadataSourceException safeFailure(Exception failure) {
        if(failure instanceof InterruptedException || Thread.currentThread().isInterrupted()) {
            Thread.currentThread().interrupt();
            return new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INTERRUPTED);
        }
        if(failure instanceof com.unifiedmedia.cms.pipeline.spi.MetadataSourceException typed) return typed;
        return new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(failure instanceof java.net.SocketTimeoutException
                ?com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT
                :com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.REQUEST_FAILED);
    }

    // ────────────────── 评分获取 ──────────────────

    private void fetchReview(String novelId, MergedDetail detail) throws Exception {
        String url = REVIEW_URL + "?action=getByNovelid&novelid=" + novelId + "&callback=novelreviewCallback";
        String jsonp = httpClient.fetchJson(url);

        // 去掉 JSONP 包装：novelreviewCallback({...})
        int start = jsonp.indexOf('(');
        int end = jsonp.lastIndexOf(')');
        if (start < 0 || end < 0 || end <= start) throw new IllegalStateException("评分来源响应不完整");

        String json = jsonp.substring(start + 1, end);
        JsonNode root = MAPPER.readTree(json);

        if (root.path("status").asInt(0) != 200) throw new IllegalStateException("评分来源响应失败");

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
