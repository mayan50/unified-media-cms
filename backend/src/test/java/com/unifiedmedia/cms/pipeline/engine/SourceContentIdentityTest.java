package com.unifiedmedia.cms.pipeline.engine;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.SourceArbitrationService;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SourceContentIdentityTest {
    private final AssetRepository assets = mock(AssetRepository.class);
    private final AssetFileRepository files = mock(AssetFileRepository.class);
    private final AssetContentVersionRepository versions = mock(AssetContentVersionRepository.class);
    private final PipelineTaskRepository tasks = mock(PipelineTaskRepository.class);
    private final AssetDraftMapper mapper = mock(AssetDraftMapper.class);
    private final UUID storage = UUID.randomUUID(), oldId = UUID.randomUUID();
    private final Asset old = Asset.builder().id(oldId).title("old").mediaType("BOOK").build();
    private final com.unifiedmedia.cms.product.BookInputOwnership ownership =
            new com.unifiedmedia.cms.product.BookInputOwnership(assets, files, versions);

    private UUID build(String currentHash, String recordedHash) {
        when(assets.findById(oldId)).thenReturn(Optional.of(old));
        when(assets.save(any())).thenAnswer(invocation -> {
            Asset created = invocation.getArgument(0); created.setId(UUID.randomUUID()); return created;
        });
        when(mapper.createDraftFromEntity(any())).thenReturn(new AssetDraft());
        AssetFile record = AssetFile.builder().assetId(oldId).storageNodeId(storage)
                .remotePath("/book.txt").contentHash(recordedHash)
                .mediaDetails(Map.of("assetRole", "ORIGINAL_SOURCE")).build();
        when(files.findAllByRemotePathAndStorageNodeId("/book.txt", storage)).thenReturn(List.of(record));
        return ownership.resolve(VfsFile.builder().remotePath("/book.txt").storageNodeId(storage)
                .contentHash(currentHash).build()).getId();
    }

    @Test void samePathChangedContentDoesNotBindOldWork() {
        assertThat(build("a".repeat(64), "b".repeat(64))).isNotEqualTo(oldId);
        verify(assets, never()).deleteById(any());
    }

    @Test void samePathAndCompleteContentCanReuseKnownResult() {
        assertThat(build("a".repeat(64), "a".repeat(64))).isEqualTo(oldId);
        verify(assets, never()).save(any());
    }

    @Test void oldSampledFingerprintCannotAuthorizeReuse() {
        assertThat(build("a".repeat(32), "a".repeat(32))).isNotEqualTo(oldId);
        verify(files, never()).findByContentHash(any());
    }

    @Test void unreadableContentNeverFallsBackToPathReuse() {
        assertThat(build(null, "a".repeat(64))).isNotEqualTo(oldId);
        verify(files, never()).findByContentHash(any());
    }

    @Test void convertedFileHashCannotBindInputToItsOwner() {
        when(files.findByContentHash("a".repeat(64))).thenReturn(List.of(
                AssetFile.builder().assetId(oldId).contentHash("a".repeat(64))
                        .mediaDetails(Map.of("assetRole", "EPUB_CONVERTED")).build()));
        assertThat(build("a".repeat(64), "b".repeat(64))).isNotEqualTo(oldId);
    }

    @Test void identicalContentWithMultipleOwnersDoesNotPickAnArbitraryWork() {
        UUID otherId = UUID.randomUUID();
        when(assets.findById(otherId)).thenReturn(Optional.of(Asset.builder().id(otherId).title("other").build()));
        when(files.findByContentHash("a".repeat(64))).thenReturn(List.of(
                AssetFile.builder().assetId(oldId).mediaDetails(Map.of("assetRole", "ORIGINAL_SOURCE")).build(),
                AssetFile.builder().assetId(otherId).mediaDetails(Map.of("assetRole", "ORIGINAL_SOURCE")).build()));
        assertThat(build("a".repeat(64), "b".repeat(64))).isNotIn(oldId, otherId);
    }

    @Test void formalSourceBindingCanReuseWithoutOriginalFileRecord() {
        when(versions.findOwnersBySourceHash("a".repeat(64))).thenReturn(List.of(oldId));
        assertThat(build("a".repeat(64), "b".repeat(64))).isEqualTo(oldId);
        verify(assets,never()).save(any());
    }

    @Test void pathMatchCannotHideConflictingFormalBindingOwner() {
        UUID otherId=UUID.randomUUID();
        when(assets.findById(otherId)).thenReturn(Optional.of(Asset.builder().id(otherId).title("other").build()));
        when(versions.findOwnersBySourceHash("a".repeat(64))).thenReturn(List.of(otherId));
        assertThat(build("a".repeat(64),"a".repeat(64))).isNotIn(oldId,otherId);
    }

    @Test void directOwnershipUsesFormalBindingWithoutAnyTaskContext() {
        when(assets.findById(oldId)).thenReturn(Optional.of(old));
        when(versions.findOwnersBySourceHash("a".repeat(64))).thenReturn(List.of(oldId));
        var input=VfsFile.builder().remotePath("/different-path.txt").contentHash("a".repeat(64)).build();
        var result=new com.unifiedmedia.cms.product.BookInputOwnership(assets,files,versions).resolve(input);
        assertThat(result).isSameAs(old);
        verifyNoInteractions(tasks,mapper);
        verify(assets,never()).save(any());
    }
}
