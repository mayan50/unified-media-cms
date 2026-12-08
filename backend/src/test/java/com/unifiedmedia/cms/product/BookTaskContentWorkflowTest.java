package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskContentWorkflowTest {
    final BookTaskInformationStage information=mock(BookTaskInformationStage.class);
    final BookTaskMetadataStage metadata=mock(BookTaskMetadataStage.class);
    final BookInternetStage internet=mock(BookInternetStage.class);
    final BookTaskSupplementStage analysis=mock(BookTaskSupplementStage.class);
    final BookTaskDrafts drafts=mock(BookTaskDrafts.class);
    final BookContentSaveStage content=mock(BookContentSaveStage.class);
    final BookTaskCovers covers=mock(BookTaskCovers.class);
    final BookTaskContentWorkflow workflow=new BookTaskContentWorkflow(information,metadata,internet,analysis,drafts,content,covers);
    final BookTaskDrafts.State state=new BookTaskDrafts.State(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),null,
            "a".repeat(64),new AssetDraft(),new BookDetailDraft());
    final VfsFile source=VfsFile.builder().remotePath("/book.txt").contentHash(state.inputHash()).build();
    final BookInformationConfiguration.Plan infoPlan=mock(BookInformationConfiguration.Plan.class);
    final BookDocument document=BookDocument.utf8(MediaFormat.TXT,"book.txt","正文");

    BookTaskContentWorkflow.Plan plan() {
        return new BookTaskContentWorkflow.Plan(infoPlan,new BookMetadataConfiguration.Plan(List.of()),null,null,true,List.of(),List.of());
    }
    void read() throws Exception {
        var fields=Map.of("title",FieldValue.of("原始提取标题",Confidence.HIGH));
        state.asset().setTitle("已经变化的草稿标题");
        when(information.execute(any(),any(),any(),any(),isNull(),isNull(),any())).thenReturn(
                new BookTaskInformationStage.Result(new BookInformationStage.Result(
                        new BookReaderPlugin.Result(document,state.inputHash(),6,null,fields,null),
                        new BookIdentityPlugin.Result(fields,"DISABLED",List.of()),
                        ChapterCatalog.of(document.contentHash(),List.of(),false)),state));
    }

    @Test void sourceChoiceStopsBeforeInternetAnalysisAndContentRegistration() throws Exception {
        read();
        var results=new BookMetadataStage.Result(List.of(new BookMetadataStage.SourceResult("fixture",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                        new SourceArbitrationRequest("fixture","原始提取标题",null,2,List.of())))),true);
        when(metadata.execute(any(),any(),anyList(),anyBoolean(),any()))
                .thenReturn(new BookTaskMetadataStage.Result(results,state,null));
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        var pending=assertInstanceOf(BookTaskContentWorkflow.AwaitingSource.class,workflow.execute(state.runId(),state.taskId(),plan(),
                source,null,new ArtifactSourceRegistry(),false,()->{},observer));
        verify(observer).metadataReady(pending.observations());
        assertNull(pending.observations().metadata());
        verifyNoInteractions(internet,analysis,drafts,content);
    }

    @Test void internetChoiceStopsBeforeAnalysisAndContentRegistration() throws Exception {
        read();
        when(metadata.execute(any(),any(),anyList(),anyBoolean(),any())).thenReturn(new BookTaskMetadataStage.Result(
                new BookMetadataStage.Result(List.of(),false),state,new BookMetadataResolution.Result(ResolvedMetadata.of(Map.of()),List.of())));
        var selection=new SourceArbitrationRequest("internet","书名",null,2,List.of());
        when(internet.execute(any(),any())).thenReturn(new BookInternetStage.Result(BookInternetStage.Status.NEEDS_SELECTION,
                null,selection,false));
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        var result=assertInstanceOf(BookTaskContentWorkflow.AwaitingInternet.class,workflow.execute(state.runId(),state.taskId(),plan(),
                source,null,new ArtifactSourceRegistry(),false,()->{},observer));
        verify(observer).metadataReady(result.observations());
        assertSame(selection,result.observations().internet().selection());
        verifyNoInteractions(analysis,drafts,content);
    }

    @Test void cancellationAtEntryDoesNotReadOrSpend() {
        assertThrows(java.util.concurrent.CancellationException.class,()->workflow.execute(state.runId(),state.taskId(),plan(),source,
                null,new ArtifactSourceRegistry(),false,()->{throw new java.util.concurrent.CancellationException();}));
        verifyNoInteractions(information,metadata,internet,analysis,drafts,content);
    }

    @Test void stoppedSourceStillPublishesItsReceiptAndDoesNotContinue() throws Exception {
        read();
        var results=new BookMetadataStage.Result(List.of(new BookMetadataStage.SourceResult("custom",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR,Map.of(),null,false,List.of("private diagnostic"),null),"自定义资料库")),false);
        var failure=new BookMetadataStage.SourceFailedException("custom",results);
        when(metadata.execute(any(),any(),anyList(),anyBoolean(),any())).thenThrow(failure);
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        assertSame(failure,assertThrows(BookMetadataStage.SourceFailedException.class,()->workflow.execute(
                state.runId(),state.taskId(),plan(),source,null,new ArtifactSourceRegistry(),false,()->{},observer,true)));
        verify(observer).metadataReady(argThat(receipt->receipt.sources()==results));
        verifyNoInteractions(internet,analysis,drafts,content,covers);
    }

    @Test void pluginCancellationStopsEvenWhenOptionalFailuresMayContinue() throws Exception {
        var plan=supplementPlan();
        when(analysis.execute(any(),any(),any(),any())).thenThrow(new java.util.concurrent.CancellationException());
        assertThrows(java.util.concurrent.CancellationException.class,()->workflow.execute(state.runId(),state.taskId(),plan,source,
                null,new ArtifactSourceRegistry(),false,()->{},new BookTaskContentWorkflow.Observer(){},true));
        verifyNoInteractions(content,covers);
    }

    @Test void selectedMetadataCannotCarryHiddenLookupOrIdentityAi() {
        var selected=new BookSelectedMetadata.Snapshot(source.getRemotePath(),state.inputHash(),
                new SelectedMetadata("fixture","1",Map.of("title",FieldValue.of("选定书名",Confidence.HIGH))));
        when(infoPlan.model()).thenReturn("");
        assertThrows(IllegalArgumentException.class,()->new BookTaskContentWorkflow.Plan(infoPlan,
                new BookMetadataConfiguration.Plan(List.of()),null,selected,true,List.of(),List.of()));
        when(infoPlan.model()).thenReturn("configured-model");
        assertThrows(IllegalArgumentException.class,()->new BookTaskContentWorkflow.Plan(infoPlan,
                new BookMetadataConfiguration.Plan(List.of()),null,selected,false,List.of(),List.of()));
        when(infoPlan.model()).thenReturn("");
        assertDoesNotThrow(()->new BookTaskContentWorkflow.Plan(infoPlan,
                new BookMetadataConfiguration.Plan(List.of()),null,selected,false,List.of(),List.of()));
    }

    BookTaskContentWorkflow.Plan supplementPlan() throws Exception {
        read();
        when(metadata.execute(any(),any(),anyList(),anyBoolean(),any())).thenReturn(new BookTaskMetadataStage.Result(
                new BookMetadataStage.Result(List.of(),false),state,new BookMetadataResolution.Result(ResolvedMetadata.of(Map.of()),List.of())));
        when(internet.execute(any(),any())).thenReturn(new BookInternetStage.Result(BookInternetStage.Status.DISABLED,null,null,false));
        var extension=mock(BookSupplementConfiguration.Plan.class);
        when(extension.extensionId()).thenReturn("extension.fixture");
        return new BookTaskContentWorkflow.Plan(infoPlan,new BookMetadataConfiguration.Plan(List.of()),null,null,false,List.of(extension),List.of());
    }

    @Test void failedOptionalCallCanContinueWithoutClaimingEnrichment() throws Exception {
        var plan=supplementPlan();
        when(analysis.execute(any(),any(),any(),any())).thenThrow(new BookSupplementFailure("调用失败"));
        when(covers.prepare(any(),any(),any(),any(),any(),any(),any())).thenReturn(new BookCoverPreparationStage.Result(List.of(),0));
        var reachedSave=new IllegalStateException("save boundary");
        when(content.execute(any(),any())).thenThrow(reachedSave);
        var observed=new java.util.concurrent.atomic.AtomicReference<BookTaskContentWorkflow.Observations>();
        var observer=new BookTaskContentWorkflow.Observer() {
            public void metadataReady(BookTaskContentWorkflow.Observations value) { observed.set(value); }
        };
        assertSame(reachedSave,assertThrows(IllegalStateException.class,()->workflow.execute(state.runId(),state.taskId(),plan,source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,true)));
        assertEquals("调用失败",observed.get().supplements().get(0).failure());
        assertNull(observed.get().supplements().get(0).result());
        verify(analysis,times(1)).execute(any(),any(),any(),any());
    }

    @Test void stopPolicyDoesNotSaveAfterFailedExtension() throws Exception {
        var plan=supplementPlan();
        when(analysis.execute(any(),any(),any(),any())).thenThrow(new BookSupplementFailure("调用失败"));
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        assertThrows(BookSupplementFailure.class,()->workflow.execute(state.runId(),state.taskId(),plan,source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,false));
        verify(observer).metadataReady(argThat(receipt->receipt.supplements().size()==1
                && "调用失败".equals(receipt.supplements().get(0).failure()) && receipt.metadata()==null));
        verifyNoInteractions(content,covers);
    }

    @Test void coverReceiptIsEmittedBeforeContentSaveEvenIfSavingFails() throws Exception {
        supplementPlan();
        var prepared=new BookCoverPreparationStage.Result(List.of(),1);
        when(covers.prepare(any(),any(),any(),any(),any(),any(),any())).thenReturn(prepared);
        var failure=new IllegalStateException("save failed");
        when(content.execute(any(),any())).thenThrow(failure);
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        assertSame(failure,assertThrows(IllegalStateException.class,()->workflow.execute(state.runId(),state.taskId(),plan(),source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,true)));
        var order=inOrder(observer,content);
        order.verify(observer).coversPrepared(prepared);
        order.verify(content).execute(any(),any());
        verify(observer,never()).contentSaved(any());
    }

    @Test void bestEffortNeverSwallowsPersistenceOrOwnershipErrors() throws Exception {
        var plan=supplementPlan();
        var invalid=new IllegalStateException("归属变化");
        when(analysis.execute(any(),any(),any(),any())).thenThrow(invalid);
        assertSame(invalid,assertThrows(IllegalStateException.class,()->workflow.execute(state.runId(),state.taskId(),plan,source,
                null,new ArtifactSourceRegistry(),false,()->{},new BookTaskContentWorkflow.Observer(){},true)));
        verifyNoInteractions(content,covers);
    }

    @Test void internetFailureContinuesOnlyWithExplicitPolicyAndKeepsFailureReceipt() throws Exception {
        supplementPlan();
        when(internet.execute(any(),any())).thenThrow(new BookInternetFailure("本次不会重复请求"));
        when(covers.prepare(any(),any(),any(),any(),any(),any(),any())).thenReturn(new BookCoverPreparationStage.Result(List.of(),0));
        var boundary=new IllegalStateException("save boundary");
        when(content.execute(any(),any())).thenThrow(boundary);
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        assertSame(boundary,assertThrows(IllegalStateException.class,()->workflow.execute(state.runId(),state.taskId(),plan(),source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,true)));
        verify(observer).metadataReady(argThat(receipt->receipt.internet()!=null
                &&receipt.internet().status()==BookInternetStage.Status.ERROR&&receipt.metadata()!=null));
        verify(internet,times(1)).execute(any(),any());
    }

    @Test void internetFailureStopsWithReceiptAndNeverSwallowsDatabaseFailure() throws Exception {
        supplementPlan();
        var observer=mock(BookTaskContentWorkflow.Observer.class);
        when(internet.execute(any(),any())).thenThrow(new BookInternetFailure("请求失败"));
        assertThrows(BookInternetFailure.class,()->workflow.execute(state.runId(),state.taskId(),plan(),source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,false));
        verify(observer).metadataReady(argThat(receipt->receipt.internet()!=null
                &&receipt.internet().status()==BookInternetStage.Status.ERROR&&receipt.metadata()==null));
        var invalid=new IllegalStateException("结果写入失败");
        doThrow(invalid).when(internet).execute(any(),any());
        assertSame(invalid,assertThrows(IllegalStateException.class,()->workflow.execute(state.runId(),state.taskId(),plan(),source,
                null,new ArtifactSourceRegistry(),false,()->{},observer,true)));
        verifyNoInteractions(content,covers,analysis);
    }
}
