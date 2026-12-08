package com.unifiedmedia.cms.library.sim;

import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.SearchFieldDef;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 受控刮削来源（返工 R1 验证用）。
 * <b>这是模拟实现，不发生任何外部网络访问、不接入付费服务</b>：全部结果在内存按确定性规则生成，
 * 但它实现的是生产同款 {@link ScraperSearchProvider} SPI，经 SearchProviderRegistry 正常注册、
 * 经 SourceSearchService 统一门控后被资源库刮削链路调用，证明资源库侧的集成是真实的 SPI 集成。
 * 仅在 umc.library.controlled-scraper.enabled=true 时由注册器装载，生产默认关闭。
 */
public class ControlledLibrarySearchProvider implements ScraperSearchProvider {

    public static final String SOURCE = "controlled-library-source";

    @Override
    public String getSource() { return SOURCE; }

    @Override
    public String getLabel() { return "受控测试来源（模拟，无外部网络）"; }

    @Override
    public Set<String> getSupportedMediaTypes() { return Set.of("Book", "Comic"); }

    @Override
    public List<SearchFieldDef> getSearchFields() {
        return List.of(
                new SearchFieldDef("title", "题名", SearchFieldDef.FieldType.TEXT, true),
                new SearchFieldDef("author", "作者", SearchFieldDef.FieldType.TEXT, false));
    }

    @Override
    public boolean requiresCookie() { return false; }

    @Override
    public List<ScraperSearchResult> search(ScraperSearchRequest request) {
        String keyword = request.getTitle() != null && !request.getTitle().isBlank()
                ? request.getTitle()
                : request.getQuery() == null ? "" : request.getQuery();
        String normalized = keyword.trim();
        List<ScraperSearchResult> results = new ArrayList<>();
        // 确定性返回两条候选，验证宿主持久化的“人工选择后采用”而不是自动覆盖。
        results.add(build(normalized, normalized.isEmpty() ? "受控模拟作品" : normalized, "受控模拟作者甲", 1));
        results.add(build(normalized, (normalized.isEmpty() ? "受控模拟作品" : normalized) + "（候选二）",
                "受控模拟作者乙", 2));
        return results;
    }

    private ScraperSearchResult build(String keyword, String title, String author, int candidate) {
        AssetDraft draft = new AssetDraft();
        draft.setTitle(title);
        draft.setSummary("受控模拟简介：基于检索词「" + keyword + "」生成，不代表真实来源数据。");
        draft.addCreator(CreatorRole.AUTHOR, author);
        draft.addTag("受控模拟");
        draft.setPublishYear(2026);
        String externalId = String.format(Locale.ROOT, "sim-%08x-%d",
                Math.abs((keyword + "|" + candidate).hashCode()), candidate);
        // RFC 2606 保留 TLD，明确不可解析、不指向任何真实站点。
        String externalUrl = "https://source.invalid/library/" + externalId;
        return new ScraperSearchResult(SOURCE, externalId, externalUrl, draft, null,
                java.util.Map.of("simulated", "true"),
                List.of("受控模拟数据：无外部网络访问，仅供集成验证"));
    }
}
