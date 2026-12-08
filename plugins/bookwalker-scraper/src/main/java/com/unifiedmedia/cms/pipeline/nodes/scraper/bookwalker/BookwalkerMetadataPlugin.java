package com.unifiedmedia.cms.pipeline.nodes.scraper.bookwalker;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class BookwalkerMetadataPlugin implements BookMetadataPlugin {
    static final String CONFIGURATION_ID="BookwalkerMetadataSource";
    private static final java.util.regex.Pattern TRAILING_SINGLE_VOLUME=java.util.regex.Pattern.compile(
            "(?i)(?:[【（(\\[])\\s*(?:[上中下](?:[卷册冊])?|(?:第\\s*)?[0-9一二三四五六七八九十百零〇]+\\s*[卷册冊]|[卷册冊]\\s*[0-9一二三四五六七八九十百零〇]+|[0-9]{1,3}|vol(?:ume)?\\.?\\s*[0-9]{1,3})\\s*(?:[】）)\\]])$");
    private static final String SINGLE_VOLUME_EDITION="单卷条目";
    private static final String SINGLE_VOLUME_WARNING="仅找到同作品单卷条目，请人工确认是否采用";
    private final BookwalkerClient.Fetcher fetcher;
    public BookwalkerMetadataPlugin(){this(BookwalkerClient::fetch);}
    BookwalkerMetadataPlugin(BookwalkerClient.Fetcher fetcher){this.fetcher=fetcher;}
    @Override public String sourceId(){return "bookwalker";}
    @Override public Declaration declaration(){return new Declaration(CONFIGURATION_ID,"BOOK☆WALKER 台灣漫讀",true,
            new PluginConfigurationSpec(List.of(ConfigFieldDef.secret("cookie","Cookie"),ConfigFieldDef.sourcePriority()),Set.of()),Set.of(),"published",false);}
    @Override public Result lookup(Input input) {
        input.cancellationCheckpoint().run();
        String isbn=BookIsbn.canonical(input.isbn());
        if(input.isbn()!=null&&!input.isbn().isBlank()&&isbn==null)throw new IllegalArgumentException("ISBN不合法");
        try(var secret=input.credential().get()) {
            byte[] cookie=secret==null?null:secret.copyBytes();
            try{
                var client=new BookwalkerClient(input.cache(),fetcher,cookie,input.cancellationCheckpoint());
                BookwalkerClient.Book book;boolean verified=false;
                String query=input.title()!=null&&!input.title().isBlank()?input.title():isbn;
                if(input.externalId()!=null&&!input.externalId().isBlank()){
                    book=client.detail(input.externalId());verified=true;
                    if(isbn!=null&&!isbn.equals(book.paperIsbn())&&!isbn.equals(book.ebookIsbn()))
                        return selection(query,input.author(),List.of(new BookwalkerClient.Hit(book.id(),book.title(),book.authors())),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED);
                }else{
                    var page=client.search(query);var hits=page.books();
                    if(hits.isEmpty())return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                    if(isbn!=null){
                        var matches=new ArrayList<BookwalkerClient.Book>();
                        for(var hit:hits){var detail=client.detail(hit.id());if(!detail.audio()&&(isbn.equals(detail.paperIsbn())||isbn.equals(detail.ebookIsbn())))matches.add(detail);}
                        if(matches.size()!=1||page.hasMore())return selection(query,input.author(),hits,matches.size()>1?TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS:matches.isEmpty()?TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED:null);
                        book=matches.get(0);verified=true;
                    }else{
                        var match=TitleMatchUtil.match(BookwalkerClient.workTitle(query),BookwalkerClient.key(input.author()),
                                hits.stream().map(h->candidate(h.id(),h.title(),h.authors())).toList());
                        if(match.reason()==TitleMatchUtil.MatchReason.NO_TITLE_MATCH) {
                            var singleVolumes=matchingSingleVolumes(query,input.author(),hits);
                            if(!singleVolumes.isEmpty())
                                return selection(query,input.author(),singleVolumes,TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,List.of(SINGLE_VOLUME_WARNING),SINGLE_VOLUME_EDITION);
                            return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                        }
                        if(match.candidate()==null||page.hasMore())return selection(query,input.author(),hits,page.hasMore()&&match.candidate()!=null?null:match.reason());
                        book=client.detail(match.candidate().externalId());
                        // Search snippets and detail pages are separate upstream boundaries.
                        var detailMatch=TitleMatchUtil.match(BookwalkerClient.workTitle(query),BookwalkerClient.key(input.author()),List.of(candidate(book.id(),book.title(),book.authors())));
                        if(detailMatch.candidate()==null)return selection(query,input.author(),hits,detailMatch.reason());
                        if(!BookwalkerClient.workTitle(query).equals(BookwalkerClient.workTitle(book.title()))
                                &&hasTrailingSingleVolume(book.title()))
                            return selection(query,input.author(),List.of(new BookwalkerClient.Hit(book.id(),book.title(),book.authors())),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,List.of(SINGLE_VOLUME_WARNING),SINGLE_VOLUME_EDITION);
                    }
                }
                if(book.audio())return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                return new Result(Status.FOUND,fields(book,verified,isbn),book.cover(),book.summary()!=null&&!book.summary().isBlank(),List.of(),null);
            }finally{if(cookie!=null)Arrays.fill(cookie,(byte)0);}
        }
    }
    private static String normalizeForVolumeCheck(String title){
        return title==null?"":java.text.Normalizer.normalize(title,java.text.Normalizer.Form.NFKC).strip();
    }
    static boolean hasTrailingSingleVolume(String title){
        String normalized=normalizeForVolumeCheck(title);
        return !normalized.isEmpty()&&TRAILING_SINGLE_VOLUME.matcher(normalized).find();
    }
    static String stripTrailingSingleVolume(String title){
        String normalized=normalizeForVolumeCheck(title);
        return normalized.isEmpty()?"":TRAILING_SINGLE_VOLUME.matcher(normalized).replaceFirst("").strip();
    }
    private static List<BookwalkerClient.Hit> matchingSingleVolumes(String query,String author,List<BookwalkerClient.Hit> hits){
        if(query==null||hasTrailingSingleVolume(query))return List.of();
        String expectedTitle=BookwalkerClient.workTitle(query);
        if(expectedTitle.isEmpty())return List.of();
        String expectedAuthor=BookwalkerClient.key(author);
        if(expectedAuthor.isEmpty())return List.of();
        var matched=new ArrayList<BookwalkerClient.Hit>();
        for(var hit:hits){
            if(!hasTrailingSingleVolume(hit.title()))continue;
            String stripped=stripTrailingSingleVolume(hit.title());
            if(stripped.isEmpty()||!expectedTitle.equals(BookwalkerClient.workTitle(stripped)))continue;
            boolean authorMatched=hit.authors().stream().map(BookwalkerClient::key).anyMatch(a->!a.isEmpty()&&expectedAuthor.equals(a));
            if(authorMatched)matched.add(hit);
        }
        return List.copyOf(matched);
    }
    private static ScrapeCandidate candidate(String id,String title,List<String> authors){return new ScrapeCandidate("bookwalker",id,BookwalkerClient.workTitle(title),null,null,authors.stream().map(BookwalkerClient::key).toList(),List.of(),Map.of());}
    private static Result selection(String title,String author,List<BookwalkerClient.Hit> hits,TitleMatchUtil.MatchReason reason){
        return selection(title,author,hits,reason,reason==null?List.of("来源还有下一页，当前结果不足以确认唯一版本"):List.of(),null);
    }
    private static Result selection(String title,String author,List<BookwalkerClient.Hit> hits,TitleMatchUtil.MatchReason reason,List<String> warnings,String edition){
        return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,warnings,
            new SourceArbitrationRequest("bookwalker",title,author,hits.size(),hits.stream().limit(5).map(BookwalkerClient.Hit::title).toList(),reason,
                    hits.stream().limit(10).map(h->new SourceArbitrationRequest.CandidateSummary("bookwalker",h.id(),h.title(),h.authors(),null,edition)).toList()));
    }

    static Map<String,FieldValue> fields(BookwalkerClient.Book book,boolean editionVerified,String expectedIsbn) {
        var fields=new LinkedHashMap<String,FieldValue>();var creators=new ArrayList<Map<String,String>>();
        book.authors().forEach(name->creators.add(Map.of("name",name,"role","AUTHOR")));
        fields.put("author",FieldValue.of(String.join("、",book.authors()),Confidence.HIGH));
        if(book.summary()!=null&&!book.summary().isBlank())fields.put("summary",FieldValue.of(book.summary(),Confidence.HIGH));
        if(!book.categories().isEmpty())fields.put("categories",FieldValue.of(book.categories(),Confidence.HIGH));
        if(!book.tags().isEmpty())fields.put("tags",FieldValue.of(book.tags(),Confidence.HIGH));
        if(book.completion()!=null)fields.put("completionStatus",FieldValue.of(book.completion(),Confidence.HIGH));
        if(book.biography()!=null&&!book.biography().isBlank()&&book.authors().contains(book.profileName()))
            fields.put("authorProfiles",FieldValue.of(List.of(Map.of("name",book.profileName(),"source","bookwalker","url",BookwalkerClient.BASE+"/product/"+book.id(),"biography",book.biography())),Confidence.HIGH));
        // A work match does not establish that a local TXT uses this publisher's translation.
        var extra=new LinkedHashMap<String,Object>();extra.put("bookwalkerTitle",book.title());extra.put("bookwalkerUrl",BookwalkerClient.BASE+"/product/"+book.id());
        if(editionVerified){
            fields.put("title",FieldValue.of(book.title(),Confidence.HIGH));
            book.translators().forEach(name->creators.add(Map.of("name",name,"role","TRANSLATOR")));
            book.illustrators().forEach(name->creators.add(Map.of("name",name,"role","ILLUSTRATOR")));
            if(book.publisher()!=null&&!book.publisher().isBlank())fields.put("publisher",FieldValue.of(book.publisher(),Confidence.HIGH));
            if(book.pages()!=null)fields.put("pages",FieldValue.of(book.pages(),Confidence.HIGH));
            String isbn=expectedIsbn!=null?expectedIsbn:book.ebookIsbn()!=null?book.ebookIsbn():book.paperIsbn();
            if(isbn!=null)fields.put("isbn",FieldValue.of(isbn,Confidence.HIGH));
            if(book.series()!=null&&!book.series().isBlank())fields.put("seriesName",FieldValue.of(book.series(),Confidence.HIGH));
            extra.putAll(editionFacts(book));
            fields.put("externalIds",FieldValue.of(List.of(Map.of("source","bookwalker","identifier",book.id(),"url",BookwalkerClient.BASE+"/product/"+book.id())),Confidence.HIGH));
        }
        fields.put("creators",FieldValue.of(creators,Confidence.HIGH));fields.put("extraData",FieldValue.of(extra,Confidence.HIGH));
        return Map.copyOf(fields);
    }
    static Map<String,String> editionFacts(BookwalkerClient.Book book) {
        var extra=new LinkedHashMap<String,String>();
        if(book.paperIsbn()!=null)extra.put("paperIsbn",book.paperIsbn());
        if(book.ebookIsbn()!=null)extra.put("ebookIsbn",book.ebookIsbn());
        if(book.saleDate()!=null&&!book.saleDate().isBlank())extra.put("bookwalkerSaleDate",book.saleDate());
        String isbn=book.ebookIsbn()!=null?book.ebookIsbn():book.paperIsbn();if(isbn!=null)extra.put("isbn",isbn);
        return Map.copyOf(extra);
    }
}
