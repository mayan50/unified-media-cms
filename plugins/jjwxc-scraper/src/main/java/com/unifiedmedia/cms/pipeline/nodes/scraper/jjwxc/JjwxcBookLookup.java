package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.JjwxcDetailClient.DetailResult;
import java.util.*;

/** Source business operation; transport failure is not a successful empty search. */
public final class JjwxcBookLookup {
    @FunctionalInterface public interface Search { List<ScrapeCandidate> find(String title,String author) throws Exception; }
    @FunctionalInterface public interface Details { DetailResult fetch(ScrapeCandidate candidate) throws Exception; }
    public enum Status { FOUND, NOT_FOUND, NEEDS_SELECTION }
    public record Result(Status status,DetailResult detail,SourceArbitrationRequest selection) {}
    private final Search search;
    private final Details details;
    public JjwxcBookLookup(Search search,Details details){this.search=Objects.requireNonNull(search);this.details=Objects.requireNonNull(details);}

    public Result lookup(String title,String author,String explicitId) throws Exception {
        if(explicitId!=null&&!explicitId.isBlank()) {
            var detail=details.fetch(new ScrapeCandidate("jjwxc",explicitId,null,null,null,null,null,Map.of()));
            return new Result(Status.FOUND,Objects.requireNonNull(detail),null);
        }
        if(title==null||title.isBlank())throw new IllegalArgumentException("查找晋江资料需要作品名称");
        String query=TitleMatchUtil.cleanSearchQuery(title);
        var candidates=List.copyOf(search.find(query,author));
        if(candidates.isEmpty())return new Result(Status.NOT_FOUND,null,null);
        var match=TitleMatchUtil.match(query,author,candidates);
        if(match.candidate()!=null)return new Result(Status.FOUND,Objects.requireNonNull(details.fetch(match.candidate())),null);
        var summaries=candidates.stream().limit(10)
                .map(c->SourceArbitrationRequest.CandidateSummary.fromScrapeCandidate("jjwxc",c)).toList();
        return new Result(Status.NEEDS_SELECTION,null,new SourceArbitrationRequest("jjwxc",query,author,candidates.size(),
                candidates.stream().map(ScrapeCandidate::title).filter(Objects::nonNull).limit(5).toList(),match.reason(),summaries));
    }
}
