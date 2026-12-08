package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.run.*;
import org.springframework.stereotype.Component;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/** Converts plugin interruption into durable cancellation before a fixed operation finishes. */
@Component
@lombok.RequiredArgsConstructor
public class BookExecutionCancellation {
    private final PipelineCancellationGuard guard;
    private final PipelineRunCancellationService cancellations;

    /** Cancellation is never an optional plugin failure, even before the run flag is updated. */
    static void rethrowIfCancelled(Throwable failure) {
        var requested = PipelineCancellationException.unwrap(failure);
        if (requested != null) throw requested;
        if (isInterrupted(failure)) {
            var cancelled = new CancellationException("处理已中断");
            cancelled.initCause(failure);
            throw cancelled;
        }
    }

    private static boolean isInterrupted(Throwable failure) {
        boolean interrupted = Thread.currentThread().isInterrupted();
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 16; depth++) {
            interrupted |= cause instanceof CancellationException || cause instanceof InterruptedException;
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return interrupted;
    }

    public PipelineCancellationException resolve(UUID run, Exception failure) {
        var requested = PipelineCancellationException.unwrap(failure);
        if (requested != null) return requested;
        try { guard.throwIfCancellationRequested(run); }
        catch (PipelineCancellationException cancelled) { return cancelled; }
        if (!isInterrupted(failure)) return null;
        cancellations.cancel(run, "处理已中断");
        return new PipelineCancellationException(run, PipelineRunStatus.CANCELLING, "处理已中断");
    }
}
