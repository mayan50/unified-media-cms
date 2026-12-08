package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.spi.PipelineEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import static org.mockito.Mockito.*;

class BookTaskEventsTest {
    @Test void onlyCommittedResultsAreNotifiedAndValuesAreCapturedBeforeLaterMutation() {
        var listener=mock(PipelineEventListener.class);var events=new BookTaskEvents(List.of(listener));
        var task=PipelineTask.builder().id(UUID.randomUUID()).jobId(UUID.randomUUID()).status("RUNNING").build();
        TransactionSynchronizationManager.initSynchronization();
        try {
            events.changed(task);verifyNoInteractions(listener);
            task.setStatus("FAILED");
            TransactionSynchronizationManager.getSynchronizations().forEach(sync->sync.afterCommit());
            verify(listener).onTaskStatusChanged(task.getId(),task.getJobId(),"RUNNING",null);
        } finally {TransactionSynchronizationManager.clearSynchronization();}
    }
    @Test void rollbackDoesNotEmitSuccess() {
        var listener=mock(PipelineEventListener.class);var events=new BookTaskEvents(List.of(listener));
        TransactionSynchronizationManager.initSynchronization();
        try {
            events.changed(PipelineTask.builder().id(UUID.randomUUID()).jobId(UUID.randomUUID()).status("SUCCESS").build());
            TransactionSynchronizationManager.getSynchronizations().forEach(sync->sync.afterCompletion(1));
            verifyNoInteractions(listener);
        } finally {TransactionSynchronizationManager.clearSynchronization();}
    }
}
