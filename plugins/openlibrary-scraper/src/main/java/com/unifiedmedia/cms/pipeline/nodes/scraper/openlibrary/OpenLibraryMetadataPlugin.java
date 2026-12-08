package com.unifiedmedia.cms.pipeline.nodes.scraper.openlibrary;

import com.unifiedmedia.cms.booksources.PublicNovelClient;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class OpenLibraryMetadataPlugin implements BookMetadataPlugin {
    static final String CONFIGURATION_ID="OpenLibraryMetadataSource";
    private final PublicNovelClient.Fetcher fetcher;
    public OpenLibraryMetadataPlugin(){this(OpenLibraryClient::fetch);}
    OpenLibraryMetadataPlugin(PublicNovelClient.Fetcher fetcher){this.fetcher=fetcher;}
    public String sourceId(){return "openlibrary";}
    public Declaration declaration(){return new Declaration(CONFIGURATION_ID,"Open Library 出版书目",true,new PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()),Set.of()),Set.of(),"bibliography",false);}
    public Result lookup(Input input){
        var client=new OpenLibraryClient(input.cache(),input.cancellationCheckpoint(),fetcher);
        String isbn=BookIsbn.canonical(input.isbn());
        if(input.isbn()!=null&&!input.isbn().isBlank()&&isbn==null)throw new IllegalArgumentException("ISBN校验失败");
        OpenLibraryClient.Book book;boolean verified=false;
        if(input.externalId()!=null&&!input.externalId().isBlank()){
            book=client.book(input.externalId());verified=true;
            if(isbn!=null&&!book.isbns().contains(isbn))return selection(input,List.of(book.title()),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,List.of(toSummary(book)));
        }else{
            var page=client.search(isbn==null?input.title():isbn,input.author());
            if(page.hits().isEmpty())return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
            if(isbn!=null){
                var editions=new ArrayList<OpenLibraryClient.Book>();
                for(var hit:page.hits()){var candidate=client.book(hit.editionId());if(candidate.isbns().contains(isbn))editions.add(candidate);}
                if(editions.size()!=1||page.more())return selection(input,page.hits().stream().map(OpenLibraryClient.Hit::title).toList(),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,
                        editions.isEmpty()?hitSummaries(page.hits()):editions.stream().limit(10).map(OpenLibraryMetadataPlugin::toSummary).toList());
                book=editions.get(0);verified=true;
            }else{
                var candidates=page.hits().stream().map(hit->new ScrapeCandidate("openlibrary",hit.editionId(),hit.title(),null,null,hit.authorHints(),List.of(),Map.of())).toList();
                var match=TitleMatchUtil.match(input.title(),input.author(),candidates);
                if(match.reason()==TitleMatchUtil.MatchReason.NO_TITLE_MATCH)return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                if(match.candidate()==null||page.more()&&(input.author()==null||input.author().isBlank()))
                    return selection(input,page.hits().stream().map(OpenLibraryClient.Hit::title).toList(),match.candidate()==null?match.reason():null,hitSummaries(page.hits()));
                book=client.book(match.candidate().externalId());
                var identity=new ScrapeCandidate("openlibrary",book.id(),book.title(),book.summary(),book.cover(),book.authorHints(),List.of(),Map.of());
                var checked=TitleMatchUtil.match(input.title(),input.author(),List.of(identity));
                if(book.authors().isEmpty()||checked.candidate()==null)return selection(input,List.of(book.title()),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,List.of(toSummary(book)));
            }
        }
        return new Result(Status.FOUND,fields(book,verified,isbn),book.cover(),book.summary()!=null&&!book.summary().isBlank(),List.of(),null);
    }
    private static Result selection(Input input,List<String> titles,TitleMatchUtil.MatchReason reason,List<SourceArbitrationRequest.CandidateSummary> candidates){return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
            new SourceArbitrationRequest("openlibrary",input.title(),input.author(),titles.size(),titles.stream().limit(5).toList(),reason,candidates));}
    private static List<SourceArbitrationRequest.CandidateSummary> hitSummaries(List<OpenLibraryClient.Hit> hits){
        return hits.stream().limit(10).map(h->new SourceArbitrationRequest.CandidateSummary("openlibrary",h.editionId(),h.title(),h.authorHints(),null,null)).toList();
    }
    private static SourceArbitrationRequest.CandidateSummary toSummary(OpenLibraryClient.Book b){
        String isbn=b.isbns().isEmpty()?null:b.isbns().get(0);
        return new SourceArbitrationRequest.CandidateSummary("openlibrary",b.id(),b.title(),
                b.authors().stream().map(person->person.name()).toList(),b.summary(),
                SourceArbitrationRequest.CandidateSummary.buildEditionLabel(b.publisher(),b.publicationDate(),isbn),
                isbn,b.publisher(),b.publicationDate(),b.language(),b.pages(),null,List.of(),b.subjects());
    }
    static Map<String,FieldValue> fields(OpenLibraryClient.Book book,boolean verified,String expectedIsbn){
        var fields=new LinkedHashMap<String,FieldValue>();
        fields.put("title",FieldValue.of(book.title(),Confidence.HIGH));
        if(book.summary()!=null)fields.put("summary",FieldValue.of(book.summary(),Confidence.HIGH));
        var creators=new ArrayList<Map<String,String>>();book.authors().forEach(person->creators.add(Map.of("name",person.name(),"role","AUTHOR")));
        if(!book.authors().isEmpty())fields.put("author",FieldValue.of(book.authors().get(0).name(),Confidence.HIGH));
        if(verified){
            book.translators().forEach(name->creators.add(Map.of("name",name,"role","TRANSLATOR")));
            editionFacts(book,expectedIsbn).forEach((key,value)->{if(Set.of("publisher","pages","publishedDate","isbn","language").contains(key))fields.put(key,FieldValue.of(value,Confidence.HIGH));});
            fields.put("externalIds",FieldValue.of(List.of(Map.of("source","openlibrary","identifier",book.id(),"url",OpenLibraryClient.BASE+"/books/"+book.id())),Confidence.HIGH));
        }
        if(!creators.isEmpty())fields.put("creators",FieldValue.of(List.copyOf(creators),Confidence.HIGH));
        if(!book.subjects().isEmpty())fields.put("tags",FieldValue.of(book.subjects(),Confidence.HIGH));
        var profiles=book.authors().stream().filter(person->person.biography()!=null&&!person.biography().isBlank()).map(person->Map.of(
                "name",person.name(),"source","openlibrary","url",OpenLibraryClient.BASE+"/authors/"+person.id(),"biography",person.biography())).toList();
        if(!profiles.isEmpty())fields.put("authorProfiles",FieldValue.of(profiles,Confidence.HIGH));
        var extra=new LinkedHashMap<String,Object>();
        if(book.workId()!=null)extra.put("openlibraryWorkId",book.workId());
        if(verified)extra.putAll(editionFacts(book,expectedIsbn));
        fields.put("extraData",FieldValue.of(Map.copyOf(extra),Confidence.HIGH));
        return Map.copyOf(fields);
    }
    static Map<String,Object> editionFacts(OpenLibraryClient.Book book,String expectedIsbn){
        var values=new LinkedHashMap<String,Object>();
        if(!book.publisher().isBlank())values.put("publisher",book.publisher());
        if(book.pages()!=null)values.put("pages",book.pages());
        if(book.language()!=null)values.put("language",book.language());
        if(!book.isbns().isEmpty()){values.put("isbn",expectedIsbn!=null?expectedIsbn:book.isbns().get(0));values.put("isbns",book.isbns());}
        if(book.publicationDate()!=null){values.put("sourcePublishedDateText",book.publicationDate());String date=publicationDate(book.publicationDate());if(date!=null)values.put("publishedDate",date);}
        return Map.copyOf(values);
    }
    static String publicationDate(String raw){
        var iso=java.util.regex.Pattern.compile("^([12][0-9]{3})(?:-([0-9]{1,2})(?:-([0-9]{1,2}))?)?$").matcher(raw.strip());
        int year,month,day;
        if(iso.matches()){
            year=Integer.parseInt(iso.group(1));if(iso.group(2)==null)return iso.group(1);
            month=Integer.parseInt(iso.group(2));if(month<1||month>12)return null;
            if(iso.group(3)==null)return "%04d-%02d".formatted(year,month);day=Integer.parseInt(iso.group(3));
        }else{
            var english=java.util.regex.Pattern.compile("^([A-Za-z]{3,9})\\.? ([0-9]{1,2}),? ([12][0-9]{3})$").matcher(raw.strip());if(!english.matches())return null;
            var name=Arrays.stream(java.time.Month.values()).filter(value->value.name().equalsIgnoreCase(english.group(1))||value.name().substring(0,3).equalsIgnoreCase(english.group(1))).findFirst().orElse(null);
            if(name==null)return null;month=name.getValue();day=Integer.parseInt(english.group(2));year=Integer.parseInt(english.group(3));
        }
        return java.time.YearMonth.of(year,month).isValidDay(day)?java.time.LocalDate.of(year,month,day).toString():null;
    }
}
