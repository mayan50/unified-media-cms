package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.product.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Fixed dispatch safety. Run state-transition and token fencing have separate real-service/PG tests. */
class PipelineJobServiceCancellationTest {
    final PipelineJobRepository jobs=mock(PipelineJobRepository.class);
    final PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    final PipelineRunRepository runs=mock(PipelineRunRepository.class);
    final PipelineRunService lifecycle=mock(PipelineRunService.class);
    final PipelineCancellationGuard guard=mock(PipelineCancellationGuard.class);
    final PipelineRunCancellationService cancellation=mock(PipelineRunCancellationService.class);
    final JobSourceScanner scanner=mock(JobSourceScanner.class);
    final StorageNodeRepository storage=mock(StorageNodeRepository.class);
    final BookTaskExecution files=mock(BookTaskExecution.class);
    final UUID runId=UUID.randomUUID(),jobId=UUID.randomUUID(),nodeId=UUID.randomUUID(),owner=UUID.randomUUID();
    PipelineRun run;
    PipelineRunService.RunExecutionClaim claim;
    PipelineJobService service;

    void createService(Executor executor) {
        service=new PipelineJobService(jobs,tasks,runs,lifecycle,mock(PipelineTaskNodeLogRepository.class),
                List.of(),executor,scanner,storage,guard,cancellation,
                mock(com.unifiedmedia.cms.security.SensitiveConfigSanitizer.class),
                mock(com.unifiedmedia.cms.content.TaskImageStagingService.class),new com.unifiedmedia.cms.plugin.PluginRuntimeGate(),
                mock(com.unifiedmedia.cms.library.service.LibraryScanService.class),
                mock(com.unifiedmedia.cms.library.service.LibraryScanRunExecution.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"bookTasks",files);
    }
    @BeforeEach void prepare() {
        var settings=new FrozenBookSettings("fixture","1","Reader",Map.of(),Map.of());
        var information=new BookInformationConfiguration.Plan(
                new BookInformationStage.Plan(MediaFormat.TXT,"fixture","1","identity","1","chapters","1"),settings,
                new FrozenBookSettings("identity","1","Identity",Map.of(),Map.of()));
        var plan=new BookRunConfiguration.Plan(1,List.of(new BookTaskContentWorkflow.Plan(information,
                new BookMetadataConfiguration.Plan(List.of()),null,null,false,List.of(),List.of("title"))),
                new BookTaskPublicationWorkflow.Plan(List.of(),PublicationPolicy.defaultPolicy(),nodeId,"/out",Map.of()),true);
        run=PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.RUNNING).executionOwner(owner)
                .inputStorageNodeIdSnapshot(nodeId).inputPathSnapshot("/src")
                .bookPlan(new com.fasterxml.jackson.databind.ObjectMapper().convertValue(plan,Map.class)).build();
        claim=new PipelineRunService.RunExecutionClaim(runId,jobId,run,true,false,owner);
        when(lifecycle.claimForExecution(runId)).thenReturn(claim);
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(jobs.findById(jobId)).thenReturn(Optional.of(PipelineJob.builder().id(jobId).status("RUNNING").build()));
        when(storage.findById(nodeId)).thenReturn(Optional.of(StorageNode.builder().id(nodeId).providerType("LOCAL").build()));
        when(scanner.scanFiles(any(),eq("/src"))).thenReturn(List.of(file("a.txt"),file("b.txt")));
        when(cancellation.tryCompleteCancellation(runId)).thenReturn(
                new PipelineRunCancellationService.CancellationCompletion(runId,PipelineRunStatus.RUNNING,0,0,false,false));
        when(files.executeAsync(any(),any(),any(),any()))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        when(tasks.findByRunIdAndFilePath(any(),any())).thenReturn(Optional.empty());
        createService(Runnable::run);
    }
    VfsFile file(String name) { return VfsFile.builder().storageNodeId(nodeId).remotePath("/src/"+name)
            .fileName(name).format(MediaFormat.TXT).build(); }
    PipelineCancellationException cancelled() {
        return new PipelineCancellationException(runId,PipelineRunStatus.CANCELLING,"cancelled");
    }
    static <R> java.util.concurrent.CompletableFuture<R> failedFuture(Throwable failure) {
        var outcome=new java.util.concurrent.CompletableFuture<R>();
        outcome.completeExceptionally(failure);
        return outcome;
    }
    void noFailureAndReleased() {
        verify(lifecycle,never()).markRunFailed(any(),any());
        verify(lifecycle).releaseExecution(claim);
    }
    @Test void deniedClaimDoesNotScanOrExecute() {
        when(lifecycle.claimForExecution(runId)).thenReturn(new PipelineRunService.RunExecutionClaim(runId,jobId,null,false,false,null));
        service.executeRun(runId);verifyNoInteractions(scanner,files);
        verify(lifecycle,never()).markRunFailed(any(),any());
    }
    @Test void cancelledAfterClaimDoesNotStartWork() {
        run.setStatus(PipelineRunStatus.CANCELLING);
        service.executeRun(runId);verifyNoInteractions(scanner,files);noFailureAndReleased();
    }
    @Test void cancellationAtEntryDoesNotScan() {
        doThrow(cancelled()).when(guard).throwIfCancellationRequested(runId);
        service.executeRun(runId);verifyNoInteractions(scanner,files);noFailureAndReleased();
    }
    @Test void cancellationBeforeScanDoesNotReadSource() {
        doNothing().doThrow(cancelled()).when(guard).throwIfCancellationRequested(runId);
        service.executeRun(runId);verifyNoInteractions(scanner,files);noFailureAndReleased();
    }
    @Test void cancellationAfterScanDoesNotExecuteFiles() {
        when(scanner.scanFiles(any(),any())).thenAnswer(call->{
            doThrow(cancelled()).when(guard).throwIfCancellationRequested(runId);
            return List.of(file("a.txt"));
        });
        service.executeRun(runId);verify(scanner).scanFiles(any(),any());verifyNoInteractions(files);noFailureAndReleased();
    }
    @Test void serialCancellationAfterFirstDoesNotExecuteSecond() throws Exception {
        when(files.executeAsync(any(),any(),any(),any())).thenReturn(failedFuture(cancelled()));
        service.executeRun(runId);
        verify(files,times(1)).executeAsync(eq(runId),eq(owner),any(),argThat(f->f.getFileName().equals("a.txt")));
        noFailureAndReleased();
    }
    @Test void delegateCancellationIsNotFailure() throws Exception {
        when(files.executeAsync(any(),any(),any(),any())).thenReturn(failedFuture(cancelled()));
        service.executeRun(runId);noFailureAndReleased();
        verify(lifecycle,never()).finalizeRun(any());
    }
    @Test void sourceFailureStillTerminatesAndReleasesOwner() {
        when(scanner.scanFiles(any(),any())).thenThrow(new IllegalStateException("source unavailable"));
        service.executeRun(runId);
        verify(lifecycle).markRunFailed(eq(runId),contains("source unavailable"));
        verify(lifecycle).releaseExecution(claim);
    }
    @Test void delegateFailureStillTerminatesAndReleasesOwner() throws Exception {
        when(files.executeAsync(any(),any(),any(),any()))
                .thenReturn(failedFuture(new IllegalStateException("file failure")));
        service.executeRun(runId);verify(lifecycle).markRunFailed(eq(runId),contains("file failure"));
        verify(lifecycle).releaseExecution(claim);
    }
    @Test void ordinaryCompletionAggregatesBeforeReleasingOwner() throws Exception {
        service.executeRun(runId);verify(files,times(2)).executeAsync(eq(runId),eq(owner),any(),any());
        var order=inOrder(lifecycle);order.verify(lifecycle).claimForExecution(runId);
        order.verify(lifecycle).finalizeRun(runId);order.verify(lifecycle).releaseExecution(claim);
    }
    @Test void parallelDelegateCancellationIsUnwrappedWithoutFailure() throws Exception {
        run.setJobConfigsSnapshot(Map.of("executionMode","parallel"));
        when(files.executeAsync(any(),any(),any(),any())).thenReturn(failedFuture(cancelled()));
        service.executeRun(runId);noFailureAndReleased();
    }
    @Test void deletedResumeTargetFailsInsideLifecycleWithoutScanningSiblings() {
        var taskId=UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.empty());
        service.executeBookTask(taskId,runId);
        verify(lifecycle).markRunFailed(eq(runId),contains("待恢复文件不存在"));
        verify(lifecycle).releaseExecution(claim);verifyNoInteractions(scanner,files);
    }
    @Test void movedResumeTargetCannotExecuteUnderOldRun() {
        var taskId=UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId)
                .runId(UUID.randomUUID()).jobId(jobId).filePath("/src/a.txt").build()));
        service.executeBookTask(taskId,runId);
        verify(lifecycle).markRunFailed(eq(runId),contains("待恢复文件归属已变化"));
        verify(lifecycle).releaseExecution(claim);verifyNoInteractions(scanner,files);
    }
    @Test void cancelledResumeDoesNotInspectDeletedTarget() {
        when(lifecycle.claimForExecution(runId)).thenReturn(new PipelineRunService.RunExecutionClaim(runId,jobId,null,false,false,null));
        service.executeBookTask(UUID.randomUUID(),runId);
        verifyNoInteractions(tasks,scanner,files);verify(lifecycle,never()).markRunFailed(any(),any());
    }
    @Test void parallelDelegateFailureWaitsForAlreadySubmittedSiblingBeforeRelease() throws Exception {
        run.setJobConfigsSnapshot(Map.of("executionMode","parallel"));
        var siblingStillRunning=new CompletableFuture<BookTaskExecution.Result>();
        when(files.executeAsync(eq(runId),eq(owner),any(),argThat(f->f.getFileName().equals("a.txt"))))
                .thenReturn(failedFuture(new IllegalStateException("file failure")));
        when(files.executeAsync(eq(runId),eq(owner),any(),argThat(f->f.getFileName().equals("b.txt"))))
                .thenReturn(siblingStillRunning);
        var caller=Executors.newSingleThreadExecutor();
        try {
            var future=caller.submit(()->service.executeRun(runId));
            // a 已失败、b 仍在执行：执行权不得提前释放（等已提交兄弟全部退出）。
            verify(lifecycle,never()).releaseExecution(any());
            assertThat(future.isDone()).isFalse();
            siblingStillRunning.complete(null);
            future.get(5,TimeUnit.SECONDS);
            verify(lifecycle).releaseExecution(claim);
            verify(lifecycle).markRunFailed(eq(runId),contains("file failure"));
        } finally {siblingStillRunning.complete(null);caller.shutdownNow();}
    }
    @Test void opaqueRemoteResumeUsesFrozenNameAndFormatWithoutReadingSiblings() throws Exception {
        when(storage.findById(nodeId)).thenReturn(Optional.of(StorageNode.builder().id(nodeId).providerType("QUARK").build()));
        String path="/folder/opaque-file-id";var taskId=UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId).runId(runId).jobId(jobId).filePath(path).build()));
        run.setJobConfigsSnapshot(Map.of(SelectedOrganizerInputs.KEY,List.of(
                Map.of("path",path,"name","真实书名.txt","format","TXT","size",123L),
                Map.of("path","/folder/other-id","name","其他书名.txt","format","TXT"))));
        service.executeBookTask(taskId,runId);
        verify(files).executeAsync(eq(runId),eq(owner),any(),argThat(f->f.getRemotePath().equals(path)&&f.getFileName().equals("真实书名.txt")&&f.getFormat()==MediaFormat.TXT&&f.getSize()==123L));
        verifyNoInteractions(scanner);noFailureAndReleased();
    }
    @Test void opaqueResumeAbsentFromSelectionCannotFallBackToSiblingOrGuessFormat() {
        String path="/src/opaque-file-id";var taskId=UUID.randomUUID();
        when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId).runId(runId).jobId(jobId).filePath(path).build()));
        run.setJobConfigsSnapshot(Map.of(SelectedOrganizerInputs.KEY,SelectedOrganizerInputs.freeze(List.of(file("other.txt")))));
        service.executeBookTask(taskId,runId);
        verify(lifecycle).markRunFailed(eq(runId),contains("待恢复文件不在本次选择中"));verifyNoInteractions(scanner,files);verify(lifecycle).releaseExecution(claim);
    }

}
