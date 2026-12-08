package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.InternetEvidenceExtractor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Explicit optional internet stage. The host service owns frozen credentials and durable paid-call results. */
@Service
public class BookInternetStage {
    private final OrganizerInternetService internet;
    private final com.unifiedmedia.cms.pipeline.spi.VocabularyProvider vocabulary;
    public BookInternetStage(OrganizerInternetService internet) { this(internet,null); }
    @org.springframework.beans.factory.annotation.Autowired
    public BookInternetStage(OrganizerInternetService internet,com.unifiedmedia.cms.pipeline.spi.VocabularyProvider vocabulary) {
        this.internet=internet;this.vocabulary=vocabulary;
    }

    public record Input(UUID runId,UUID taskId,boolean enabled,boolean skipped,boolean sourceMatched,
                        AssetDraft asset,BookDetailDraft book,List<?> patches) {
        public Input { patches=List.copyOf(patches); }
    }
    public enum Status { DISABLED, USER_SKIPPED, SOURCE_MATCHED, LOCKED, COMPLETE, MISSING_TITLE,
                         NEEDS_SELECTION, FOUND, NO_NEW_FIELDS, NOT_FOUND, ERROR }
    public record Result(Status status,EnrichmentResult patch,SourceArbitrationRequest selection,
                         boolean partialSearchFailure,com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Result evidence,
                         com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code failureCode) {
        public Result(Status status,EnrichmentResult patch,SourceArbitrationRequest selection,boolean partialSearchFailure,com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Result evidence){this(status,patch,selection,partialSearchFailure,evidence,null);}
        public Result(Status status,EnrichmentResult patch,SourceArbitrationRequest selection,boolean partialSearchFailure){this(status,patch,selection,partialSearchFailure,null);}
        public boolean warning() { return partialSearchFailure || status==Status.MISSING_TITLE || status==Status.NOT_FOUND || status==Status.ERROR
                || evidence!=null&&evidence.details()!=null&&(evidence.details().failed()>0||evidence.details().unavailable()); }
    }

    public Result execute(Input input,Runnable cancellation) {
        Objects.requireNonNull(input);Objects.requireNonNull(cancellation);
        cancellation.run();
        if(!input.enabled())return skipped(Status.DISABLED);
        if(input.skipped())return skipped(Status.USER_SKIPPED);
        if(input.sourceMatched())return skipped(Status.SOURCE_MATCHED);
        var draft=input.asset();
        if(draft!=null && draft.isAutomationLocked())return skipped(Status.LOCKED);
        var values=new LinkedHashMap<String,Object>();var locks=new HashSet<String>();
        if(draft!=null) {
            values.put("title",draft.getTitle());values.put("author",draft.getAuthor());values.put("summary",draft.getSummary());
            var tags=new LinkedHashSet<>(draft.getCurrentTags());tags.addAll(draft.getPendingTagNames());values.put("tags",tags);
            var categories=new LinkedHashSet<>(draft.getCurrentCategories());categories.addAll(draft.getPendingCategoryNames());values.put("categories",categories);
            for(String field:List.of("title","author","summary","tags","categories","publisher","language"))
                if(draft.isFieldLocked(field))locks.add(field);
        }
        if(input.book()!=null) {
            values.put("publisher",input.book().getPublisher());values.put("language",input.book().getLanguage());
            for(String field:List.of("publisher","language"))if(input.book().isFieldLocked(field))locks.add(field);
        }
        if(draft!=null&&draft.isFieldLocked("creators"))locks.add("author");
        MetadataPatchMerger.mergeValues(input.patches(),MetadataPatchMerger.DEFAULT_THRESHOLD)
                .forEach((name,value)->{if(!locks.contains(name))values.put(name,value.value());});
        // WEB-SEARCH 2026-10-16: source matching controls fallback; retired per-field settings
        // must not silently disable an explicitly enabled fallback search.
        var policy=new MetadataSupplementPolicy(true,List.of("author","summary","tags","categories"));
        if(policy.missingFields(values).stream().noneMatch(field->!locks.contains(field)))return skipped(Status.COMPLETE);
        if(!(values.get("title") instanceof String title) || title.isBlank())return skipped(Status.MISSING_TITLE);
        String author=values.get("author") instanceof String text?text:null;
        var identity=new InternetEvidenceExtractor.Identity(title,author);
        cancellation.run();
        var found=internet.supplement(Objects.requireNonNull(input.runId()),Objects.requireNonNull(input.taskId()),
                identity,policy,values,locks);
        // The paid result is already durable before cancellation can interrupt its adoption.
        cancellation.run();
        var report=found.result().extraction();
        if(report.status()==InternetEvidenceExtractor.Status.NEEDS_REVIEW && !found.manuallyReviewed()) {
            internet.requestReview(input.runId(),input.taskId(),identity,values);
            var matchReason=switch(Objects.toString(report.reason(),"")) {
                case "AUTHOR_CONFLICT" -> TitleMatchUtil.MatchReason.AUTHOR_CONFLICT;
                case "AUTHOR_UNVERIFIED" -> TitleMatchUtil.MatchReason.AUTHOR_UNVERIFIED;
                case "NO_TITLE_MATCH" -> TitleMatchUtil.MatchReason.NO_TITLE_MATCH;
                case "MULTIPLE_MATCHES" -> TitleMatchUtil.MatchReason.MULTIPLE_MATCHES;
                default -> null;
            };
            return new Result(Status.NEEDS_SELECTION,null,new SourceArbitrationRequest(OrganizerInternetService.REVIEW_SOURCE,
                    title,author,report.candidates().size(),List.of(),matchReason),false,found.result());
        }
        boolean partial=found.result().attempts().stream()
                .anyMatch(attempt->!Set.of("FOUND","EMPTY","QUOTA","LOCAL_LIMIT").contains(attempt.status()));
        var patch=MetadataSupplementPolicy.missingOnly(found.patch(),values,locks);
        var names=vocabulary==null?BookMetadataVocabulary.EMPTY:vocabulary.snapshot("BOOK");
        patch=BookTaxonomy.normalize(patch,names);
        boolean hasCover=!coverUrls(found.result()).isEmpty();
        return new Result(!patch.fields().isEmpty()||hasCover?Status.FOUND:found.manuallyReviewed()?Status.NO_NEW_FIELDS:Status.NOT_FOUND,
                patch.fields().isEmpty()?null:patch,null,partial,found.result());
    }
    public static List<String> coverUrls(com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Result result) {
        return result!=null&&result.details()!=null?result.details().covers():List.of();
    }
    private static Result skipped(Status status) { return new Result(status,null,null,false); }
}
