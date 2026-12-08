package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.run.*;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookExecutionCancellationTest {
    final PipelineCancellationGuard guard=mock(PipelineCancellationGuard.class);
    final PipelineRunCancellationService cancellations=mock(PipelineRunCancellationService.class);
    final BookExecutionCancellation boundary=new BookExecutionCancellation(guard,cancellations);
    final UUID run=UUID.randomUUID();

    @Test void pluginCancellationIsPersistedBeforeReturningControlFlow() {
        var result=boundary.resolve(run,new IllegalStateException(new CancellationException()));
        verify(cancellations).cancel(run,"处理已中断");
        assertEquals(PipelineRunStatus.CANCELLING,result.getStatus());
        assertEquals(run,result.getRunId());
    }
    @Test void wrappedInterruptionAlsoCancels() {
        assertNotNull(boundary.resolve(run,new IllegalStateException(new InterruptedException())));
        verify(cancellations).cancel(run,"处理已中断");
    }
    @Test void existingCancellationWinsOverOrdinaryFailureWithoutAnotherWrite() {
        var requested=new PipelineCancellationException(run,PipelineRunStatus.CANCELLING,"已取消");
        doThrow(requested).when(guard).throwIfCancellationRequested(run);
        assertSame(requested,boundary.resolve(run,new IllegalStateException("普通错误")));
        verifyNoInteractions(cancellations);
    }
    @Test void ordinaryFailureDoesNotBecomeCancellation() {
        assertNull(boundary.resolve(run,new IllegalStateException("普通错误")));
        verifyNoInteractions(cancellations);
    }
    @Test void persistenceFailureCannotPretendCancellationSucceeded() {
        var failed=new IllegalStateException("取消未保存");
        doThrow(failed).when(cancellations).cancel(run,"处理已中断");
        assertSame(failed,assertThrows(IllegalStateException.class,
                ()->boundary.resolve(run,new CancellationException())));
    }
}
