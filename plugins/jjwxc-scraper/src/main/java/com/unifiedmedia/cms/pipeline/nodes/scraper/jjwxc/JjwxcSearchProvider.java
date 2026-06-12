package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcHttpClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcSearchClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient.DetailResult;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.MergedDetail;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import org.pf4j.Extension;

import java.math.BigDecimal;
import java.util.*;

@Extension
public class JjwxcSearchProvider implements ScraperSearchProvider {

    /** 搜索阶段最多获取详情的结果数（避免过多请求） */
    private static final int MAX_DETAIL_FETCH = 5;

    @Override
    public String getSource() {
        return "jjwxc";
    }

    @Override
    public String getLabel() {
        return "晋江文学城";
    }

    @Override
    public Set<String> getSupportedMediaTypes() {
        return Set.of("Book");
    }

    @Override
    public List<SearchFieldDef> getSearchFields() {
        return List.of(
                new SearchFieldDef("title", "作品名称", SearchFieldDef.FieldType.TEXT, true, "输入小说名称"),
                new SearchFieldDef("author", "作者", SearchFieldDef.FieldType.TEXT, false, "输入作者名（可选）")
        );
    }

    @Override
    public List<ScraperSearchResult> search(ScraperSearchRequest request) {
        String title = request.getTitle() != null ? request.getTitle() : request.getQuery();
        String author = request.getAuthor();

        if (title == null || title.isBlank()) return List.of();

        JjwxcHttpClient httpClient = new JjwxcHttpClient();
        JjwxcSearchClient searchClient = new JjwxcSearchClient(httpClient);
        JjwxcDetailClient detailClient = new JjwxcDetailClient(httpClient);

        List<ScrapeCandidate> candidates = searchClient.search(title, author);

        // 精确匹配优先排序后，只对前 MAX_DETAIL_FETCH 个结果获取详情
        List<ScraperSearchResult> results = new ArrayList<>();
        int fetched = 0;
        for (ScrapeCandidate c : candidates) {
            if (fetched >= MAX_DETAIL_FETCH) {
                // 超过限制的只返回基本信息，不获取详情
                AssetDraft basicDraft = new AssetDraft();
                basicDraft.setTitle(c.title());
                if (c.authors() != null) {
                    for (String a : c.authors()) {
                        basicDraft.addCreator(CreatorRole.AUTHOR, a);
                    }
                }
                if (c.tags() != null) {
                    for (String t : c.tags()) {
                        basicDraft.addTag(t);
                    }
                }
                results.add(new ScraperSearchResult(
                        "jjwxc", c.externalId(),
                        "https://www.jjwxc.net/onebook.php?novelid=" + c.externalId(),
                        basicDraft, null, c.extraData()));
                continue;
            }

            DetailResult detailResult = detailClient.fetchDetail(c);
            ScrapeCandidate enriched = detailResult.getCandidate();
            MergedDetail detail = detailResult.getDetail();

            // ── AssetDraft ──
            AssetDraft assetDraft = new AssetDraft();
            assetDraft.setTitle(enriched.title());
            assetDraft.setSummary(enriched.summary());
            assetDraft.setCoverUrl(enriched.coverUrl());
            // 一句话简介 → tagline
            if (detail.getOneLineSummary() != null) {
                assetDraft.setTagline(detail.getOneLineSummary());
            }
            if (enriched.authors() != null) {
                for (String a : enriched.authors()) {
                    assetDraft.addCreator(CreatorRole.AUTHOR, a);
                }
            }
            if (enriched.tags() != null) {
                for (String t : enriched.tags()) {
                    assetDraft.addTag(t);
                }
            }

            // genre（如"原创-言情-近代现代-爱情"）拆分后作为分类存入 categories
            if (detail.getGenre() != null) {
                for (String part : detail.getGenre().split("[-—]")) {
                    assetDraft.addCategory(part.trim());
                }
            }

            // 角色 → pendingCharacters
            if (detail.getMainCharacters() != null) {
                for (String name : detail.getMainCharacters().split("[，,、]")) {
                    assetDraft.addCharacter(name.trim(), "PROTAGONIST", "jjwxc");
                }
            }
            if (detail.getSupportingCharacters() != null) {
                for (String name : detail.getSupportingCharacters().split("[，,、]")) {
                    assetDraft.addCharacter(name.trim(), "SUPPORTING", "jjwxc");
                }
            }

            // 评论 → pendingReviews
            for (MergedDetail.ReviewItem review : detail.getReviews()) {
                int rating10 = review.getScore() * 2;
                assetDraft.addReview(
                        review.getNickname(),
                        review.getAvatarUrl(),
                        rating10,
                        review.getComment(),
                        "jjwxc"
                );
            }

            // 评分 → pendingRatings
            if (detail.getRating() != null) {
                assetDraft.addRating("jjwxc", detail.getRating(), 10.0,
                        detail.getRatingCount() != null ? detail.getRatingCount().longValue() : 0L);
            }

            // publishYear 从 publishDate 提取
            if (detail.getPublishDate() != null && detail.getPublishDate().length() >= 4) {
                try {
                    int year = Integer.parseInt(detail.getPublishDate().substring(0, 4));
                    if (year >= 1900 && year <= 2100) {
                        assetDraft.setPublishYear(year);
                    }
                } catch (NumberFormatException ignored) {}
            }

            // ── 外部 ID → pendingExternalIds ──
            if (enriched.externalId() != null) {
                String pcUrl = "https://www.jjwxc.net/onebook.php?novelid=" + enriched.externalId();
                assetDraft.addExternalId("jjwxc", enriched.externalId(), pcUrl);
            }

            // ── BookDetailDraft ──
            BookDetailDraft detailDraft = new BookDetailDraft();
            if (detail.getCompletionStatus() != null) {
                detailDraft.setCompletionStatus(detail.getCompletionStatus());
            }
            if (detail.getWordCount() != null) {
                detailDraft.setWordCount(detail.getWordCount());
            }
            if (detail.getRating() != null) {
                detailDraft.setRating(BigDecimal.valueOf(detail.getRating()));
            }
            if (detail.getPublishDate() != null) {
                detailDraft.setPublishedDate(detail.getPublishDate());
            }
            if (detail.getSeriesName() != null) {
                detailDraft.setSeriesName(detail.getSeriesName());
            }
            detailDraft.setPublisher("晋江文学城");
            detailDraft.setLanguage("zh-CN");

            // 源站特色字段 → extraData
            Map<String, Object> extraData = new LinkedHashMap<>();
            if (detail.getSigningStatus() != null) extraData.put("signingStatus", detail.getSigningStatus());
            if (detail.getPerspective() != null) extraData.put("perspective", detail.getPerspective());
            if (detail.getTheme() != null) extraData.put("theme", detail.getTheme());
            if (!extraData.isEmpty()) {
                detailDraft.setExtraData(extraData);
            }

            // ── 构建 ScraperSearchResult ──
            String externalUrl = "https://www.jjwxc.net/onebook.php?novelid=" + enriched.externalId();

            results.add(new ScraperSearchResult(
                    "jjwxc",
                    enriched.externalId(),
                    externalUrl,
                    assetDraft,
                    detailDraft,
                    enriched.extraData()
            ));
            fetched++;
        }
        return results;
    }
}
