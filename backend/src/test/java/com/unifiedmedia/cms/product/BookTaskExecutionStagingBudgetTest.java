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
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * FIX-01 复核一轮一段/二段：暂存预算按文件粒度的收口契约（直跑内联调度器，
 * 三段在调用线程顺序执行；生产路径的队列语义由三队列调度器单测与集成测试覆盖）。
 *
 * <p>反例契约：预算 100 时——已知 101 字节件不得排队挂起（建行收口 FAILED＋
 * 可操作提示，不读不发布）；大小未知件按实际读取量原子核验（超限收口 FAILED、
 * 副本即取即还、不计额度；在限内则计入并在文件收口归还）；写段排队被按组
 * 取消时已领取任务收敛 CANCELLED 并释放工作文件，不留 RUNNING 孤儿。
 */
class BookTaskExecutionStagingBudgetTest {

    /** 内联调度器：暂存核验/归还按真实预算语义（超限不计入、归还记账），
     * 并支持「写段提交即按组取消」模拟排队件取消。 */
    static final class InlineScheduler implements com.unifiedmedia.cms.pipeline.schedule.WorkScheduler {
        final long budget;
        final List<Long> released=new ArrayList<>();
        long inflight;
        boolean abortWriteOnSubmit;
        boolean closeWriteOnSubmit;
        InlineScheduler(long budget){this.budget=budget;}
        @Override public <R> java.util.concurrent.CompletableFuture<R> submit(com.unifiedmedia.cms.pipeline.schedule.WorkRequest<R> work) {
            var outcome=new java.util.concurrent.CompletableFuture<R>();
            if(work.category()==com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category.READ)
                inflight+=work.stagedBytes(); // 准入即计入（同真实调度器），业务收口归还
            if(abortWriteOnSubmit&&work.category()==com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category.WRITE) {
                outcome.completeExceptionally(new com.unifiedmedia.cms.pipeline.schedule.ScheduledWorkAbortedException());
                return outcome;
            }
            if(closeWriteOnSubmit&&work.category()==com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category.WRITE) {
                outcome.completeExceptionally(new com.unifiedmedia.cms.pipeline.schedule.SchedulerClosedException());
                return outcome;
            }
            try { outcome.complete(work.execution().call()); }
            catch(Throwable failure) { outcome.completeExceptionally(failure); }
            return outcome;
        }
        @Override public boolean exceedsStagingBudget(long bytes) { return bytes>budget; }
        @Override public synchronized boolean tryAccountStaging(long bytes) {
            if(bytes>budget||inflight+bytes>budget)return false;
            inflight+=bytes;return true;
        }
        @Override public synchronized void releaseStaging(long bytes) { released.add(bytes);inflight-=bytes; }
        @Override public int cancelPending(Object group) { return 0; }
    }

