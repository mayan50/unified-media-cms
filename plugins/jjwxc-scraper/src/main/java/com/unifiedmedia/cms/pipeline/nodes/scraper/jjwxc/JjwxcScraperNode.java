package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.annotation.NodeDef;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcHttpClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcSearchClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient.DetailResult;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser.MergedDetail;
import lombok.extern.slf4j.Slf4j;
import org.pf4j.Extension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Extension
@NodeDef(name = "JjwxcScraperNode", label = "晋江刮削", icon = "📖",
        type = NodeType.PROCESSING, description = "从晋江文学城自动补全小说元数据",
        category = NodeCategory.SCRAPER)
public class JjwxcScraperNode extends BaseProcessingNode implements EntityDataOperator {

    public JjwxcScraperNode() {
        super("JjwxcScraperNode", "晋江刮削", "📖",
                "从晋江文学城自动补全小说元数据",
                List.of(
                        ConfigFieldDef.text("cookie", "Cookie", "可选：晋江文学城登录后的 Cookie"),
                        ConfigFieldDef.text("novelId", "作品ID", "可选：直接指定晋江作品ID（novelid），跳过搜索直接获取详情")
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
            log.debug("[JjwxcScraperNode] Skipping: manualOverride=true (user already applied scrape result)");
            return false;
        }
        return true;
    }

    @Override
    public void execute(TaskContext context) throws Exception {
        AssetDraft draft = context.getAssetDraft();
        String cookie = context.getPipelineData("cookie", String.class);
        String novelId = context.getPipelineData("novelId", String.class);

        JjwxcHttpClient httpClient = new JjwxcHttpClient(cookie);
        JjwxcSearchClient searchClient = new JjwxcSearchClient(httpClient);
        JjwxcDetailClient detailClient = new JjwxcDetailClient(httpClient);

        // 直接指定 novelId → 跳过搜索
        if (novelId != null && !novelId.isBlank()) {
            log.info("[JjwxcScraperNode] Direct novelId: {}", novelId);
            context.addLog("info", "晋江: 使用指定作品ID " + novelId);

            ScrapeCandidate seed = new ScrapeCandidate("jjwxc", novelId, null, null, null,
                    null, null, Map.of());
            DetailResult result = detailClient.fetchDetail(seed);
            applyResult(context, result);
            context.addLog("ok", "晋江: 作品ID " + novelId + " → " + result.getCandidate().title());
            return;
        }

        // 搜索
        String title = cleanQuery(draft.getTitle());
        String author = draft.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR, List.of())
                .stream().findFirst().orElse(null);

        log.info("[JjwxcScraperNode] Search: {} (author: {})", title, author);
        context.addLog("info", "晋江搜索: '" + title + "'" + (author != null ? " 作者: " + author : ""));

        List<ScrapeCandidate> candidates = searchClient.search(title, author);

        if (candidates.isEmpty()) {
            context.addLog("warn", "晋江搜索: '" + title + "' → 无结果");
            log.warn("[JjwxcScraperNode] No results for: {}", title);
            return;
        }

        if (candidates.size() == 1) {
            DetailResult result = detailClient.fetchDetail(candidates.get(0));
            context.setPipelineData(PipelineKeys.SELECTED_RESULT, result.getCandidate());
            applyResult(context, result);
            context.addLog("ok", "晋江搜索: '" + title + "' → 1个结果, " + result.getCandidate().title());
            return;
        }

        throw new ArbitrationRequiredException(getNodeName(),
                "找到 " + candidates.size() + " 个候选结果: " + title,
                Map.of("aiSuggestion", Map.of("title", title,
                                "author", author != null ? author : ""),
                        "candidates", candidates));
    }

    // ────────────────── 结果应用 ──────────────────

