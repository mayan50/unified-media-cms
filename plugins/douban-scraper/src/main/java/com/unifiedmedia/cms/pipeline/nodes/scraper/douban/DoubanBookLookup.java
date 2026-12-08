package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import java.util.*;

/** Publication matching independent of graph execution and output ports. */
public final class DoubanBookLookup {
    @FunctionalInterface public interface Search { List<ScrapeCandidate> find(String query); }
    @FunctionalInterface public interface Details { ScrapeCandidate fetch(ScrapeCandidate candidate); }
    public enum Status { FOUND, NOT_FOUND, NEEDS_SELECTION }
    public record Result(Status status, ScrapeCandidate detail, SourceArbitrationRequest selection) {}
    private final Search search;
    private final Details details;
    public DoubanBookLookup(Search search, Details details) {
        this.search = Objects.requireNonNull(search);
        this.details = Objects.requireNonNull(details);
    }

    public Result lookup(String title, String author, String isbn, String externalId) {
        String expectedIsbn = BookIsbn.canonical(isbn);
        if (externalId != null && !externalId.isBlank()) {
            var detail = details.fetch(new ScrapeCandidate("douban", externalId, title, null, null,
                    List.of(), List.of(), Map.of()));
            if (expectedIsbn != null && !sameIsbn(expectedIsbn, detail))
                return selection(expectedIsbn, author, List.of(detail), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED);
            return new Result(Status.FOUND, Objects.requireNonNull(detail), null);
        }
        if ((title == null || title.isBlank()) && expectedIsbn == null)
            throw new IllegalArgumentException("查找豆瓣资料需要作品名称或ISBN");
        String query = expectedIsbn == null ? TitleMatchUtil.cleanSearchQuery(title) : expectedIsbn;
        var candidates = List.copyOf(search.find(query));
        // Public suggestions may index the title but return nothing for a valid ISBN.
        // Title discovery is only a fallback; detail ISBN still decides the edition.
        if (candidates.isEmpty() && expectedIsbn!=null && title!=null && !title.isBlank()) {
            String titleQuery=TitleMatchUtil.cleanSearchQuery(title);
            if (!titleQuery.isBlank() && !query.equals(titleQuery)) candidates=List.copyOf(search.find(titleQuery));
        }
        if (candidates.isEmpty()) return new Result(Status.NOT_FOUND, null, null);
        if (expectedIsbn != null) {
            var exact = new ArrayList<ScrapeCandidate>();
            for (var candidate : candidates) {
                var detail = details.fetch(candidate);
                if (sameIsbn(expectedIsbn, detail)) exact.add(detail);
            }
            if (exact.size() == 1) return new Result(Status.FOUND, exact.get(0), null);
            return selection(query, author, exact.isEmpty() ? candidates : exact, exact.isEmpty()
                    ? TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED : TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS);
        }
        var match = TitleMatchUtil.match(title, author, candidates);
        if (match.candidate() != null) {
            var detail = Objects.requireNonNull(details.fetch(match.candidate()));
            var checked = TitleMatchUtil.match(title, author, List.of(detail));
            if (checked.candidate() == null) return selection(query, author, List.of(detail), checked.reason());
            return new Result(Status.FOUND, detail, null);
        }
        return selection(query, author, candidates, match.reason());
    }

    private boolean sameIsbn(String expected, ScrapeCandidate detail) {
        return detail.extraData() != null && expected.equals(BookIsbn.canonical(detail.extraData().get("isbn")));
    }
    private Result selection(String query, String author, List<ScrapeCandidate> candidates, TitleMatchUtil.MatchReason reason) {
        var summaries = candidates.stream().limit(10)
                .map(c -> SourceArbitrationRequest.CandidateSummary.fromScrapeCandidate("douban", c))
                .toList();
        return new Result(Status.NEEDS_SELECTION, null, new SourceArbitrationRequest("douban", query, author,
                candidates.size(), candidates.stream().map(ScrapeCandidate::title).filter(Objects::nonNull).limit(5).toList(),
                reason, summaries));
    }
}
