package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationBatch;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.support.PathRenderingTestSupport;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookPublicationStageTest {
    private final BookPublicationPlanning planning = spy(new BookPublicationPlanning(PathRenderingTestSupport.renderer()));
    private final BookFileSaveStage files = mock(BookFileSaveStage.class);
    private final BookPublicationStage stage = new BookPublicationStage(planning, files);

    private BookPublicationStage.Input input(boolean manual) {
        var candidates = List.of(cover("a"), cover("b"));
        var selection = new BookAssetSelection.Input(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), ResolvedMetadata.of(Map.of()), candidates, AssetSlots.defaultSlots(), Map.of(),
                manual ? Map.of(AssetSlots.COVER, new ManualLocks.CandidateLock(AssetSlots.COVER, List.of("b"))) : Map.of(),
                null, false, false, null);
        var sources = new ArtifactSourceRegistry();
        sources.registerRemote("b", MediaSourceReference.parse("https://example.test/b.jpg"));
        return new BookPublicationStage.Input(selection, PublicationPolicy.defaultPolicy(), new AssetDraft(), null,
                null, null, "output-node", "books", SourceFileAction.NONE, sources);
    }

    private MediaArtifactCandidate cover(String id) {
        return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                AssetSlots.COVER, "catalog", "record", MediaSourceReference.parse("https://example.test/" + id + ".jpg"),
                .9, List.of(), null, id + ".jpg", null, Map.of(), false, null);
    }

    @Test void pendingChoiceStopsBeforePlanningOrWriting() {
        var result = stage.execute(input(false), (level, text) -> {}, () -> {});
        assertThat(result).isInstanceOf(BookPublicationStage.AwaitingSelection.class);
        verifyNoInteractions(planning, files);
    }

    @Test void selectedCandidateFlowsThroughRealPlanningAndOnlyExecutorResultCounts() {
        var input = input(true);
        var failure = new VfsSaveExecutor.ExecuteResult(List.of(), List.of(
                new VfsSaveExecutor.FailedCommand(AssetRole.COVER, "remote", "failed")));
        when(files.execute(anyList(), any())).thenReturn(failure);
        var result = (BookPublicationStage.Executed) stage.execute(input, (level, text) -> {}, () -> {});
        assertThat(result.execution()).isSameAs(failure);
        assertThat(result.execution().hasFailures()).isTrue();
        var batch = ArgumentCaptor.forClass(PublicationBatch.class);
        verify(files).execute(argThat(commands -> commands.size() == 1
                && commands.get(0).targetRole() == AssetRole.COVER), batch.capture());
        assertThat(batch.getValue().owner().assetId()).isEqualTo(input.selection().assetId());
        assertThat(batch.getValue().owner().versionId()).isEqualTo(input.selection().versionId());
        assertThat(batch.getValue().taskId()).isEqualTo(input.selection().taskId());
        assertThat(batch.getValue().owner().manualAttachmentPaths()).containsExactlyElementsOf(
                result.planning().manualAttachmentPaths());
        assertThat(batch.getValue().owner().manualAttachmentPaths()).hasSize(1);
        assertThat(batch.getValue().outputStorageNode()).isEqualTo("output-node");
        assertThat(batch.getValue().owner().recoverySources().get(result.planning().plan().entries().get(0).targetPath()).getReference())
                .isEqualTo("https://example.test/b.jpg");
    }

    @Test void missingSourceFailsBeforeAnyWrite() {
        var base = input(true);
        var input = new BookPublicationStage.Input(base.selection(), base.policy(), base.asset(), null,
                null, null, null, null, SourceFileAction.NONE, new ArtifactSourceRegistry());
        assertThatThrownBy(() -> stage.execute(input, (level, text) -> {}, () -> {}))
                .isInstanceOf(AssetPublisher.MissingSourceException.class);
        verifyNoInteractions(files);
    }

    @Test void cancellationAfterPlanningPreventsWrite() {
        var input = input(true);
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(() -> stage.execute(input, (level, text) -> {}, () -> {
            if (checks.incrementAndGet() == 3) throw new CancellationException();
        })).isInstanceOf(CancellationException.class);
        verify(planning).plan(any());
        verifyNoInteractions(files);
    }
}
