package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient.DetailResult;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.MergedDetail;
import java.math.BigDecimal;
import java.util.*;

/** Maps source data without execution context, ports, or persistence side effects. */
public final class JjwxcMetadataMapper {
    private JjwxcMetadataMapper() {}
    public static Map<String, FieldValue> fields(DetailResult result) {
        ScrapeCandidate candidate = result.getCandidate();
        MergedDetail detail = result.getDetail();
        Map<String, FieldValue> fields = new LinkedHashMap<>();

        if (candidate.title() != null && !candidate.title().isBlank()) {
            // PLUGIN-03B.1 六.4：自动来源绝不替用户创建永久锁 —— 普通 FieldValue + confidence
            fields.put("title", FieldValue.of(candidate.title(), Confidence.HIGH));
        }
        if (candidate.summary() != null && !candidate.summary().isBlank()) {
            fields.put("summary", FieldValue.of(candidate.summary(), Confidence.HIGH));
        }
        if (detail.getOneLineSummary() != null && !detail.getOneLineSummary().isBlank()) {
            fields.put("tagline", FieldValue.of(detail.getOneLineSummary(), Confidence.MEDIUM));
        }
        if (candidate.authors() != null && !candidate.authors().isEmpty()
                && candidate.authors().get(0) != null && !candidate.authors().get(0).isBlank()) {
            fields.put("author", FieldValue.of(candidate.authors().get(0), Confidence.HIGH));
        }
        if (candidate.tags() != null && !candidate.tags().isEmpty()) {
            fields.put("tags", FieldValue.of(new ArrayList<>(candidate.tags()), Confidence.MEDIUM));
        }
        if (detail.getGenre() != null && !detail.getGenre().isBlank()) {
            List<String> cats = new ArrayList<>();
            for (String part : detail.getGenre().split("[-\u2014]")) {
                if (!part.isBlank()) cats.add(part.trim());
            }
            if (!cats.isEmpty()) fields.put("categories", FieldValue.of(cats, Confidence.MEDIUM));
        }
        if (detail.getPublishDate() != null && detail.getPublishDate().length() >= 4) {
            try {
                int year = Integer.parseInt(detail.getPublishDate().substring(0, 4));
                if (year >= 1900 && year <= 2100) {
                    fields.put("publishYear", FieldValue.of(year, Confidence.MEDIUM));
                    fields.put("publishedDate", FieldValue.of(detail.getPublishDate(), Confidence.MEDIUM));
                }
            } catch (NumberFormatException ignored) {}
        }
        if (detail.getCompletionStatus() != null && !detail.getCompletionStatus().isBlank()) {
            fields.put("completionStatus", FieldValue.of(detail.getCompletionStatus(), Confidence.MEDIUM));
        }
        if (detail.getWordCount() != null) {
            fields.put("wordCount", FieldValue.of(detail.getWordCount(), Confidence.MEDIUM));
        }
        if (detail.getRating() != null) {
            fields.put("rating", FieldValue.of(BigDecimal.valueOf(detail.getRating()), Confidence.MEDIUM));
        }
        if (detail.getSeriesName() != null && !detail.getSeriesName().isBlank()) {
            fields.put("seriesName", FieldValue.of(detail.getSeriesName(), Confidence.MEDIUM));
        }
        // PLUGIN-03B.1 七：来源 scoped 类型化复杂字段（不压成标量）
        if (candidate.externalId() != null && !candidate.externalId().isBlank()) {
            fields.put("externalIds", FieldValue.of(List.of(Map.of(
                    "source", "jjwxc",
                    "identifier", candidate.externalId(),
                    "url", "https://www.jjwxc.net/onebook.php?novelid=" + candidate.externalId())),
                    Confidence.HIGH));
            // 出版社为第一方固定值（晋江官网），语言为中文站点固定值
            fields.put("publisher", FieldValue.of("晋江文学城", Confidence.HIGH));
            fields.put("language", FieldValue.of("zh-CN", Confidence.HIGH));
        }
        // 角色（主角/配角，source=jjwxc）
        List<Map<String, Object>> characters = new ArrayList<>();
        if (detail.getMainCharacters() != null && !detail.getMainCharacters().isBlank()) {
            for (String name : detail.getMainCharacters().split("[，,、]")) {
                if (!name.isBlank()) characters.add(Map.of("name", name.trim(), "role", "PROTAGONIST", "source", "jjwxc"));
            }
        }
        if (detail.getSupportingCharacters() != null && !detail.getSupportingCharacters().isBlank()) {
            for (String name : detail.getSupportingCharacters().split("[，,、]")) {
                if (!name.isBlank()) characters.add(Map.of("name", name.trim(), "role", "SUPPORTING", "source", "jjwxc"));
            }
        }
        if (!characters.isEmpty()) {
            fields.put("characters", FieldValue.of(characters, Confidence.MEDIUM));
        }
        // 评论（score*2 → rating10 十分制）
        if (!detail.getReviews().isEmpty()) {
            List<Map<String, Object>> reviews = new ArrayList<>();
            for (MergedDetail.ReviewItem review : detail.getReviews()) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("author", review.getNickname());
                if (review.getAvatarUrl() != null) r.put("avatarUrl", review.getAvatarUrl());
                r.put("rating10", review.getScore() * 2);
                if (review.getComment() != null) r.put("comment", review.getComment());
                r.put("source", "jjwxc");
                reviews.add(r);
            }
            fields.put("reviews", FieldValue.of(reviews, Confidence.MEDIUM));
        }
        // 评分（source/score/scale/count 显式）
        if (detail.getRating() != null) {
            fields.put("ratings", FieldValue.of(List.of(Map.of(
                    "sourcePlatform", "jjwxc",
                    "value", detail.getRating(),
                    "maxValue", 10.0,
                    "count", detail.getRatingCount() != null ? detail.getRatingCount().longValue() : 0L)),
                    Confidence.MEDIUM));
        }

        return Collections.unmodifiableMap(fields);
    }
}
