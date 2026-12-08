package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookContentSaveStageTest {
    private final BookContentService content = mock(BookContentService.class);
    private final BookVersionDraftService versions = mock(BookVersionDraftService.class);
    private final BookContentSaveStage stage = new BookContentSaveStage(content, versions);
    private BookContentSaveStage.Input input() {
        var document = BookDocument.of(MediaFormat.TXT, "测试.txt", StandardCharsets.UTF_8, "第一章\n正文");
        return new BookContentSaveStage.Input(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), VfsFile.builder().build(),
                document, ChapterCatalog.of(document.contentHash(), List.of(), false), ResolvedMetadata.of(Map.of()));
    }
    @Test void committedOwnerAndCurrentManualMetadataAreReturned() {
        var input = input(); var version = UUID.randomUUID(); var owner = UUID.randomUUID();
        var registered = new BookVersionDraftService.Registered(new AssetDraft(), new BookDetailDraft(),
                ResolvedMetadata.of(Map.of("title", FieldValue.of("当前人工标题", Confidence.HIGH))));
        when(content.storeForTask(input.taskId(), input.runId(), input.assetId(), input.source(), input.document(), input.chapters(), input.metadata())).thenReturn(version);
        when(content.ownerOfVersion(version)).thenReturn(owner);
        when(versions.readRegistered(owner, version)).thenReturn(registered);
        var result = stage.execute(input, () -> {});
        assertEquals(owner, result.assetId()); assertEquals(version, result.versionId());
        assertEquals("当前人工标题", result.registered().metadata().title());
        assertSame(input.document(), result.document());
        verify(content, never()).store(any(), any(), any(), any(), any());
    }
    @Test void cancellationBeforeSaveHasNoSideEffects() {
        assertThrows(CancellationException.class, () -> stage.execute(input(), () -> { throw new CancellationException(); }));
        verifyNoInteractions(content, versions);
    }
    @Test void failedPersistenceDoesNotReturnSuccessOrReadMetadata() {
        when(content.storeForTask(any(), any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("fixture"));
        assertThrows(IllegalStateException.class, () -> stage.execute(input(), () -> {}));
        verifyNoInteractions(versions);
    }
}
