package com.unifiedmedia.cms.booksources;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;

public abstract class PublicationMetadataSource implements BookMetadataPlugin {
    private final String source,configurationId,label;private final boolean covers;private final PublicationClient.Factory clients;
    protected PublicationMetadataSource(String source,String configurationId,String label,boolean covers,PublicationClient.Factory clients){this.source=source;this.configurationId=configurationId;this.label=label;this.covers=covers;this.clients=clients;}
    public final String sourceId(){return source;}
    public final Declaration declaration(){return new Declaration(configurationId,label,covers,new PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()),Set.of()),Set.of());}
    public final Result lookup(Input input){
        var client=clients.create(input.cache(),input.cancellationCheckpoint());String isbn=BookIsbn.canonical(input.isbn());
        if(input.isbn()!=null&&!input.isbn().isBlank()&&isbn==null)throw new IllegalArgumentException("ISBN校验失败");
        PublicationClient.Book book;boolean verified=input.externalId()!=null&&!input.externalId().isBlank();
        if(verified)book=client.detail(input.externalId());
        else{
            var page=client.search(input.title(),input.author(),isbn);
            if(page.books().isEmpty())return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
            if(isbn!=null){
                var matches=new ArrayList<PublicationClient.Book>();
                for(var hit:page.books()){var candidate=client.detail(hit.id());if(isbn.equals(candidate.edition().isbn()))matches.add(candidate);}
                if(matches.size()!=1)return selection(input,page,null);book=matches.get(0);verified=true;
            }else{
                var candidates=page.books().stream().map(value->value.authors().isEmpty()?client.detail(value.id()):value).toList();
                var match=TitleMatchUtil.match(input.title(),input.author(),candidates.stream().map(value->value.candidate(source)).toList());
                if(match.reason()==TitleMatchUtil.MatchReason.NO_TITLE_MATCH){
                    String wanted=TitleMatchUtil.normalizeForMatch(input.title());
                    boolean related=candidates.stream().anyMatch(value->TitleMatchUtil.normalizeForMatch(value.title().replaceFirst("[（(][^）)]*[）)]$","")).equals(wanted));
                    if(related)return selection(input,page,TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED);
                    return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                }
                if(match.candidate()==null||page.more()&&(input.author()==null||input.author().isBlank()))return selection(input,page,match.reason());
                book=client.detail(match.candidate().externalId());
                var checked=TitleMatchUtil.match(input.title(),input.author(),List.of(book.candidate(source)));
                if(checked.candidate()==null)return selection(input,page,checked.reason());
            }
        }
        if(isbn!=null&&!isbn.equals(book.edition().isbn()))return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),new SourceArbitrationRequest(source,input.title(),input.author(),1,List.of(book.title()),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,List.of(toSummary(source,book))));
        return new Result(Status.FOUND,fields(source,book,verified),book.cover(),book.summary()!=null&&!book.summary().isBlank(),List.of(),null);
    }
    private Result selection(Input input,PublicationClient.Page page,TitleMatchUtil.MatchReason reason){return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),new SourceArbitrationRequest(source,input.title(),input.author(),page.books().size(),page.books().stream().limit(5).map(PublicationClient.Book::title).toList(),reason,page.books().stream().limit(10).map(b->toSummary(source,b)).toList()));}
    private static SourceArbitrationRequest.CandidateSummary toSummary(String source,PublicationClient.Book book){
        var ed=book.edition();
        return new SourceArbitrationRequest.CandidateSummary(source,book.id(),book.title(),book.authors(),book.summary(),
                SourceArbitrationRequest.CandidateSummary.buildEditionLabel(ed.publisher(),ed.date(),ed.isbn()),
                ed.isbn(),ed.publisher(),ed.date(),ed.language(),ed.pages(),null,book.categories(),book.tags());
    }
    public static Map<String,FieldValue> fields(String source,PublicationClient.Book book,boolean verified){
        var result=new LinkedHashMap<String,FieldValue>();result.put("title",FieldValue.of(book.title(),Confidence.HIGH));
        if(book.summary()!=null&&!book.summary().isBlank())result.put("summary",FieldValue.of(book.summary(),Confidence.HIGH));
        var creators=new ArrayList<Map<String,String>>();book.authors().forEach(name->creators.add(Map.of("name",name,"role","AUTHOR")));
        if(!book.authors().isEmpty())result.put("author",FieldValue.of(book.authors().get(0),Confidence.HIGH));
        if(verified){
            book.translators().forEach(name->creators.add(Map.of("name",name,"role","TRANSLATOR")));
            book.edition().fields().forEach((key,value)->{if(Set.of("isbn","publisher","publishedDate","pages","language").contains(key))result.put(key,FieldValue.of(value,Confidence.HIGH));});
            result.put("externalIds",FieldValue.of(List.of(Map.of("source",source,"identifier",book.id(),"url",book.url())),Confidence.HIGH));
            result.put("extraData",FieldValue.of(book.edition().fields(),Confidence.HIGH));
        }
        if(!creators.isEmpty())result.put("creators",FieldValue.of(List.copyOf(creators),Confidence.HIGH));
        if(!book.categories().isEmpty())result.put("categories",FieldValue.of(book.categories(),Confidence.HIGH));if(!book.tags().isEmpty())result.put("tags",FieldValue.of(book.tags(),Confidence.HIGH));
        return Map.copyOf(result);
    }
}
