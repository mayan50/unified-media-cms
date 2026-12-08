package com.unifiedmedia.cms.pipeline.nodes.scraper.bookwalker;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class BookwalkerSearchProvider implements ScraperSearchProvider,MetadataCacheAware {
    private volatile MetadataLookupCache metadataCache=MetadataLookupCache.none();
    private final BookwalkerClient.Fetcher fetcher;
    public BookwalkerSearchProvider(){this(BookwalkerClient::fetch);}
    BookwalkerSearchProvider(BookwalkerClient.Fetcher fetcher){this.fetcher=fetcher;}
    @Override public String getSource(){return "bookwalker";}
    @Override public String getLabel(){return "BOOK☆WALKER 台灣漫讀";}
    @Override public String getConfigurationNodeTypeId(){return BookwalkerMetadataPlugin.CONFIGURATION_ID;}
    @Override public Set<String> getSupportedMediaTypes(){return Set.of("Book");}
    @Override public void setMetadataLookupCache(MetadataLookupCache cache){metadataCache=Objects.requireNonNull(cache);}
    @Override public List<SearchFieldDef> getSearchFields(){return List.of(new SearchFieldDef("title","书名",SearchFieldDef.FieldType.TEXT,true,"输入书名"),new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false,"作者名（可选）"));}
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request){return search(request,null);}
    @Override public void checkConnectivity(byte[] cookie){new BookwalkerClient(MetadataLookupCache.none(),fetcher,cookie,()->{}).uncachedSearch("小王子");}
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request,byte[] cookie) {
        var client=new BookwalkerClient(metadataCache,fetcher,cookie,()->{});var results=new ArrayList<ScraperSearchResult>();
        var page=client.search(request.getTitle()!=null&&!request.getTitle().isBlank()?request.getTitle():request.getQuery());
        for(var hit:page.books()){
            if(request.getAuthor()!=null&&!request.getAuthor().isBlank()&&hit.authors().stream().noneMatch(name->BookwalkerClient.key(name).equals(BookwalkerClient.key(request.getAuthor()))))continue;
            var book=client.detail(hit.id());if(book.audio())continue;
            var draft=new AssetDraft();draft.setTitle(book.title());draft.setSummary(book.summary());draft.setCoverUrl(book.cover());
            book.authors().forEach(name->draft.addCreator(CreatorRole.AUTHOR,name));
            book.translators().forEach(name->draft.addCreator(CreatorRole.TRANSLATOR,name));
            book.illustrators().forEach(name->draft.addCreator(CreatorRole.ILLUSTRATOR,name));
            book.categories().forEach(draft::addCategory);book.tags().forEach(draft::addTag);
            var detail=new BookDetailDraft();detail.setPublisher(book.publisher());detail.setPages(book.pages());detail.setCompletionStatus(book.completion());detail.setSeriesName(book.series());
            var extra=new LinkedHashMap<String,Object>(BookwalkerMetadataPlugin.editionFacts(book));
            var profile=BookwalkerMetadataPlugin.fields(book,true,null).get("authorProfiles");if(profile!=null)extra.put("authorProfiles",profile.value());
            detail.setExtraData(extra);
            var result=new ScraperSearchResult("bookwalker",book.id(),BookwalkerClient.BASE+"/product/"+book.id(),draft,detail,BookwalkerMetadataPlugin.editionFacts(book));
            if(page.hasMore())result.setWarnings(List.of("来源还有下一页；可补充书名缩小查询范围"));
            results.add(result);
        }
        return List.copyOf(results);
    }
}
