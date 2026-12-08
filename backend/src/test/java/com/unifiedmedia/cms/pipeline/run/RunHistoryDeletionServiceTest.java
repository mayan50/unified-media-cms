package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.content.TaskImageStagingService;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RunHistoryDeletionServiceTest {
    final PipelineRunRepository runs=mock(PipelineRunRepository.class);
    final PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    final PipelineTaskNodeLogRepository logs=mock(PipelineTaskNodeLogRepository.class);
    final TaskImageStagingService images=mock(TaskImageStagingService.class);
    final PipelineRunService projection=mock(PipelineRunService.class);
    final RunHistoryDeletionService service=new RunHistoryDeletionService(runs,tasks,logs,images,projection);
    final UUID runId=UUID.randomUUID(),jobId=UUID.randomUUID(),taskId=UUID.randomUUID();
    PipelineRun run;
    @BeforeEach void seed(){
        run=PipelineRun.builder().id(runId).jobId(jobId).status(PipelineRunStatus.SUCCESS).build();
        when(runs.findJobIdById(runId)).thenReturn(Optional.of(jobId));
        when(runs.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.lockByRunIdOrderById(runId)).thenReturn(List.of(PipelineTask.builder().id(taskId).status("SUCCESS").build()));
    }
    @Test void deletesOnlyTargetRunInLockAndCleanupOrder(){
        service.delete(runId);
        var order=inOrder(runs,tasks,images,logs,projection);
        order.verify(runs).findJobIdById(runId);
        order.verify(runs).lockJobForUpdate(jobId);
        order.verify(runs).lockById(runId);
        order.verify(tasks).lockByRunIdOrderById(runId);
        order.verify(images).release(taskId);
        order.verify(logs).deleteByTaskIdIn(List.of(taskId));
        order.verify(tasks).deleteByRunId(runId);
        order.verify(runs).delete(run);
        order.verify(runs).flush();
        order.verify(projection).refreshJobProjectionAfterHistoryDeletion(jobId);
        verifyNoMoreInteractions(runs,tasks,images,logs,projection);
    }
    @ParameterizedTest @EnumSource(value=PipelineRunStatus.class,names={"QUEUED","RUNNING","CANCELLING"})
    void rejectsActiveRun(PipelineRunStatus status){
        run.setStatus(status);
        assertThatThrownBy(()->service.delete(runId)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(tasks,images,logs,projection);
        verify(runs,never()).delete(any());
    }
    @Test void rejectsActiveChildEvenWithTerminalParent(){
        when(tasks.lockByRunIdOrderById(runId)).thenReturn(List.of(PipelineTask.builder().status("RUNNING").build()));
        assertThatThrownBy(()->service.delete(runId)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(images,logs,projection);
        verify(tasks,never()).deleteByRunId(any());
    }
    @Test void missingRunDoesNotWrite(){
        when(runs.findJobIdById(runId)).thenReturn(Optional.empty());
        assertThatThrownBy(()->service.delete(runId)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(tasks,images,logs,projection);
        verify(runs,never()).lockJobForUpdate(any());
    }
    @Test void cleanupFailureDoesNotProceedWithHistoryDeletion(){
        doThrow(new IllegalStateException("staging unavailable")).when(images).release(taskId);
        assertThatThrownBy(()->service.delete(runId)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(logs,projection);
        verify(tasks,never()).deleteByRunId(any());
        verify(runs,never()).delete(any());
    }
    @Test void emptyRunStillDeletesOnlyRun(){
        when(tasks.lockByRunIdOrderById(runId)).thenReturn(List.of());
        service.delete(runId);
        verifyNoInteractions(images,logs);
        verify(runs).delete(run);
        verify(projection).refreshJobProjectionAfterHistoryDeletion(jobId);
    }
}