    private void applyResult(TaskContext context, DetailResult result) {
        ScrapeCandidate candidate = result.getCandidate();
        MergedDetail detail = result.getDetail();
        AssetDraft draft = context.getAssetDraft();

        // ── AssetDraft 标准字段 ──
        if (candidate.title() != null && (draft.getTitle() == null || draft.getTitle().isBlank())) {
            draft.setTitle(candidate.title());
        }
        if (candidate.summary() != null && (draft.getSummary() == null || draft.getSummary().isBlank())) {
            draft.setSummary(candidate.summary());
        }
        if (candidate.coverUrl() != null && (draft.getCoverUrl() == null || draft.getCoverUrl().isBlank())) {
            draft.setCoverUrl(candidate.coverUrl());
            // 产出封面落盘指令，由引擎统一下载落盘
            // 图片命名统一用 cover-{随机hex} 格式，后缀由 HttpTransferStrategy 下载后 Tika 推断
            context.addCommand(VfsSaveCommand.fromUri(
                    candidate.coverUrl(),
                    MediaCategory.BOOK,
                    AssetRole.COVER,
                    TargetEntityType.ASSET_ATTACHMENT,
                    generateCoverFileName()
            ));
        }
        // 一句话简介 → tagline
        if (detail.getOneLineSummary() != null && (draft.getTagline() == null || draft.getTagline().isBlank())) {
            draft.setTagline(detail.getOneLineSummary());
        }
        if (candidate.authors() != null && !candidate.authors().isEmpty()) {
            draft.addCreator(CreatorRole.AUTHOR, candidate.authors().get(0));
        }
        if (candidate.tags() != null) {
            for (String tag : candidate.tags()) {
                draft.addTag(tag);
            }
        }

        // genre（如"原创-言情-近代现代-爱情"）拆分后作为分类存入 categories
        if (detail.getGenre() != null) {
            for (String part : detail.getGenre().split("[-—]")) {
                draft.addCategory(part.trim());
            }
        }

        // ── 角色 → pendingCharacters ──
        if (detail.getMainCharacters() != null) {
            for (String name : detail.getMainCharacters().split("[，,、]")) {
                draft.addCharacter(name.trim(), "PROTAGONIST", "jjwxc");
            }
        }
        if (detail.getSupportingCharacters() != null) {
            for (String name : detail.getSupportingCharacters().split("[，,、]")) {
                draft.addCharacter(name.trim(), "SUPPORTING", "jjwxc");
            }
        }

        // ── 评论 → pendingReviews ──
        for (MergedDetail.ReviewItem review : detail.getReviews()) {
            int rating10 = review.getScore() * 2;
            draft.addReview(
                    review.getNickname(),
                    review.getAvatarUrl(),
                    rating10,
                    review.getComment(),
                    "jjwxc"
            );
        }

        // ── 评分 → pendingRatings ──
        if (detail.getRating() != null) {
            draft.addRating("jjwxc", detail.getRating(), 10.0,
                    detail.getRatingCount() != null ? detail.getRatingCount().longValue() : 0L);
        }

        // ── publishYear 从 publishDate 提取 ──
        if (detail.getPublishDate() != null && detail.getPublishDate().length() >= 4) {
            try {
                int year = Integer.parseInt(detail.getPublishDate().substring(0, 4));
                if (year >= 1900 && year <= 2100) {
                    draft.setPublishYear(year);
                }
            } catch (NumberFormatException ignored) {}
        }

        // ── BookDetailDraft ──
        if (context.getDetailDraft() == null) {
            context.setDetailDraft(new BookDetailDraft());
        }
        if (context.getDetailDraft() instanceof BookDetailDraft bd) {
            if (detail.getCompletionStatus() != null) {
                bd.setCompletionStatus(detail.getCompletionStatus());
            }
            if (detail.getWordCount() != null) {
                bd.setWordCount(detail.getWordCount());
            }
            if (detail.getRating() != null) {
                bd.setRating(BigDecimal.valueOf(detail.getRating()));
            }
            if (detail.getPublishDate() != null) {
                bd.setPublishedDate(detail.getPublishDate());
            }
            if (detail.getSeriesName() != null) {
                bd.setSeriesName(detail.getSeriesName());
            }
            bd.setPublisher("晋江文学城");
            bd.setLanguage("zh-CN");

            // 源站特色字段 → extraData
            Map<String, Object> extraData = new java.util.LinkedHashMap<>();
            if (detail.getSigningStatus() != null) extraData.put("signingStatus", detail.getSigningStatus());
            if (detail.getPerspective() != null) extraData.put("perspective", detail.getPerspective());
            if (detail.getTheme() != null) extraData.put("theme", detail.getTheme());
            if (!extraData.isEmpty()) {
                bd.setExtraData(extraData);
            }
        }

        // ── 外部 ID → pendingExternalIds ──
        if (candidate.externalId() != null) {
            String pcUrl = "https://www.jjwxc.net/onebook.php?novelid=" + candidate.externalId();
            draft.addExternalId("jjwxc", candidate.externalId(), pcUrl);
        }
    }

    private String cleanQuery(String query) {
        if (query == null) return "";
        return query.replaceAll("[《》\\[\\]()（）]", " ").replaceAll("\\s+", " ").trim();
    }

    /**
     * 生成封面标准化文件名：cover-{6位随机hex}
     * 后缀由 HttpTransferStrategy 下载后通过 Tika 推断填入 relativePath。
     */
    private String generateCoverFileName() {
        String hex = Integer.toHexString(ThreadLocalRandom.current().nextInt() & 0xFFFFFF).toLowerCase();
        while (hex.length() < 6) hex = "0" + hex;
        return "cover-" + hex;
    }
}
