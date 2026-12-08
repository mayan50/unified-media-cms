package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.*;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.product.BookTaskEvents;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LibraryScanRunScopeTest {
    LibraryScanJobRepository jobs=mock(LibraryScanJobRepository.class);
    LibraryScanItemRepository items=mock(LibraryScanItemRepository.class);
    LibraryScanExecutor executor=mock(LibraryScanExecutor.class);
    LibraryScanItemProcessor processor=mock(LibraryScanItemProcessor.class);
    PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    PipelineCancellationGuard guard=mock(PipelineCancellationGuard.class);
    TransactionTemplate tx=new TransactionTemplate(new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
        protected Object doGetTransaction(){return new Object();}
        protected void doBegin(Object t,org.springframework.transaction.TransactionDefinition d){}
        protected void doCommit(DefaultTransactionStatus s){}
        protected void doRollback(DefaultTransactionStatus s){}
    });
    LibraryScanRunExecution execution=new LibraryScanRunExecution(mock(LibraryMaintenanceExecution.class),jobs,items,executor,processor,tasks,guard,tx,mock(BookTaskEvents.class));
    UUID jobId=UUID.randomUUID(), scanId=UUID.randomUUID(), runId=UUID.randomUUID();
    PipelineRun run=PipelineRun.builder().id(runId).jobId(jobId).libraryScanRequestSnapshot(
            new LibraryScanRequest(UUID.randomUUID(),null,null,"MOVE","MANUAL","LIBRARY",null,scanId).toMap()).build();
    LibraryScanJob job=LibraryScanJob.builder().id(scanId).pipelineJobId(jobId).sourceRoot("/source").build();
    List<LibraryScanItem> all=new ArrayList<>(); Map<String,PipelineTask> taskMap=new HashMap<>();
    @BeforeEach void setup(){
        when(jobs.findById(scanId)).thenReturn(Optional.of(job));
        when(items.findByJobIdOrderByRelativePathAsc(scanId)).thenAnswer(i->all);
        when(items.findByJobIdAndStateInOrderByRelativePathAsc(eq(scanId),anyList())).thenAnswer(i->{
            List<String> states=i.getArgument(1);return all.stream().filter(v->states.contains(v.getState())).toList();});
        when(items.findByJobIdAndRelativePath(eq(scanId),anyString())).thenAnswer(i->all.stream().filter(v->v.getRelativePath().equals(i.getArgument(1))).findFirst());
        when(items.findById(any())).thenAnswer(i->all.stream().filter(v->v.getId().equals(i.getArgument(0))).findFirst());
        when(tasks.findByRunIdAndFilePath(eq(runId),anyString())).thenAnswer(i->Optional.ofNullable(taskMap.get(i.getArgument(1))));
        when(tasks.findById(any())).thenAnswer(i->taskMap.values().stream().filter(t->t.getId().equals(i.getArgument(0))).findFirst());
        when(tasks.saveAndFlush(any())).thenAnswer(i->{PipelineTask t=i.getArgument(0);if(t.getId()==null)t.setId(UUID.randomUUID());taskMap.put(t.getFilePath(),t);return t;});
        when(processor.process(eq(scanId),any())).thenAnswer(i->{all.stream().filter(v->v.getId().equals(i.getArgument(1))).findFirst().orElseThrow().setState("PROCESSED");return new LibraryScanItemProcessor.ItemResult(null,null,false,true);});
    }
    LibraryScanItem item(String name,String state){var item=LibraryScanItem.builder().id(UUID.randomUUID()).jobId(scanId).relativePath(name).state(state).build();all.add(item);return item;}
    PipelineTask task(String name,String state){var task=PipelineTask.builder().id(UUID.randomUUID()).jobId(jobId).runId(runId).filePath("/source/"+name).status(state).build();taskMap.put(task.getFilePath(),task);return task;}
    @Test void retryOneDoesNotExecutePendingSiblingOrDiscoverNewFiles(){
        var a=item("a.txt","FAILED");var b=item("b.txt","PENDING");var selected=task("a.txt","PENDING");task("b.txt","PENDING");
        execution.execute(run,selected.getId());
        verify(executor).discover(scanId,"a.txt");verify(processor).process(scanId,a.getId());verify(processor,never()).process(scanId,b.getId());
        assertThat(b.getState()).isEqualTo("PENDING");
    }
    @Test void continueRetriesFailedButDoesNotReplaySuccess(){
        var a=item("a.txt","FAILED");var done=item("done.txt","PROCESSED");task("a.txt","FAILED");task("done.txt","SUCCESS");
        execution.execute(run,null);
        verify(processor).process(scanId,a.getId());verify(processor,never()).process(scanId,done.getId());
        assertThat(taskMap.get("/source/a.txt").getStatus()).isEqualTo("SUCCESS");
    }
    @Test void cancelSyncsCommittedGroupsBeforeConvergence(){
        item("done.txt","PROCESSED");task("done.txt","SUCCESS");
        doThrow(new PipelineCancellationException(runId,PipelineRunStatus.CANCELLING,"stop")).when(guard).throwIfCancellationRequested(runId);
        assertThatThrownBy(()->execution.execute(run,null)).isInstanceOf(PipelineCancellationException.class);
        var order=inOrder(executor);order.verify(executor).syncTouchedGroups(eq(scanId),anySet());order.verify(executor).convergeCancellation(scanId);
    }
}
