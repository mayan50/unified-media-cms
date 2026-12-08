package com.unifiedmedia.cms.pipeline.nodes.scraper.openlibrary;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class OpenLibrarySearchProvider implements ScraperSearchProvider,MetadataCacheAware {
    private volatile MetadataLookupCache metadataCache=MetadataLookupCache.none();
    private final PublicNovelClient.Fetcher fetcher;
    public OpenLibrarySearchProvider(){this(OpenLibraryClient::fetch);}
    OpenLibrarySearchProvider(PublicNovelClient.Fetcher fetcher){this.fetcher=fetcher;}
    public String getSource(){return "openlibrary";}
    public String getLabel(){return "Open Library 出版书目";}
    public String getConfigurationNodeTypeId(){return OpenLibraryMetadataPlugin.CONFIGURATION_ID;}
    public Set<String> getSupportedMediaTypes(){return Set.of("Book");}
    public List<SearchFieldDef> getSearchFields(){return List.of(
            new SearchFieldDef("title","书名或ISBN",SearchFieldDef.FieldType.TEXT,false,"书名、ISBN或搭配作者查询"),
            new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false,"作者名"));}
    public void setMetadataLookupCache(MetadataLookupCache value){metadataCache=Objects.requireNonNull(value);}
    public List<ScraperSearchResult> search(ScraperSearchRequest request){
        var client=new OpenLibraryClient(metadataCache,()->{if(Thread.currentThread().isInterrupted())throw new MetadataSourceException(MetadataSourceException.Reason.INTERRUPTED);},fetcher);
        String title=request.getTitle()==null?request.getQuery():request.getTitle();String isbn=BookIsbn.canonical(title);
        String author=TitleMatchUtil.normalizeForMatch(request.getAuthor());
        var page=client.search(title,request.getAuthor());var results=new ArrayList<ScraperSearchResult>();
        for(var hit:page.hits()){
            var book=client.book(hit.editionId());
            if(isbn!=null&&!book.isbns().contains(isbn))continue;
            if(!author.isBlank()&&book.authorHints().stream().noneMatch(name->TitleMatchUtil.normalizeForMatch(name).contains(author)))continue;
            var draft=new AssetDraft();draft.setTitle(book.title());draft.setSummary(book.summary());draft.setCoverUrl(book.cover());
            book.authors().forEach(person->draft.addCreator(CreatorRole.AUTHOR,person.name()));book.translators().forEach(name->draft.addCreator(CreatorRole.TRANSLATOR,name));book.subjects().forEach(draft::addTag);
            var facts=OpenLibraryMetadataPlugin.editionFacts(book,isbn);var detail=new BookDetailDraft();
            detail.setPublisher(book.publisher().isBlank()?null:book.publisher());detail.setPages(book.pages());detail.setLanguage(book.language());detail.setPublishedDate((String)facts.get("publishedDate"));
            var extra=new LinkedHashMap<String,Object>(facts);var profile=OpenLibraryMetadataPlugin.fields(book,true,isbn).get("authorProfiles");if(profile!=null)extra.put("authorProfiles",profile.value());detail.setExtraData(Map.copyOf(extra));
            var display=new LinkedHashMap<String,String>();facts.forEach((key,value)->{if(value instanceof String text)display.put(key,text);else if(value instanceof Number number)display.put(key,number.toString());});
            var result=new ScraperSearchResult("openlibrary",book.id(),OpenLibraryClient.BASE+"/books/"+book.id(),draft,detail,Map.copyOf(display));
            if(isbn==null&&(page.more()||hit.editionCount()>1))result.setWarnings(List.of("每部作品显示一个相关版本，可按ISBN查询其他版本"));
            results.add(result);
        }
        return List.copyOf(results);
    }
    public void checkConnectivity(byte[] cookie){new OpenLibraryClient(MetadataLookupCache.none(),()->{},fetcher).search("9780140328721",null);}
}
