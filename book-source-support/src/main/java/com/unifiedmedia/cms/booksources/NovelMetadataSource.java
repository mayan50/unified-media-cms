package com.unifiedmedia.cms.booksources;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import java.util.*;

/** Reuses the host's matching and arbitration rules; contains no site-specific parsing. */
public abstract class NovelMetadataSource implements BookMetadataPlugin {
    private final String source, configurationId, label;
    private final PublicNovelClient.Factory clients;
    protected NovelMetadataSource(String source, String configurationId, String label, PublicNovelClient.Factory clients) {
        this.source = source; this.configurationId = configurationId; this.label = label; this.clients = clients;
    }
    public final String sourceId() { return source; }
    public final Declaration declaration() {
        return new Declaration(configurationId, label, true,
                new PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()), Set.of()), Set.of());
    }
    public final Result lookup(Input input) {
        var client = clients.create(input.cache(), input.cancellationCheckpoint());
        PublicNovelClient.Book book;
        if (input.externalId() != null && !input.externalId().isBlank()) book = client.detail(input.externalId());
        else {
            var page = client.search(input.title());
            if (page.books().isEmpty()) return new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
            var match = TitleMatchUtil.match(input.title(), input.author(), page.books().stream().map(b -> b.candidate(source)).toList());
            if (match.reason() == TitleMatchUtil.MatchReason.NO_TITLE_MATCH)
                return new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
            // An exact title plus author can establish identity despite unrelated results on later pages.
            boolean incompleteIdentity = page.hasMore() && (input.author() == null || input.author().isBlank());
            if (match.candidate() == null || incompleteIdentity)
                return new Result(Status.NEEDS_SELECTION, Map.of(), null, false,
                        incompleteIdentity ? List.of("还有更多结果，请补充作者或选择作品") : List.of(),
                        new SourceArbitrationRequest(source, input.title(), input.author(), page.books().size(),
                                page.books().stream().limit(5).map(PublicNovelClient.Book::title).toList(),
                                match.candidate() == null ? match.reason() : null,
                                page.books().stream().limit(10).map(b -> toSummary(source, b)).toList()));
            book = client.detail(match.candidate().externalId());
            var verified = TitleMatchUtil.match(input.title(), input.author(), List.of(book.candidate(source)));
            if (verified.candidate() == null)
                return new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                        new SourceArbitrationRequest(source, input.title(), input.author(), 1, List.of(book.title()),
                                verified.reason(), List.of(toSummary(source, book))));
        }
        return new Result(Status.FOUND, PublicNovelClient.fields(source, book), book.cover(),
                book.summary() != null && !book.summary().isBlank(), List.of(), null);
    }

    private static SourceArbitrationRequest.CandidateSummary toSummary(String source, PublicNovelClient.Book b) {
        return new SourceArbitrationRequest.CandidateSummary(
                source, b.id(), b.title(), List.of(b.author()), b.summary(), null,
                null, null, null, null, null, b.status(), b.categories(), b.tags());
    }
}
