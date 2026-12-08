package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.InternetEvidenceExtractor;
import com.unifiedmedia.cms.plugin.InternetMetadataExtractionService;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookInternetStageTest {
    final OrganizerInternetService internet=mock(OrganizerInternetService.class);
    final BookInternetStage stage=new BookInternetStage(internet);
    BookInternetStage.Input input(boolean enabled,boolean skipped,boolean matched) {
        var draft=new AssetDraft();draft.setTitleDirect("作品");
        return new BookInternetStage.Input(UUID.randomUUID(),UUID.randomUUID(),enabled,skipped,matched,draft,new BookDetailDraft(),List.of());
    }
    InternetMetadataExtractionService.Supplement result(boolean reviewed,Map<String,FieldValue> fields) {
        var report=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.NEEDS_REVIEW,
                List.of(),null,"FIELD_CONFLICT",Set.of("summary"),List.of(),1,0,0,null);
        return new InternetMetadataExtractionService.Supplement(
                new InternetMetadataExtractionService.Result(report,List.of(),List.of(),null),
                new EnrichmentResult("internet-metadata",fields),reviewed);
    }
    @Test void inactiveSkippedMatchedAndLockedNeverCallNetwork() {
        assertThat(stage.execute(input(false,false,false),()->{}).status()).isEqualTo(BookInternetStage.Status.DISABLED);
        assertThat(stage.execute(input(true,true,false),()->{}).status()).isEqualTo(BookInternetStage.Status.USER_SKIPPED);
        assertThat(stage.execute(input(true,false,true),()->{}).status()).isEqualTo(BookInternetStage.Status.SOURCE_MATCHED);
        var locked=input(true,false,false);locked.asset().setAutomationLocked(true);
        assertThat(stage.execute(locked,()->{}).status()).isEqualTo(BookInternetStage.Status.LOCKED);
        verifyNoInteractions(internet);
    }
    @Test void pendingSelectionIsPersistedBeforeReturningAndHasNoAdoptedPatch() {
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(false,Map.of()));
        var input=input(true,false,false);var found=stage.execute(input,()->{});
        assertThat(found.status()).isEqualTo(BookInternetStage.Status.NEEDS_SELECTION);
        assertThat(found.patch()).isNull();assertThat(found.selection().sourceId()).isEqualTo("internet-metadata");
        var order=inOrder(internet);order.verify(internet).supplement(eq(input.runId()),eq(input.taskId()),any(),any(),anyMap(),anySet());
        order.verify(internet).requestReview(eq(input.runId()),eq(input.taskId()),any(),anyMap());
    }
    @Test void authorConflictIsCarriedWithTheSingleInternetCandidate() {
        var report = new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.NEEDS_REVIEW,
                List.of(new InternetEvidenceExtractor.Candidate(Map.of())), null, "AUTHOR_CONFLICT",
                Set.of(), List.of(), 1, 0, 0, null);
        when(internet.supplement(any(), any(), any(), any(), anyMap(), anySet())).thenReturn(
                new InternetMetadataExtractionService.Supplement(new InternetMetadataExtractionService.Result(
                        report, List.of(), List.of(), null), new EnrichmentResult("internet-metadata", Map.of()), false));
        var found = stage.execute(input(true, false, false), () -> {});
        assertThat(found.selection().matchReason()).isEqualTo(TitleMatchUtil.MatchReason.AUTHOR_CONFLICT);
        assertThat(found.selection().candidateCount()).isEqualTo(1);
    }
    @Test void reviewedPatchOnlyFillsMissingUnlockedFieldsWithoutMutatingDrafts() {
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(true,Map.of(
                "title",FieldValue.of("不能覆盖",Confidence.HIGH),"summary",FieldValue.of("不能写入锁字段",Confidence.HIGH),
                "author",FieldValue.of("补充作者",Confidence.HIGH))));
        var input=input(true,false,false);input.asset().getLockedFields().add("summary");
        var found=stage.execute(input,()->{});
        assertThat(found.status()).isEqualTo(BookInternetStage.Status.FOUND);
        assertThat(found.patch().fields()).containsOnlyKeys("author");
        assertThat(input.asset().getAuthor()).isNull();assertThat(input.asset().getTitle()).isEqualTo("作品");
        verify(internet,never()).requestReview(any(),any(),any(),anyMap());
    }
    @Test void internetTagsAlsoReuseLibrarySpellingAndChineseAliases() {
        var vocabulary=mock(com.unifiedmedia.cms.pipeline.spi.VocabularyProvider.class);
        when(vocabulary.snapshot("BOOK")).thenReturn(new BookMetadataVocabulary(List.of(),List.of("百合","AI")));
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(true,Map.of(
                "tags",FieldValue.of(List.of("Girls' Love","ａｉ","新标签"),Confidence.MEDIUM))));
        var patch=new BookInternetStage(internet,vocabulary).execute(input(true,false,false),()->{}).patch();
        assertThat(patch.fields().get("tags").value()).isEqualTo(List.of("百合","AI","新标签"));
    }
    @Test void cancellationBeforeRequestAndAfterDurableResultNeverAdoptsOrRequestsReview() {
        assertThatThrownBy(()->stage.execute(input(true,false,false),()->{throw new CancellationException();}))
                .isInstanceOf(CancellationException.class);
        verifyNoInteractions(internet);
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(false,Map.of()));
        var count=new AtomicInteger();
        assertThatThrownBy(()->stage.execute(input(true,false,false),()->{if(count.incrementAndGet()==3)throw new CancellationException();}))
                .isInstanceOf(CancellationException.class);
        verify(internet,times(1)).supplement(any(),any(),any(),any(),anyMap(),anySet());
        verify(internet,never()).requestReview(any(),any(),any(),anyMap());
    }
    @Test void lockedCreatorsAreNotAnActionableGap() {
        var base=input(true,false,false);base.asset().setSummary("已有简介");
        base.asset().getPendingTagNames().add("标签");base.asset().getPendingCategoryNames().add("分类");
        base.asset().getLockedFields().add("creators");
        assertThat(stage.execute(base,()->{}).status()).isEqualTo(BookInternetStage.Status.COMPLETE);
        verifyNoInteractions(internet);
        base.asset().getLockedFields().clear();
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(true,Map.of()));
        stage.execute(base,()->{});
        verify(internet).supplement(eq(base.runId()),eq(base.taskId()),any(),any(),anyMap(),anySet());
    }
    @Test void missingIdentityNeverStartsSearch() {
        var base=input(true,false,false);base.asset().setTitleDirect(null);
        assertThat(stage.execute(base,()->{}).status()).isEqualTo(BookInternetStage.Status.MISSING_TITLE);
        verifyNoInteractions(internet);
    }
    /** 2026-11-23 目录名污染轮：外部搜索词必须逐字取自已定案作品题名——
     *  题名在提取层拆净后，搜索词随之干净，不会再把文案带进搜索与来源匹配。 */
    @Test void searchIdentityCarriesTheAdoptedWorkTitleVerbatim() {
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(result(false,Map.of()));
        var base=input(true,false,false);base.asset().setTitleDirect("余生为期");
        stage.execute(base,()->{});
        var identity=org.mockito.ArgumentCaptor.forClass(InternetEvidenceExtractor.Identity.class);
        verify(internet).supplement(eq(base.runId()),eq(base.taskId()),identity.capture(),any(),anyMap(),anySet());
        assertThat(identity.getValue().title()).isEqualTo("余生为期");
    }
    @Test void providerFailuresPreserveOriginalIdentityAndDoNotAdoptPartialResults() {
        for(var code:com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.values()) {
            reset(internet);
            var input=input(true,false,false);
            input.asset().addCreator(CreatorRole.AUTHOR,"原作者");
            var error=new com.unifiedmedia.cms.pipeline.spi.AiCapabilityException(code);
            when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenThrow(error);
            assertThatThrownBy(()->stage.execute(input,()->{})).isSameAs(error);
            assertThat(input.asset().getTitle()).isEqualTo("作品");
            assertThat(input.asset().getAuthor()).isEqualTo("原作者");
            assertThat(input.asset().getSummary()).isNull();
            verify(internet,never()).requestReview(any(),any(),any(),anyMap());
        }
    }
    @Test void successfulEvidenceDoesNotHideFailureOfAnotherSearchProvider() {
        var base=result(true,Map.of("summary",FieldValue.of("补充简介",Confidence.HIGH)));
        var partial=new InternetMetadataExtractionService.Supplement(
                new InternetMetadataExtractionService.Result(base.result().extraction(),List.of(
                        new com.unifiedmedia.cms.plugin.InternetSearchService.Attempt("first","FOUND",1),
                        new com.unifiedmedia.cms.plugin.InternetSearchService.Attempt("second","AUTH",0)),List.of(),null),base.patch(),true);
        when(internet.supplement(any(),any(),any(),any(),anyMap(),anySet())).thenReturn(partial);
        var found=stage.execute(input(true,false,false),()->{});
        assertThat(found.status()).isEqualTo(BookInternetStage.Status.FOUND);
        assertThat(found.patch().fields()).containsOnlyKeys("summary");
        assertThat(found.warning()).isTrue();assertThat(found.partialSearchFailure()).isTrue();
    }
}
