package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.content.BookInputReuseService;
import com.unifiedmedia.cms.service.AssetDecisionService;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercise the actual terminal-status decision, not a duplicate formula in a test. */
class BookTaskExecutionWarningTest {
    @Test void incompleteMatchedSourceKeepsSuccessfulResult() throws Exception { execute(false,List.of(),0,"SUCCESS"); }
    @Test void matchedSourceWithDetailNoticeKeepsSuccessfulResult() throws Exception { execute(true,List.of("private detail error"),0,"SUCCESS"); }
    @Test void optionalUnreadableCoverKeepsSuccessfulResultAndReceipt() throws Exception { execute(true,List.of(),1,"SUCCESS"); }
    @Test void completeSourceWithoutWarningsRemainsSuccessful() throws Exception { execute(true,List.of(),0,"SUCCESS"); }
    @Test void recoveredTextRemainsCompletedWithVisibleWarning() throws Exception { execute(true,List.of(),0,"WARN",List.of("正文有1处编码损坏，已用�标记，请核对")); }
    @Test void failedSecondarySourceAfterMatchIsInformational() throws Exception {
        var findings = execute(true, List.of(), 0, "SUCCESS", List.of(), true, true);
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && f.code().startsWith("SOURCE_UNAVAILABLE:")));
        assertTrue(findings.stream().noneMatch(f -> f.summary().contains("private diagnostic")));
        assertFalse(OutcomeFinding.hasWarning(findings));
    }
    @Test void allSourcesErroredWithCompleteLocalMetadataStaysInformational() throws Exception {
        var findings = execute(true, List.of(), 0, "SUCCESS", List.of(), false, true);
        assertFalse(OutcomeFinding.hasWarning(findings));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && "NO_METADATA_MATCH".equals(f.code())));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && f.code().startsWith("SOURCE_UNAVAILABLE:")));
    }
    @Test void noSourceMatchWithCompleteLocalMetadataStaysInformational() throws Exception {
        var findings = execute(true, List.of(), 0, "SUCCESS", List.of(), false, false);
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && "NO_METADATA_MATCH".equals(f.code())));
    }
    @Test void allSourcesErroredWithMissingCoreFieldsStillWarns() {
        var observations = mock(BookTaskContentWorkflow.Observations.class, RETURNS_DEEP_STUBS);
        when(observations.information().identity().assistance()).thenReturn("DISABLED");
        when(observations.information().file().warnings()).thenReturn(List.of());
        when(observations.selected()).thenReturn(null);
        when(observations.internet()).thenReturn(null);
        when(observations.supplements()).thenReturn(List.of());
        when(observations.metadata().missing()).thenReturn(List.of(
                new MetadataCompletenessChecker.MissingMetadataField("author", "作者")));
        when(observations.sources()).thenReturn(new BookMetadataStage.Result(List.of(
                new BookMetadataStage.SourceResult("fanqie",
                        new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR, Map.of(), null, false, List.of("private"), null),
                        "番茄小说")), false));
        var findings = BookOutcomeFindings.evaluate(new BookOutcomeFindings.Input(
                observations, new BookCoverPreparationStage.Result(List.of(), 0), false, null, false, false, false, false));
        assertTrue(OutcomeFinding.hasWarning(findings));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.WARN && "NO_METADATA_MATCH".equals(f.code())));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && f.code().startsWith("SOURCE_UNAVAILABLE:")));
    }
    @Test void blankPagesAndNormalizationKeepSuccessfulResult() throws Exception {
        execute(true, List.of(), 0, "SUCCESS", List.of(
                "OCR空白页：1页（第5页），原页已保留", "OCR文字已归一化：半角标点转全角1处、繁体转简体0处"));
    }
    @Test void lowConfidencePagesRequireReview() throws Exception {
        var findings = execute(true, List.of(), 0, "WARN", List.of("2页识别置信度偏低（第129、139页）"));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.WARN && "CONTENT_INTEGRITY".equals(f.code())));
    }
    @Test void enabledOnlineSupplementThatDidNotQueryDoesNotWarn() {
        for (var status : List.of(BookInternetStage.Status.COMPLETE, BookInternetStage.Status.LOCKED,
                BookInternetStage.Status.USER_SKIPPED)) {
            var internet = new BookInternetStage.Result(status, null, null, false);
            var observations = new BookTaskContentWorkflow.Observations(null, null, null, internet, List.of(), null);
            var findings = BookOutcomeFindings.evaluate(new BookOutcomeFindings.Input(
                    observations, null, false, null, false, false, false, false));
            assertTrue(findings.isEmpty(), status.name());
        }
    }
    @Test void completedOnlineSearchWithoutMatchAndNoBookSourcesWarns() {
        var evidence = new com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Result(null,
                List.of(new com.unifiedmedia.cms.plugin.InternetSearchService.Attempt("search", "EMPTY", 0)),
                List.of(), null);
        var internet = new BookInternetStage.Result(BookInternetStage.Status.NOT_FOUND, null, null, false, evidence);
        var observations = new BookTaskContentWorkflow.Observations(null, null, null, internet, List.of(), null);
        var findings = BookOutcomeFindings.evaluate(new BookOutcomeFindings.Input(
                observations, null, false, null, false, false, false, false));
        assertEquals(List.of("NO_METADATA_MATCH"), findings.stream().map(OutcomeFinding::code).toList());
    }
    @Test void assistantFallbackDoesNotTurnMatchedBookIntoWarning() {
        var observations = mock(BookTaskContentWorkflow.Observations.class, RETURNS_DEEP_STUBS);
        when(observations.information().identity().assistance()).thenReturn("FAILED");
        when(observations.information().file().warnings()).thenReturn(List.of());
        when(observations.sources()).thenReturn(new BookMetadataStage.Result(List.of(
                new BookMetadataStage.SourceResult("jjwxc",
                        new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND, Map.of(), null, true, List.of(), null),
                        "晋江文学城")), false));
        when(observations.metadata().missing()).thenReturn(List.of());
        when(observations.supplements()).thenReturn(List.of());
        var findings = BookOutcomeFindings.evaluate(new BookOutcomeFindings.Input(
                observations, new BookCoverPreparationStage.Result(List.of(), 0), false, null, false, false, false, false));
        assertFalse(OutcomeFinding.hasWarning(findings));
        assertTrue(findings.stream().anyMatch(f -> f.level() == OutcomeFinding.Level.INFO && "ASSISTANT_FALLBACK".equals(f.code())));
    }

    private List<OutcomeFinding> execute(boolean complete,List<String> warnings,int unreadable,String expected) throws Exception {
        return execute(complete,warnings,unreadable,expected,List.of());
    }
    private List<OutcomeFinding> execute(boolean complete,List<String> warnings,int unreadable,String expected,List<String> readWarnings) throws Exception {
        return execute(complete, warnings, unreadable, expected, readWarnings, true, false);
    }
    @SuppressWarnings("unchecked")
    private List<OutcomeFinding> execute(boolean complete, List<String> warnings, int unreadable, String expected,
                         List<String> readWarnings, boolean matched, boolean secondSourceFailed) throws Exception {
        var runId=UUID.randomUUID();var taskId=UUID.randomUUID();var worker=UUID.randomUUID();
        var state=mock(BookTaskExecutionStore.class);var inputs=mock(BookSourceSnapshot.class);
        var workflow=mock(BookTaskContentWorkflow.class);var publish=mock(BookTaskPublicationWorkflow.class);
        var temporary=mock(TemporaryFileService.class,RETURNS_DEEP_STUBS);
        when(temporary.releaseWorkspace(taskId).complete()).thenReturn(true);
        var task=new BookTaskExecution(state,inputs,workflow,publish,temporary,mock(PipelineCancellationGuard.class),
                mock(PipelineSourceArbitrationRepository.class),mock(PipelineMetadataDecisionRepository.class),
                mock(AssetDecisionService.class),mock(BookExecutionCancellation.class),mock(BookInputReuseService.class),mock(com.unifiedmedia.cms.library.service.LibraryPublicationIndexer.class),mock(BookOriginalPublication.class,RETURNS_DEEP_STUBS),mock(com.unifiedmedia.cms.library.service.PortableOutputService.class),
                // 直跑内联调度器：三段在调用线程上顺序执行，保持本单测的确定性
                // （不依赖线程池；生产路径的队列语义由调度器与集成测试覆盖）。
                new com.unifiedmedia.cms.pipeline.schedule.WorkScheduler() {
                    @Override public <R> java.util.concurrent.CompletableFuture<R> submit(com.unifiedmedia.cms.pipeline.schedule.WorkRequest<R> work) {
                        var outcome=new java.util.concurrent.CompletableFuture<R>();
                        try { outcome.complete(work.execution().call()); }
                        catch(Throwable failure) { outcome.completeExceptionally(failure); }
                        return outcome;
                    }
                @Override public boolean exceedsStagingBudget(long bytes) { return false; }
                @Override public boolean tryAccountStaging(long bytes) { return true; }
                @Override public void releaseStaging(long bytes) { }
                @Override public int cancelPending(Object group) { return 0; }
            });
        var file=VfsFile.builder().format(MediaFormat.TXT).build();
        var captured=mock(BookSourceSnapshot.Captured.class);when(captured.file()).thenReturn(file);
        when(inputs.capture(any(),any(),any(),any(),anyLong())).thenReturn(captured);
        var lease=new BookTaskExecutionStore.Lease(runId,taskId,worker);
        when(state.begin(any(),any(),any())).thenReturn(Optional.of(lease));
        var plan=mock(BookRunConfiguration.Plan.class,RETURNS_DEEP_STUBS);
        when(plan.analysis()).thenReturn(new BookRunConfiguration.Analysis(false,false));
        when(plan.publication().sourceAction()).thenReturn(com.unifiedmedia.cms.pipeline.core.SourceFileAction.NONE);
        var saved=mock(BookTaskContentWorkflow.Saved.class,RETURNS_DEEP_STUBS);
        when(saved.observations().information().identity().assistance()).thenReturn("DISABLED");
        when(saved.observations().information().file().warnings()).thenReturn(readWarnings);
        when(saved.observations().selected()).thenReturn(null);
        when(saved.observations().internet()).thenReturn(null);
        when(saved.observations().metadata().missing()).thenReturn(List.of());
        when(saved.observations().supplements()).thenReturn(List.of());
        var sources = new ArrayList<BookMetadataStage.SourceResult>();
        if (matched) sources.add(new BookMetadataStage.SourceResult("jjwxc",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND, Map.of(), null, complete, warnings, null),
                "晋江文学城"));
        if (!matched && !secondSourceFailed) sources.add(new BookMetadataStage.SourceResult("jjwxc",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null),
                "晋江文学城"));
        if (secondSourceFailed) sources.add(new BookMetadataStage.SourceResult("fanqie",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR, Map.of(), null, false,
                        List.of("private diagnostic"), null),
                "番茄小说"));
        when(saved.observations().sources()).thenReturn(new BookMetadataStage.Result(sources, false));
        var covers=new BookCoverPreparationStage.Result(List.of(),unreadable);
        when(saved.covers()).thenReturn(covers);
        when(workflow.execute(any(),any(),any(),any(),any(),any(),anyBoolean(),any(),any(),anyBoolean()))
                .thenAnswer(call->{call.<BookTaskContentWorkflow.Observer>getArgument(8).coversPrepared(covers);return saved;});
        var executed=mock(BookPublicationStage.Executed.class,RETURNS_DEEP_STUBS);
        when(publish.execute(any(),any(),any(),any(),any(),any(),any(),any(),anyBoolean(),any())).thenReturn(executed);
        assertEquals(expected,task.execute(runId,worker,plan,file).status());
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(state).findings(eq(lease), captor.capture());
        verify(state).finish(lease,expected,null);
        verify(state).covers(lease,covers);
        return (List<OutcomeFinding>) captor.getValue();
    }
}
