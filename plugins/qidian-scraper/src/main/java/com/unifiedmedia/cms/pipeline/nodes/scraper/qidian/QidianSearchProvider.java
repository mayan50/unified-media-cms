package com.unifiedmedia.cms.pipeline.nodes.scraper.qidian;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class QidianSearchProvider implements ScraperSearchProvider,MetadataCacheAware {
    private volatile MetadataLookupCache metadataCache=MetadataLookupCache.none();
    private final QidianClient.Fetcher fetcher;
    public QidianSearchProvider(){this(QidianClient::fetch);}
    QidianSearchProvider(QidianClient.Fetcher fetcher){this.fetcher=fetcher;}
    @Override public void setMetadataLookupCache(MetadataLookupCache cache){this.metadataCache=Objects.requireNonNull(cache);}
    @Override public String getSource(){return "qidian";}
    @Override public String getLabel(){return "起点中文网";}
    @Override public String getConfigurationNodeTypeId(){return QidianMetadataPlugin.CONFIGURATION_ID;}
    @Override public Set<String> getSupportedMediaTypes(){return Set.of("Book");}
    @Override public List<SearchFieldDef> getSearchFields(){return List.of(
            new SearchFieldDef("title","作品名称",SearchFieldDef.FieldType.TEXT,true,"输入小说名称"),
            new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false,"作者名（可选）"));}
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request){return search(request,null);}
    @Override public void checkConnectivity(byte[] cookie){new QidianClient(MetadataLookupCache.none(),fetcher,cookie,()->{}).uncachedSearch("红楼梦");}
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request,byte[] cookie) {
        var client=new QidianClient(metadataCache,fetcher,cookie,()->{});
        var results=new ArrayList<ScraperSearchResult>();
        String title=request.getTitle()!=null&&!request.getTitle().isBlank()?request.getTitle():request.getQuery();
        for(var candidate:client.search(title)) {
            if(request.getAuthor()!=null&&!request.getAuthor().isBlank()
                    &&!request.getAuthor().strip().equals(candidate.author()))continue;
            var book=client.detail(candidate.id());
            var draft=new AssetDraft();draft.setTitle(book.title());draft.setSummary(book.summary());draft.setCoverUrl(book.cover());
            if(book.author()!=null&&!book.author().isBlank())draft.addCreator(CreatorRole.AUTHOR,book.author());
            book.categories().forEach(draft::addCategory);
            var detail=new BookDetailDraft();detail.setCompletionStatus(book.status());
            results.add(new ScraperSearchResult("qidian",book.id(),QidianClient.BASE+"/book/"+book.id()+"/",draft,detail,Map.of()));
        }
        return List.copyOf(results);
    }
}
