package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.OutcomeFinding;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskExecutionStoreTest {
    final PipelineRunRepository runs=mock(PipelineRunRepository.class);
    final PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    final BookTaskExecutionStore store=new BookTaskExecutionStore(runs,tasks,mock(PipelineSourceArbitrationRepository.class),
            mock(PipelineMetadataDecisionRepository.class),mock(com.unifiedmedia.cms.service.AssetDecisionService.class),
            new com.fasterxml.jackson.databind.ObjectMapper());
    final UUID runId=UUID.randomUUID(),worker=UUID.randomUUID(),storage=UUID.randomUUID();
    final PipelineTask task=PipelineTask.builder().id(UUID.randomUUID()).runId(runId).jobId(UUID.randomUUID())
            .filePath("/book.txt").status("FAILED").currentAttemptNo(1).build();
    BookTaskExecutionStoreTest() {
        var run=PipelineRun.builder().id(runId).jobId(task.getJobId()).status(PipelineRunStatus.RUNNING)
                .executionOwner(worker).inputStorageNodeIdSnapshot(storage).build();
        when(runs.lockById(runId)).thenReturn(Optional.of(run));
        when(tasks.lockById(task.getId())).thenReturn(Optional.of(task));
        when(tasks.findByRunIdAndFilePath(runId,task.getFilePath())).thenReturn(Optional.of(task));
        ReflectionTestUtils.setField(store,"events",mock(BookTaskEvents.class));
    }

    @Test void purposeChoiceSurvivesResumeAndSkipFinishesWithoutAnAsset() {
        var review=new BookDocumentPurposeReview.Review("a".repeat(64),"INSTRUCTIONS",List.of("正文主要是操作说明"),"SKIP");
        var choice=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(review,Map.class);
        task.setOrganizationOutcome(Map.of("purposeReview",choice,"waiting",Map.of("kind","DOCUMENT_PURPOSE")));
        var lease=store.begin(runId,worker,VfsFile.builder().storageNodeId(storage).remotePath(task.getFilePath()).build()).orElseThrow();
        assertEquals(choice,task.getOrganizationOutcome().get("purposeReview"));
        assertFalse(task.getOrganizationOutcome().containsKey("waiting"));
        store.finish(lease,"SKIPPED",null);
        assertEquals("SKIPPED",task.getStatus());assertNull(task.getAssetId());
        assertNull(task.getContentVersionId());
    }

    @Test void retryStartsWithFreshReceiptsWithoutDeletingDurableContentIdentity() {
        task.setContentVersionId(UUID.randomUUID());
        var version=task.getContentVersionId();
        task.setOrganizationOutcome(Map.of("version",1,"dispatchFailed",true,"images",Map.of("cover","FAILED"),
                "content",Map.of("chapters",10),"publication",Map.of("failed",1),"waiting",Map.of("kind","SOURCE")));
        var lease=store.begin(runId,worker,VfsFile.builder().storageNodeId(storage).remotePath(task.getFilePath()).build()).orElseThrow();
        assertEquals(2,task.getCurrentAttemptNo());
        assertEquals("INFORMATION",task.getOrganizationOutcome().get("current"));
        assertNotNull(java.time.Instant.parse((String)task.getOrganizationOutcome().get("startedAt")));
        assertEquals(Set.of("version","current","startedAt"),task.getOrganizationOutcome().keySet());
        assertEquals(version,task.getContentVersionId());
        // Fresh current-attempt receipts, not the previous attempt's failed cover/publication.
        task.setOrganizationOutcome(new LinkedHashMap<>(Map.of("version",1,"content",Map.of("chapters",10),"publication",Map.of("failed",0))));
        store.finish(lease,"SUCCESS",null);
        assertEquals("SUCCESS",task.getStatus());assertFalse(task.getOrganizationOutcome().containsKey("dispatchFailed"));
        assertFalse(task.getOrganizationOutcome().containsKey("images"));
    }

    @Test void internetFailureReceiptKeepsOnlyTheTypedActionableCode() {
        store.metadata(new BookTaskExecutionStore.Lease(runId,task.getId(),worker),new BookTaskContentWorkflow.Observations(
                null,null,null,new BookInternetStage.Result(BookInternetStage.Status.ERROR,null,null,false,null,
                com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.BILLING),List.of(),null));
        var receipt=(Map<?,?>)task.getOrganizationOutcome().get("metadata");
        assertEquals("BILLING",receipt.get("internetFailure"));
        assertEquals("ERROR",receipt.get("internet"));
    }

    @Test void findingSummaryUsesTheSameSafeDiagnosticBoundary() {
        var lease = new BookTaskExecutionStore.Lease(runId, task.getId(), worker);
        store.findings(lease, List.of(OutcomeFinding.warn(OutcomeFinding.Category.ARCHIVE,
                "ARCHIVE_CORRECTION_PENDING", "ARCHIVE", "旧文件待清理 token=raw-secret /private/folder/book.txt")));
        var finding = (Map<?,?>) ((List<?>) task.getOrganizationOutcome().get("findings")).get(0);
        String summary = (String) finding.get("summary");
        assertTrue(summary.contains("旧文件待清理"));
        assertTrue(summary.contains("book.txt"));
        assertFalse(summary.contains("raw-secret"));
        assertFalse(summary.contains("/private/folder"));
    }

    @Test void sourceWaitingStoresMatcherReasonForTheTaskViews() {
        task.setOrganizationOutcome(Map.of("version", 1));
        var lease = store.begin(runId, worker, VfsFile.builder().storageNodeId(storage)
                .remotePath(task.getFilePath()).build()).orElseThrow();
        store.awaitSource(lease, new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest(
                "internet-metadata", "作品", "原作者", 1, List.of(),
                com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.MatchReason.AUTHOR_CONFLICT));
        assertEquals(Map.of("kind", "SOURCE", "source", "internet-metadata", "candidates", 1,
                "reason", "AUTHOR_CONFLICT"), task.getOrganizationOutcome().get("waiting"));
        assertEquals("PENDING_ARBITRATION", task.getStatus());
    }

    @Test void recoveredTextWarningsPersistInTheInformationReceipt() {
        String hash="a".repeat(64);task.setInputContentHash(hash);
        var result=mock(BookTaskInformationStage.Result.class,RETURNS_DEEP_STUBS);
        when(result.drafts().taskId()).thenReturn(task.getId());
        when(result.drafts().inputHash()).thenReturn(hash);
        when(result.information().identity().assistance()).thenReturn("NOT_CONFIGURED");
        when(result.information().identity().fields()).thenReturn(Map.of(
                "aliases",com.unifiedmedia.cms.pipeline.core.FieldValue.of(List.of("别名"),com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM),
                "tagline",com.unifiedmedia.cms.pipeline.core.FieldValue.of("作品短句",com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM),
                "privatePluginField",com.unifiedmedia.cms.pipeline.core.FieldValue.of("不展示",com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM)));
        when(result.information().file()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Result(
                com.unifiedmedia.cms.pipeline.payload.BookDocument.utf8(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT,"book.txt","完整正文�尾部"),
                hash,24,null,Map.of(),null,List.of("正文有1处编码损坏，已用�标记，请核对")));
        store.information(new BookTaskExecutionStore.Lease(runId,task.getId(),worker),result);
        var receipt=(Map<?,?>)task.getOrganizationOutcome().get("information");
        assertEquals(List.of("正文有1处编码损坏，已用�标记，请核对"),receipt.get("readWarnings"));
        assertEquals(List.of("aliases","tagline"),receipt.get("fields"));
    }

    @Test void failedCustomSourceReceiptContainsNameAndStatusButNoProviderDiagnostics() {
        var source=new BookMetadataStage.SourceResult("custom",new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR,
                Map.of(),null,false,List.of("private diagnostic"),null),"自定义资料库");
        String timeout=new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT).getMessage();
        var typed=new BookMetadataStage.SourceResult("jjwxc",new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR,
                Map.of(),null,false,List.of(timeout),null),"晋江文学城");
        var extension=new BookTaskContentWorkflow.SupplementResult("extension.custom",null,"private diagnostic","自定义补充");
        store.metadata(new BookTaskExecutionStore.Lease(runId,task.getId(),worker),new BookTaskContentWorkflow.Observations(
                null,new BookMetadataStage.Result(List.of(source,typed),false),null,null,List.of(extension),null));
        var receipt=(Map<?,?>)task.getOrganizationOutcome().get("metadata");
        assertEquals(List.of(Map.of("source","custom","name","自定义资料库","status","ERROR","fields",List.of(),"partial",false),
                Map.of("source","jjwxc","name","晋江文学城","status","ERROR","fields",List.of(),"partial",false,"summary",timeout)),receipt.get("sources"));
        assertEquals(List.of(Map.of("extension","extension.custom","name","自定义补充","status","FAILED","fields",List.of())),receipt.get("supplements"));
        assertFalse(receipt.toString().contains("private diagnostic"));
    }

    @Test void partialSourcePreservesSafeWarningWithoutProviderDiagnostics() {
        var source=new BookMetadataStage.SourceResult("jjwxc",new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,
                Map.of(),null,false,List.of("private provider URL or cookie"),null),"晋江文学城");
        store.metadata(new BookTaskExecutionStore.Lease(runId,task.getId(),worker),new BookTaskContentWorkflow.Observations(
                null,new BookMetadataStage.Result(List.of(source),false),null,null,List.of(),null));
        var receipt=(Map<?,?>)task.getOrganizationOutcome().get("metadata");
        assertEquals(List.of(Map.of("source","jjwxc","name","晋江文学城","status","FOUND","fields",List.of(),"partial",true)),receipt.get("sources"));
        assertFalse(receipt.toString().contains("private"));
    }

    @Test void unreadableCoversAreVisibleBeforeContentSaveAndClearedOnRetry() {
        var lease=new BookTaskExecutionStore.Lease(runId,task.getId(),worker);
        store.covers(lease,new BookCoverPreparationStage.Result(List.of(),2));
        assertEquals(Map.of("unreadable",2,"available",0,"rejectedQuality",0),task.getOrganizationOutcome().get("covers"));
        assertFalse(task.getOrganizationOutcome().containsKey("content"));
        store.begin(runId,worker,VfsFile.builder().storageNodeId(storage).remotePath(task.getFilePath()).build());
        assertFalse(task.getOrganizationOutcome().containsKey("covers"));
    }
}