    private static final class Rig {
        final UUID runId=UUID.randomUUID(),taskId=UUID.randomUUID(),worker=UUID.randomUUID();
        final BookTaskExecutionStore state=mock(BookTaskExecutionStore.class);
        final BookSourceSnapshot inputs=mock(BookSourceSnapshot.class);
        final BookTaskContentWorkflow workflow=mock(BookTaskContentWorkflow.class);
        final BookTaskPublicationWorkflow publish=mock(BookTaskPublicationWorkflow.class);
        final TemporaryFileService temporary=mock(TemporaryFileService.class,RETURNS_DEEP_STUBS);
        final BookSourceSnapshot.Captured captured=mock(BookSourceSnapshot.Captured.class);
        final BookTaskExecutionStore.Lease lease=new BookTaskExecutionStore.Lease(runId,taskId,worker);
        final BookRunConfiguration.Plan plan=mock(BookRunConfiguration.Plan.class,RETURNS_DEEP_STUBS);
        final InlineScheduler scheduler;
        final BookTaskExecution execution;
        Rig(long budget) throws Exception {
            when(temporary.releaseWorkspace(taskId).complete()).thenReturn(true);
            scheduler=new InlineScheduler(budget);
            execution=new BookTaskExecution(state,inputs,workflow,publish,temporary,mock(PipelineCancellationGuard.class),
                    mock(PipelineSourceArbitrationRepository.class),mock(PipelineMetadataDecisionRepository.class),
                    mock(AssetDecisionService.class),mock(BookExecutionCancellation.class),mock(BookInputReuseService.class),
                    mock(com.unifiedmedia.cms.library.service.LibraryPublicationIndexer.class),
                    mock(BookOriginalPublication.class,RETURNS_DEEP_STUBS),
                    mock(com.unifiedmedia.cms.library.service.PortableOutputService.class),scheduler);
            // 与真实 Captured 同语义（FIX-01 复核三轮起收口会读 releaseFully 与
            // 固化路径）：成功链尾清理完成、固化路径非空——修前夹具两项都缺省
            //（releaseFully 恒 false、localPath null），复核三轮的欠账登记在
            // null 键上 NPE、额度不归还使收口断言全红。
            var file=VfsFile.builder().format(MediaFormat.TXT)
                    .localPath(java.nio.file.Path.of("/fixture/staged-copy").toString()).build();
            when(captured.file()).thenReturn(file);
            when(captured.releaseFully()).thenReturn(true);
            org.mockito.Mockito.doNothing().when(captured).close();
            // 与真实 capture 同语义：副本落盘前以「实际大小」调用预算核验，
            // 核验拒绝即抛 StagingBudgetRefused（副本未落盘）。
            when(inputs.capture(any(),any(),any(),any(),anyLong())).thenAnswer(call->{
                java.util.function.LongPredicate copyBudget=call.getArgument(2,java.util.function.LongPredicate.class);
                long actual=captured.file().getSize()==null?0L:captured.file().getSize();
                if(copyBudget!=null&&!copyBudget.test(actual))
                    throw new BookSourceSnapshot.StagingBudgetRefused(actual);
                return captured;
            });
            when(state.begin(any(),any(),any())).thenReturn(Optional.of(lease));
            when(plan.analysis()).thenReturn(new BookRunConfiguration.Analysis(false,false));
            when(plan.publication().sourceAction()).thenReturn(com.unifiedmedia.cms.pipeline.core.SourceFileAction.NONE);
            // 深桩链式 stubbing 本身会计一次 releaseWorkspace 调用，清掉以便精确验证。
            org.mockito.Mockito.clearInvocations(temporary);
        }
        /** 完整链条放行：资料齐备无警告（终态 SUCCESS），供暂存归还与收口断言。 */
        void allowFullChain() throws Exception {
            var saved=mock(BookTaskContentWorkflow.Saved.class,RETURNS_DEEP_STUBS);
            when(saved.observations().information().identity().assistance()).thenReturn("DISABLED");
            when(saved.observations().information().file().warnings()).thenReturn(List.of());
            when(saved.observations().sources()).thenReturn(new BookMetadataStage.Result(List.of(
                    new BookMetadataStage.SourceResult("jjwxc",new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,
                            Map.of(),null,true,List.of(),null),"晋江文学城")),false));
            var covers=new BookCoverPreparationStage.Result(List.of(),0);
            when(saved.covers()).thenReturn(covers);
            when(workflow.execute(any(),any(),any(),any(),any(),any(),anyBoolean(),any(),any(),anyBoolean()))
                    .thenAnswer(call->{call.<BookTaskContentWorkflow.Observer>getArgument(8).coversPrepared(covers);return saved;});
            var executed=mock(BookPublicationStage.Executed.class,RETURNS_DEEP_STUBS);
            when(publish.execute(any(),any(),any(),any(),any(),any(),any(),any(),anyBoolean(),any())).thenReturn(executed);
        }
    }

    @Test void oversizeKnownFileGetsDefiniteFailedTaskWithoutReadingOrPublishing() throws Exception {
        // 一段反例（单 101 字节件、预算 100）：修前该件永远排队等空位——无任务行、
        // 无终态、批次永不收口；修后立即建行收口 FAILED＋可操作提示，不读不发布，
        // 且不占用任何暂存额度（兄弟件的预算不受影响）。
        var rig=new Rig(100);
        var result=rig.execution.execute(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).size(101L).build());
        assertEquals("FAILED",result.status());
        assertEquals(rig.taskId,result.taskId());
        verify(rig.state).finish(eq(rig.lease),eq("FAILED"),argThat(message->
                message!=null&&message.contains("文件大小 101 字节超过整理暂存预算上限")
                        &&message.contains("其余文件继续")));
        verifyNoInteractions(rig.inputs,rig.workflow,rig.publish);
        assertTrue(rig.scheduler.released.stream().allMatch(bytes->bytes==0L));
    }

    @Test void unknownSizeOverActualReadConvergesFailedAndReleasesCapturedCopy() throws Exception {
        // 一段反例（大小未知、实际读取 101 字节、预算 100）：按实际读取量核验失败
        // → 任务 FAILED＋可操作提示；核验拒绝发生在副本落盘之前（captured 从未建立，
        // 无副本可还）；不计入暂存额度。
        var rig=new Rig(100);
        when(rig.captured.file()).thenReturn(VfsFile.builder().format(MediaFormat.TXT).size(101L).build());
        var result=rig.execution.execute(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).build());
        assertEquals("FAILED",result.status());
        verify(rig.state).finish(eq(rig.lease),eq("FAILED"),argThat(message->
                message!=null&&message.contains("文件实际大小 101 字节")
                        &&message.contains("整理暂存计入超出预算上限")));
        verify(rig.captured,never()).close();
        verifyNoInteractions(rig.workflow,rig.publish);
        assertTrue(rig.scheduler.released.stream().allMatch(bytes->bytes==0L));
    }

    @Test void unknownSizeWithinBudgetProceedsToSuccessAndReleasesAccountedBytes() throws Exception {
        // 大小未知但实际读取 60 字节在预算内：核验计入、链条走完 SUCCESS、
        // 文件收口归还的额度恰为实际读取量（非 0 预约值）。
        var rig=new Rig(100);
        rig.allowFullChain();
        when(rig.captured.file()).thenReturn(VfsFile.builder().format(MediaFormat.TXT).size(60L).build());
        var result=rig.execution.execute(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).build());
        assertEquals("SUCCESS",result.status());
        assertTrue(rig.scheduler.released.contains(60L));
        assertEquals(0L,rig.scheduler.inflight);
    }

    @Test void knownSizeWithinBudgetReleasesStagedBytesAtFileEnd() throws Exception {
        // 已知 60 字节件在预算内：准入计入、文件收口统一归还，归还额与计入额一致。
        var rig=new Rig(100);
        rig.allowFullChain();
        var result=rig.execution.execute(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).size(60L).build());
        assertEquals("SUCCESS",result.status());
        assertTrue(rig.scheduler.released.contains(60L));
        assertEquals(0L,rig.scheduler.inflight);
    }

    @Test void schedulerClosedDuringHandoffConvergesFailedAndKeepsEvidence() throws Exception {
        // 二段反例：服务关闭／提交被拒发生在阶段交接——已领取任务必须收敛
        // FAILED＋可操作提示，工作文件保留（已保存成果供复用），不留 RUNNING 孤儿。
        var rig=new Rig(100);
        rig.allowFullChain();
        rig.scheduler.closeWriteOnSubmit=true;
        var outcome=rig.execution.executeAsync(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).size(60L).build());
        var failure=assertThrows(CompletionException.class,()->outcome.join());
        assertTrue(failure.getCause() instanceof com.unifiedmedia.cms.pipeline.schedule.SchedulerClosedException);
        verify(rig.state).finish(eq(rig.lease),eq("FAILED"),argThat(message->
                message!=null&&message.contains("任务调度中断")&&message.contains("已保存成果保留")));
        // 成果保留：工作文件不释放；输入副本照常清理；暂存额度归还。
        verify(rig.temporary,never()).releaseWorkspace(any());
        // 复核三轮 4b 起输入副本收口经 releaseFully（固化字节所有权在 Captured）。
        verify(rig.captured).releaseFully();
        assertTrue(rig.scheduler.released.contains(60L));
    }

    @Test void queuedWriteAbortConvergesClaimedTaskToCancelled() throws Exception {
        // 二段反例：任务已领取、成果已保存，写段排队等远端额度被按组取消——
        // 修前该任务永远 RUNNING 孤儿；修后立即收敛 CANCELLED 并释放工作文件，
        // 输入副本与暂存额度同样归还。
        var rig=new Rig(100);
        rig.allowFullChain();
        rig.scheduler.abortWriteOnSubmit=true;
        var outcome=rig.execution.executeAsync(rig.runId,rig.worker,rig.plan,
                VfsFile.builder().format(MediaFormat.TXT).size(60L).build());
        var failure=assertThrows(CompletionException.class,()->outcome.join());
        assertTrue(failure.getCause() instanceof com.unifiedmedia.cms.pipeline.schedule.ScheduledWorkAbortedException);
        verify(rig.state).finish(rig.lease,"CANCELLED",null);
        verify(rig.temporary).releaseWorkspace(rig.taskId);
        // 复核三轮 4b 起输入副本收口经 releaseFully（固化字节所有权在 Captured）。
        verify(rig.captured).releaseFully();
        assertTrue(rig.scheduler.released.contains(60L));
        assertEquals(0L,rig.scheduler.inflight);
    }
}
