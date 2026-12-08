package com.unifiedmedia.cms.pipeline.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;

import java.util.List;
import java.util.Map;

/**
 * PLUGIN-03B.1 二：类型化来源裁决请求（纯内核，无 Spring/JPA/PF4J 依赖）。
 *
 * <p>来源元数据提供者歧义时抛出的裁决控制流载荷 —— 明确携带 {@code sourceId}，
 * 由生产生命周期自动落库（来源级裁决状态机）。<b>安全边界</b>：只承载安全查询摘要、
 * 候选数量与非敏感推荐信息；原始 Cookie/Authorization/完整 URL/绝对路径/响应正文
 * 与任意 {@code Object payload} 不得进入本类型，更不得进入持久化状态。
 *
 * @param sourceId       来源标识（jjwxc / douban …；格式校验由状态机负责）
 * @param safeQueryTitle 查询摘要（脱敏后的标题；可空）
 * @param safeQueryAuthor 查询摘要（脱敏后的作者；可空）
 * @param candidateCount 候选数量（非负）
 * @param recommendations 非敏感推荐信息（如候选标题列表，已脱敏；不可变）
 * @param matchReason    共用匹配器的待决原因；旧调用可以为空，不承载原始错误或正文
 */
public record SourceArbitrationRequest(
        String sourceId,
        String safeQueryTitle,
        String safeQueryAuthor,
        int candidateCount,
        List<String> recommendations,
        TitleMatchUtil.MatchReason matchReason,
        List<CandidateSummary> candidates) {

    /** 安全的已核对候选摘要（仅含题名/作者/版本/外部ID/书目字段/脱敏简介，绝不含 URL/Cookie/原始报文）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CandidateSummary(
            String source,
            String externalId,
            String title,
            List<String> authors,
            String summary,
            String edition,
            String isbn,
            String publisher,
            String publishedDate,
            String language,
            Integer pages,
            String completionStatus,
            List<String> categories,
            List<String> tags) {
        public CandidateSummary {
            authors = authors == null ? List.of() : List.copyOf(authors);
            categories = categories == null ? List.of() : List.copyOf(categories);
            tags = tags == null ? List.of() : List.copyOf(tags);
        }

        public CandidateSummary(String source, String externalId, String title,
                                List<String> authors, String summary, String edition) {
            this(source, externalId, title, authors, summary, edition,
                    null, null, null, null, null, null, List.of(), List.of());
        }

        /** 是否具备完整可采用身份（来源 + 外部条目 ID + 题名）；仅题名摘要不可直接采用。 */
        public boolean isAdoptable() {
            return source != null && !source.isBlank()
                    && externalId != null && !externalId.isBlank()
                    && title != null && !title.isBlank();
        }

        /** 从插件原始 ScrapeCandidate 提取安全可传递的完整候选摘要。 */
        public static CandidateSummary fromScrapeCandidate(String fallbackSource, ScrapeCandidate c) {
            String src = c.source() != null && !c.source().isBlank() ? c.source() : fallbackSource;
            Map<String, String> extra = c.extraData() == null ? Map.of() : c.extraData();
            String isbn = firstNonBlank(extra.get("isbn"), extra.get("ebookIsbn"), extra.get("paperIsbn"));
            String publisher = firstNonBlank(extra.get("publisher"), extra.get("press"));
            String publishedDate = firstNonBlank(extra.get("publishedDate"), extra.get("pubDate"), extra.get("year"));
            String language = firstNonBlank(extra.get("language"));
            Integer pages = parseInteger(extra.get("pages"));
            String completionStatus = firstNonBlank(extra.get("completionStatus"), extra.get("status"));
            String edition = firstNonBlank(extra.get("edition"), buildEditionLabel(publisher, publishedDate, isbn));
            return new CandidateSummary(
                    src, c.externalId(), c.title(), c.authors(), c.summary(), edition,
                    isbn, publisher, publishedDate, language, pages, completionStatus,
                    List.of(), c.tags());
        }

        public static String buildEditionLabel(String publisher, String publishedDate, String isbn) {
            var parts = new java.util.ArrayList<String>();
            if (publisher != null && !publisher.isBlank()) parts.add(publisher.strip());
            if (publishedDate != null && !publishedDate.isBlank()) parts.add(publishedDate.strip());
            if (isbn != null && !isbn.isBlank()) parts.add("ISBN " + isbn.strip());
            return parts.isEmpty() ? null : String.join(" · ", parts);
        }

        private static String firstNonBlank(String... values) {
            if (values == null) return null;
            for (String v : values) {
                if (v != null && !v.isBlank()) return v.strip();
            }
            return null;
        }

        private static Integer parseInteger(String value) {
            if (value == null || value.isBlank()) return null;
            String digits = value.replaceAll("[^0-9]", "");
            if (digits.isEmpty() || digits.length() > 7) return null;
            try {
                int n = Integer.parseInt(digits);
                return n > 0 ? n : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
    }

    public SourceArbitrationRequest(String sourceId, String safeQueryTitle, String safeQueryAuthor,
                                    int candidateCount, List<String> recommendations) {
        this(sourceId, safeQueryTitle, safeQueryAuthor, candidateCount, recommendations, null, List.of());
    }

    public SourceArbitrationRequest(String sourceId, String safeQueryTitle, String safeQueryAuthor,
                                    int candidateCount, List<String> recommendations,
                                    TitleMatchUtil.MatchReason matchReason) {
        this(sourceId, safeQueryTitle, safeQueryAuthor, candidateCount, recommendations, matchReason, List.of());
    }

    public SourceArbitrationRequest {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId 不能为空");
        }
        if (candidateCount < 0) {
            throw new IllegalArgumentException("candidateCount 不能为负");
        }
        if (matchReason == TitleMatchUtil.MatchReason.TITLE_AND_AUTHOR
                || matchReason == TitleMatchUtil.MatchReason.UNIQUE_TITLE) {
            throw new IllegalArgumentException("已匹配结果不能作为待裁决原因");
        }
        recommendations = recommendations == null ? List.of() : List.copyOf(recommendations);
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    /** 安全摘要（供持久化 safe_summary 列；不含 URL/凭据/路径）。 */
    public String safeSummary() {
        StringBuilder sb = new StringBuilder("来源 ").append(sourceId).append(" 候选 ")
                .append(candidateCount).append(" 个，无法自动匹配");
        if (matchReason != null) sb.append("（").append(matchReason.description()).append("）");
        if (safeQueryTitle != null && !safeQueryTitle.isBlank()) {
            sb.append("：").append(safeQueryTitle);
        }
        if (safeQueryAuthor != null && !safeQueryAuthor.isBlank()) {
            sb.append(" / 作者 ").append(safeQueryAuthor);
        }
        return sb.toString();
    }
}
