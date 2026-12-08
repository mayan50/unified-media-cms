package com.unifiedmedia.cms.booksources;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;

public abstract class NovelSearchProvider implements ScraperSearchProvider, MetadataCacheAware {
    private volatile MetadataLookupCache metadataCache = MetadataLookupCache.none();
    private final String source, configurationId, label, probe;
    private final PublicNovelClient.Factory clients;
    protected NovelSearchProvider(String source, String configurationId, String label, String probe, PublicNovelClient.Factory clients) {
        this.source = source; this.configurationId = configurationId; this.label = label; this.probe = probe; this.clients = clients;
    }
    public final String getSource() { return source; }
    public final String getLabel() { return label; }
    public final String getConfigurationNodeTypeId() { return configurationId; }
    public final Set<String> getSupportedMediaTypes() { return Set.of("Book"); }
    public final void setMetadataLookupCache(MetadataLookupCache cache) { metadataCache = Objects.requireNonNull(cache); }
    public final List<SearchFieldDef> getSearchFields() {
        return List.of(new SearchFieldDef("title", "作品名称", SearchFieldDef.FieldType.TEXT, true, "输入小说名称"),
                new SearchFieldDef("author", "作者", SearchFieldDef.FieldType.TEXT, false, "作者名（可选）"));
    }
    public final void checkConnectivity(byte[] cookie) { clients.create(MetadataLookupCache.none(), () -> {}).search(probe); }
    public final List<ScraperSearchResult> search(ScraperSearchRequest request) { return search(request, null); }
    public final List<ScraperSearchResult> search(ScraperSearchRequest request, byte[] cookie) {
        var client = clients.create(metadataCache, () -> {
            if (Thread.currentThread().isInterrupted()) throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);
        });
        String query = request.getTitle() == null || request.getTitle().isBlank() ? request.getQuery() : request.getTitle();
        var page = client.search(query);
        var results = new ArrayList<ScraperSearchResult>();
        for (var candidate : page.books()) {
            if (request.getAuthor() != null && !request.getAuthor().isBlank() && !request.getAuthor().strip().equals(candidate.author())) continue;
            var book = client.detail(candidate.id());
            var draft = new AssetDraft(); draft.setTitle(book.title()); draft.setSummary(book.summary()); draft.setCoverUrl(book.cover());
            draft.addCreator(CreatorRole.AUTHOR, book.author()); book.categories().forEach(draft::addCategory); book.tags().forEach(draft::addTag);
            var detail = new BookDetailDraft(); detail.setCompletionStatus(book.status());
            var result = new ScraperSearchResult(source, book.id(), book.url(), draft, detail, Map.of());
            if (page.hasMore()) result.setWarnings(List.of("当前仅显示部分搜索结果"));
            results.add(result);
        }
        return List.copyOf(results);
    }
}
