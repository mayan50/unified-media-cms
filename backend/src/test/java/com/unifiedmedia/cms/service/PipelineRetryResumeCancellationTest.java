package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Resume dispatch has one fixed task entry. Scheduler cancellation is covered by PipelineJobServiceCancellationTest;
 * file checkpoints by BookTaskExecutionCancellationTest and direct stage tests; real decision resume by the PG suite. */
class PipelineRetryResumeCancellationTest {
    final PipelineJobService jobs=mock(PipelineJobService.class);
    final PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    final BookTaskResumption resume=new BookTaskResumption(jobs,tasks);
    final UUID taskId=UUID.randomUUID(),runId=UUID.randomUUID();

    @Test void resumeDispatchesExactlyRequestedTaskAndRun() {
        resume.resumeTask(taskId,runId);
        verify(jobs).executeBookTask(taskId,runId);verifyNoMoreInteractions(jobs);verifyNoInteractions(tasks);
    }
    @Test void cancelledTaskNeverReportsSuccessfulResume() {
        when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId).status("CANCELLED").build()));
        var result=resume.resumeTaskSync(taskId,runId);
        assertThat(result.success()).isFalse();assertThat(result.taskStatus()).isEqualTo("CANCELLED");
        assertThat(result.message()).isNull();
    }
    @Test void deletedTaskReportsGoneWithoutRecreatingIt() {
        var result=resume.resumeTaskSync(taskId,runId);
        assertThat(result.success()).isFalse();assertThat(result.taskStatus()).isEqualTo("GONE");
        verify(tasks,never()).save(any());
    }
    @Test void waitingAndFailureAreNotReportedAsCompleted() {
        for(String status:List.of("PENDING_ARBITRATION","FAILED","RUNNING")) {
            when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId).status(status).build()));
            assertThat(resume.resumeTaskSync(taskId,runId).success()).isFalse();
        }
    }
    @Test void committedSuccessAndWarningAreReturnedAsActualOutcome() {
        for(String status:List.of("SUCCESS","WARN")) {
            when(tasks.findById(taskId)).thenReturn(Optional.of(PipelineTask.builder().id(taskId).status(status).build()));
            var outcome=resume.resumeTaskSync(taskId,runId);
            assertThat(outcome.success()).isTrue();assertThat(outcome.taskStatus()).isEqualTo(status);
        }
    }
}
