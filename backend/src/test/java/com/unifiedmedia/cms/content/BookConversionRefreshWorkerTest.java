package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.mockito.Mockito.*;

class BookConversionRefreshWorkerTest {
    final BookConversionRefreshQueue queue=mock(BookConversionRefreshQueue.class);
    final BookFormatDownloadService downloads=mock(BookFormatDownloadService.class);
    final PipelineRunExecutor executor=mock(PipelineRunExecutor.class);
    final BookConversionRefreshWorker worker=new BookConversionRefreshWorker(queue,downloads,executor);
    final UUID version=UUID.randomUUID(),asset=UUID.randomUUID(),run=UUID.randomUUID();

    BookConversionRefreshQueue.Intent active(long latest,long submitted) {
        var intent=new BookConversionRefreshQueue.Intent(version,asset,latest,0,run,submitted);
        when(queue.pending()).thenReturn(List.of(intent));when(queue.existingFormats(version)).thenReturn(List.of("EPUB"));when(downloads.runFormat(run)).thenReturn("EPUB");
        return intent;
    }

    @Test void completingOldRunCannotAcknowledgeNewEdit() {
        var intent=active(3,2);
        when(downloads.status(asset,version,"EPUB",run)).thenReturn(new BookFormatDownloadService.Preparation("READY",null,run,false));
        worker.drain();verify(queue).finish(intent,2,null);verify(queue,never()).finish(intent,3,null);
        verify(downloads,never()).prepare(any(),any(),any());verifyNoInteractions(executor);
    }

    @Test void runningIntentIsRotatedWithoutSubmittingAgain() {
        var intent=active(1,1);
        when(downloads.status(asset,version,"EPUB",run)).thenReturn(new BookFormatDownloadService.Preparation("WAITING",null,run,false));
        worker.drain();verify(queue).defer(intent);verify(queue,never()).finish(any(),anyLong(),any());
        verifyNoInteractions(executor);
    }

    @Test void staleResultPreparesLatestInputsThroughExistingService() {
        var intent=active(3,2);var next=UUID.randomUUID();
        when(downloads.status(asset,version,"EPUB",run)).thenReturn(new BookFormatDownloadService.Preparation("OUTDATED",null,run,false));
        when(downloads.prepare(asset,version,"EPUB")).thenReturn(new BookFormatDownloadService.Preparation("WAITING",null,next,true));
        worker.drain();verify(queue).clearRun(intent);verify(queue).follow(intent,next);
        verify(executor).dispatch(eq("start"),eq(next),isNull(),any());
        verify(queue,never()).finish(any(),anyLong(),any());
    }

    @Test void preparationFailureDoesNotPreventAnotherEditionFromProgressing() {
        var first=new BookConversionRefreshQueue.Intent(version,asset,1,0,null,null);
        var other=new BookConversionRefreshQueue.Intent(UUID.randomUUID(),asset,1,0,null,null);
        when(queue.pending()).thenReturn(List.of(first,other));when(queue.existingFormats(any())).thenReturn(List.of("EPUB"));
        when(downloads.prepare(asset,version,"EPUB")).thenThrow(new IllegalStateException("private resource path"));
        when(downloads.prepare(asset,other.versionId(),"EPUB")).thenReturn(new BookFormatDownloadService.Preparation("READY",null,null,false));
        worker.drain();verify(queue).finish(first,1,"PREPARATION_UNAVAILABLE");verify(queue).finish(other,1,null);
        verifyNoInteractions(executor);
    }

    @Test void removedExistingFormatDoesNotGetRecreatedByAnOldEditIntent() {
        var intent=active(1,1);when(queue.existingFormats(version)).thenReturn(List.of());clearInvocations(downloads);
        worker.drain();verify(queue).finish(intent,1,null);verifyNoInteractions(downloads,executor);
    }
    @Test void completingOneFormatContinuesOtherExistingFormats() {
        var intent=active(1,1);var next=UUID.randomUUID();
        when(queue.existingFormats(version)).thenReturn(List.of("EPUB","PDF"));
        when(downloads.status(asset,version,"EPUB",run)).thenReturn(new BookFormatDownloadService.Preparation("READY",null,run,false));
        when(downloads.prepare(asset,version,"PDF")).thenReturn(new BookFormatDownloadService.Preparation("WAITING",null,next,true));
        worker.drain();verify(queue).follow(intent,next);verify(queue,never()).finish(any(),anyLong(),any());
        verify(executor).dispatch(eq("start"),eq(next),isNull(),any());
    }

    @Test void anExistingManualConversionIsFollowedBeforeOtherFormats() {
        var intent=active(2,1);var manual=UUID.randomUUID();when(queue.activeRun(version)).thenReturn(manual);
        worker.drain();verify(queue).follow(intent,manual);verify(queue).defer(intent);
        verify(downloads,never()).prepare(any(),any(),any());verifyNoInteractions(executor);
    }

}
