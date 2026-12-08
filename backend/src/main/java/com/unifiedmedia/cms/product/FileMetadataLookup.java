package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Shared regular-source lookup for recognition and explicit organizer search. No internet capability. */
@Service @RequiredArgsConstructor
public class FileMetadataLookup {
    private final SearchProviderRegistry providers;
    private final SourceSearchService search;
    public record Query(String mediaType,String title,String author,String source,Integer year) {}
    public record Outcome(List<ScraperSearchResult> candidates,List<String> warnings) {}
    public Outcome lookup(Query query) {
        if(query==null||query.mediaType()==null)throw new IllegalArgumentException("请选择内容类型");
        String title=clean(query.title(),512),author=clean(query.author(),256);
        if(title.isBlank()&&author.isBlank())throw new IllegalArgumentException("请填写名称或创作者");
        var available=providers.getProvidersByMediaType(query.mediaType()).stream()
                .filter(p->query.source()==null||query.source().isBlank()||query.source().equals(p.getSource()))
                .sorted(Comparator.comparing(p->p.getSource())).toList();
        if(available.isEmpty()&&query.source()!=null&&!query.source().isBlank())throw new IllegalArgumentException("该类型不支持所选资料来源");
        var found=new ArrayList<ScraperSearchResult>();var warnings=new ArrayList<String>();
        for(var provider:available){
            try{
                String normalized="BOOK".equalsIgnoreCase(query.mediaType())?TitleMatchUtil.cleanSearchQuery(title):title;
                var result=search.search(provider,ScraperSearchRequest.builder().title(normalized).query(normalized.isBlank()?author:normalized).author(author).year(query.year()).build());
                if(result!=null)result.stream().filter(Objects::nonNull).filter(r->r.getAssetDraft()!=null)
                        .filter(r->provider.getSource().equals(r.getSource())).limit(100).forEach(found::add);
            }catch(RuntimeException failure){
                if(Thread.currentThread().isInterrupted())throw failure;
                warnings.add(provider.getLabel()+"暂时无法查询");
            }
        }
        // Display relevance is independent of source priority and never adopts a result.
        // Score once; stable sorting preserves provider order where evidence is tied.
        var ranked=found.stream().map(candidate->new Ranked(candidate,
                TitleMatchUtil.titleSimilarity(title,candidate.getAssetDraft().getTitle()),
                authorMatch(author,candidate.getAssetDraft()),
                query.year()!=null&&query.year().equals(candidate.getAssetDraft().getPublishYear())?1:0))
                // Recognition is a list of plausible matches, not a raw provider dump.
                // This is deliberately looser than automatic adoption (0.85).
                .filter(candidate->title.isBlank() || candidate.title()>=0.65
                        || candidate.author()>0 && candidate.title()>=0.6)
                .sorted(Comparator.comparingDouble(Ranked::title).reversed()
                        .thenComparing(Comparator.comparingInt(Ranked::author).reversed())
                        .thenComparing(Comparator.comparingInt(Ranked::year).reversed()))
                .map(Ranked::candidate).toList();
        return new Outcome(ranked,List.copyOf(warnings));
    }
    private record Ranked(ScraperSearchResult candidate,double title,int author,int year) {}
    private static int authorMatch(String author,AssetDraft draft) {
        if(author.isBlank()||draft.getPendingCreators()==null)return 0;
        var authors=Optional.ofNullable(draft.getPendingCreators().get(CreatorRole.AUTHOR)).orElse(List.of()).stream()
                .filter(Objects::nonNull).map(FileMetadataLookup::normalizeAuthor)
                .filter(value->!value.isEmpty()).toList();
        if(authors.isEmpty())return 0;
        return authors.contains(normalizeAuthor(author))?1:-1;
    }
    private static String normalizeAuthor(String value) {
        return java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
                .replaceAll("\\s+","").toLowerCase(Locale.ROOT);
    }
    private static String clean(String value,int max){
        if(value==null)return "";
        if(value.length()>max||value.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("查询内容无效或过长");
        return value.trim();
    }
}
