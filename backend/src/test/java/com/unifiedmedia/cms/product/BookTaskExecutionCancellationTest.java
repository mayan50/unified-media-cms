package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.AssetDecisionService;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskExecutionCancellationTest {
    final BookTaskExecutionStore store=mock(BookTaskExecutionStore.class);
    final BookSourceSnapshot inputs=mock(BookSourceSnapshot.class);
    final BookTaskContentWorkflow content=mock(BookTaskContentWorkflow.class);
    final BookTaskPublicationWorkflow publication=mock(BookTaskPublicationWorkflow.class);
    final TemporaryFileService temporary=mock(TemporaryFileService.class);
    final PipelineCancellationGuard guard=mock(PipelineCancellationGuard.class);
    final BookTaskExecution execution=new BookTaskExecution(store,inputs,content,publication,temporary,guard,
            mock(PipelineSourceArbitrationRepository.class),mock(PipelineMetadataDecisionRepository.class),mock(AssetDecisionService.class),
            new BookExecutionCancellation(guard,mock(PipelineRunCancellationService.class)),mock(com.unifiedmedia.cms.content.BookInputReuseService.class),mock(com.unifiedmedia.cms.library.service.LibraryPublicationIndexer.class),mock(BookOriginalPublication.class,RETURNS_DEEP_STUBS),mock(com.unifiedmedia.cms.library.service.PortableOutputService.class),
            // 直跑内联调度器：保持取消单测的确定性（队列语义由调度器与集成测试覆盖）。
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
    final UUID run=UUID.randomUUID(),worker=UUID.randomUUID(),task=UUID.randomUUID();
    final BookTaskExecutionStore.Lease lease=new BookTaskExecutionStore.Lease(run,task,worker);
    final VfsFile file=VfsFile.builder().remotePath("/book.txt").build();
    final BookRunConfiguration.Plan plan=mock(BookRunConfiguration.Plan.class);

    @Test void cancelledRunNeverAcquiresTaskOrOpensFile() {
        var cancelled=new PipelineCancellationException(run,PipelineRunStatus.CANCELLING,"取消");
        doThrow(cancelled).when(guard).throwIfCancellationRequested(run);
        assertSame(cancelled,assertThrows(PipelineCancellationException.class,()->execution.execute(run,worker,plan,file)));
        verifyNoInteractions(store,inputs,content,publication);
    }

    @Test void concurrentCancellationWinsOverReadFailure()throws Exception {
        when(store.begin(run,worker,file)).thenReturn(Optional.of(lease));
        when(inputs.capture(eq(file),any(),any(),any(),anyLong())).thenThrow(new java.io.IOException("读取失败"));
        var cancelled=new PipelineCancellationException(run,PipelineRunStatus.CANCELLING,"取消");
        // 复核二轮起读取段提交前多一次取消直查：前两查放行（预检＋读取段），
        // 第三查（读取失败收口内）命中取消——取消仍压过读取失败收敛 CANCELLED。
        doNothing().doNothing().doThrow(cancelled).when(guard).throwIfCancellationRequested(run);
        assertSame(cancelled,assertThrows(PipelineCancellationException.class,()->execution.execute(run,worker,plan,file)));
        verify(store).finish(lease,"CANCELLED",null);
        verifyNoInteractions(content,publication);
    }

    @Test void genuineReadFailureRemainsFailedAndDoesNotPublish()throws Exception {
        when(store.begin(run,worker,file)).thenReturn(Optional.of(lease));
        when(inputs.capture(eq(file),any(),any(),any(),anyLong())).thenThrow(new java.io.IOException("读取失败"));
        assertEquals("FAILED",execution.execute(run,worker,plan,file).status());
        verify(store).finish(lease,"FAILED","读取失败");
        verifyNoInteractions(content,publication);
    }

    @Test void providerSizeLimitHasActionableTaskMessageAndNeverPublishes()throws Exception {
        when(store.begin(run,worker,file)).thenReturn(Optional.of(lease));
        when(inputs.capture(eq(file),any(),any(),any(),anyLong())).thenThrow(new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE));
        assertEquals("FAILED",execution.execute(run,worker,plan,file).status());
        verify(store).finish(lease,"FAILED","文件超过当前存储读取方式的大小限制");
        verifyNoInteractions(content,publication);
    }

    @Test void lostWorkerCannotProceedToPlugins()throws Exception {
        when(store.begin(run,worker,file)).thenReturn(Optional.of(lease));
        when(inputs.capture(eq(file),any(),any(),any(),anyLong())).thenAnswer(call->{call.getArgument(1,Runnable.class).run();throw new AssertionError();});
        doThrow(new IllegalStateException("执行权已变化")).when(store).guard(lease);
        doThrow(new IllegalStateException("执行权已变化")).when(store).finish(any(),any(),any());
        assertThrows(IllegalStateException.class,()->execution.execute(run,worker,plan,file));
        verifyNoInteractions(content,publication);
    }
}
