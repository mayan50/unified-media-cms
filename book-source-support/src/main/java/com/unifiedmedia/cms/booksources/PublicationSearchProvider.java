package com.unifiedmedia.cms.booksources;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;
public abstract class PublicationSearchProvider implements ScraperSearchProvider,MetadataCacheAware{
    private final String source,configurationId,label,probe;private final boolean isbnSearch;private final PublicationClient.Factory clients;
    private volatile MetadataLookupCache metadataCache=MetadataLookupCache.none();
    protected PublicationSearchProvider(String source,String configurationId,String label,String probe,boolean isbnSearch,PublicationClient.Factory clients){this.source=source;this.configurationId=configurationId;this.label=label;this.probe=probe;this.isbnSearch=isbnSearch;this.clients=clients;}
    public final String getSource(){return source;}public final String getLabel(){return label;}public final String getConfigurationNodeTypeId(){return configurationId;}public final Set<String> getSupportedMediaTypes(){return Set.of("Book");}
    public final void setMetadataLookupCache(MetadataLookupCache value){metadataCache=Objects.requireNonNull(value);}
    public final List<SearchFieldDef> getSearchFields(){return List.of(new SearchFieldDef("title",isbnSearch?"书名或ISBN":"书名",SearchFieldDef.FieldType.TEXT,false,"书名"),new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false,"作者"));}
    public final void checkConnectivity(byte[] cookie){clients.create(MetadataLookupCache.none(),()->{}).search(probe,null,null);}
    public final List<ScraperSearchResult> search(ScraperSearchRequest request){
        var client=clients.create(metadataCache,()->{if(Thread.currentThread().isInterrupted())throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);});
        String title=request.getTitle()==null?request.getQuery():request.getTitle(),isbn=BookIsbn.canonical(title),author=TitleMatchUtil.normalizeForMatch(request.getAuthor());
        if(isbn!=null&&!isbnSearch)throw new IllegalArgumentException("此来源请按书名或作者查询，再核对具体版本的ISBN");
        var page=client.search(title,request.getAuthor(),isbn);var results=new ArrayList<ScraperSearchResult>();
        for(var hit:page.books()){
            var book=client.detail(hit.id());if(isbn!=null&&!isbn.equals(book.edition().isbn()))continue;
            if(!author.isBlank()&&book.authors().stream().noneMatch(name->TitleMatchUtil.normalizeForMatch(name).contains(author)))continue;
            var draft=new AssetDraft();draft.setTitle(book.title());draft.setSummary(book.summary());draft.setCoverUrl(book.cover());book.authors().forEach(name->draft.addCreator(CreatorRole.AUTHOR,name));book.translators().forEach(name->draft.addCreator(CreatorRole.TRANSLATOR,name));book.categories().forEach(draft::addCategory);book.tags().forEach(draft::addTag);
            var detail=new BookDetailDraft();var edition=book.edition();detail.setPublisher(edition.publisher());detail.setPages(edition.pages());detail.setPublishedDate(edition.date());detail.setLanguage(edition.language());detail.setExtraData(edition.fields());
            var display=new LinkedHashMap<String,String>();edition.fields().forEach((key,value)->{if(value instanceof String text)display.put(key,text);else if(value instanceof Number number)display.put(key,number.toString());});
            var result=new ScraperSearchResult(source,book.id(),book.url(),draft,detail,Map.copyOf(display));if(page.more())result.setWarnings(List.of("来源还有更多结果，当前仅显示首批"));results.add(result);
        }return List.copyOf(results);
    }
}
