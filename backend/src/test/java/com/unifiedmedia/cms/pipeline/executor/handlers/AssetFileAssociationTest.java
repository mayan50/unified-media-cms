package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationOwner;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssetFileAssociationTest {
    final AssetFileRepository files = mock(AssetFileRepository.class);
    final AssetRepository assets = mock(AssetRepository.class);
    final AssetFileDbHandler handler = new AssetFileDbHandler(files, mock(StorageNodeRepository.class), assets,
            mock(AssetContentVersionRepository.class),mock(com.unifiedmedia.cms.content.BookConversionRefreshQueue.class));
    final PublicationOwner context = new PublicationOwner(UUID.randomUUID(),null,null,null,java.util.Set.of());
    final UUID node = UUID.randomUUID();
    final VfsSaveCommand command = VfsSaveCommand.fromUri("https://example.test/book.epub", MediaCategory.BOOK,
            AssetRole.EPUB_CONVERTED, TargetEntityType.ASSET_FILE, "book.epub");
    final VfsFile output = VfsFile.builder().storageNodeId(node).remotePath("output/book.epub")
            .fileName("book.epub").size(42L).format(MediaFormat.EPUB).contentHash("b".repeat(64)).build();

    AssetFile existing() {
        var row = AssetFile.builder().id(UUID.randomUUID()).assetId(context.assetId()).storageNodeId(node)
                .remotePath(output.getRemotePath()).fileName("book.epub").contentHash("a".repeat(64))
                .mediaDetails(Map.of("assetRole", AssetRole.EPUB_CONVERTED.name())).build();
        when(assets.lockContentOwner(context.assetId())).thenReturn(Optional.of(new Asset()));
        when(files.findAllByRemotePathAndStorageNodeId(output.getRemotePath(), node)).thenReturn(List.of(row));
        return row;
    }
    @Test void updatesSameRecordRatherThanInsertingHistory() {
        var row = existing(); var id = row.getId();
        handler.savePublication(command, output, context);
        verify(files).save(same(row));
        assertThat(row.getId()).isEqualTo(id);
        assertThat(row.getContentHash()).isEqualTo("b".repeat(64));
        assertThat(row.getFileSize()).isEqualTo(42L);
        assertThat(row.getMediaDetails()).containsEntry("assetRole", "EPUB_CONVERTED");
    }
    @Test void rejectsAnotherWorkWithoutMutatingRow() {
        var row = existing(); row.setAssetId(UUID.randomUUID()); rejects(row);
    }
    @Test void rejectsSourceRoleWithoutMutatingRow() {
        var row = existing(); row.setMediaDetails(Map.of("assetRole", "ORIGINAL_SOURCE")); rejects(row);
    }
    @Test void rejectsBodyPurposeWithoutMutatingRow() {
        var row = existing(); row.setPublicationPurpose("BOOK_DOCUMENT"); rejects(row);
    }
    @Test void doesNotGuessVersionOwnership() {
        var row = existing(); row.setContentVersionId(UUID.randomUUID()); rejects(row);
    }
    @Test void refusesAmbiguousRowsInsteadOfPickingFirst() {
        var row = existing();
        when(files.findAllByRemotePathAndStorageNodeId(output.getRemotePath(), node)).thenReturn(List.of(row, row));
        rejects(row);
    }
    @Test void rejectsUnverifiedReplacementHash() {
        var row = existing(); output.setContentHash("sampled-hash"); rejects(row);
    }
    @Test void missingWorkFailsBeforeAssociationLookup() {
        when(assets.lockContentOwner(context.assetId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> handler.savePublication(command, output, context)).hasMessage("作品不存在");
        verifyNoInteractions(files);
    }
    void rejects(AssetFile row) {
        assertThatThrownBy(() -> handler.savePublication(command, output, context)).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(output.getRemotePath());
        verify(files, never()).save(any());
        assertThat(row.getContentHash()).isEqualTo("a".repeat(64));
        assertThat(row.getFileSize()).isNull();
    }
}
