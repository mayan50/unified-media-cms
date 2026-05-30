package com.unifiedmedia.cms.pipeline.nodes.scraper;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import org.pf4j.Extension;

import java.util.*;

@Extension
public class JjwxcSearchProvider implements ScraperSearchProvider {

    private final JjwxcScraperNode scraperNode = new JjwxcScraperNode();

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

        List<ScrapeCandidate> candidates = scraperNode.searchJjwxc(title, author, null);

        List<ScraperSearchResult> results = new ArrayList<>();
        for (ScrapeCandidate c : candidates) {
            AssetDraft assetDraft = new AssetDraft();
            assetDraft.setTitle(c.title());
            assetDraft.setSummary(c.summary());
            assetDraft.setCoverUrl(c.coverUrl());
            if (c.authors() != null) {
                for (String a : c.authors()) {
                    assetDraft.addCreator("作者", a);
                }
            }
            if (c.tags() != null) {
                for (String t : c.tags()) {
                    assetDraft.addTag(t);
                }
            }

            BookDetailDraft detailDraft = new BookDetailDraft();
            if (c.extraData() != null) {
                String status = c.extraData().get("completionStatus");
                if (status != null) detailDraft.setCompletionStatus(status);
            }

            String externalUrl = c.extraData() != null ? c.extraData().get("jjwxcUrl") : null;

            results.add(new ScraperSearchResult(
                    "jjwxc",
                    c.externalId(),
                    externalUrl,
                    assetDraft,
                    detailDraft,
                    c.extraData()
            ));
        }
        return results;
    }
}