package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LibraryCoverLeaseTest {
    @TempDir Path root;

    @Test void remoteCoverBorrowIsReleasedAfterSync() throws Exception { check("CLOUD115", false); }
    @Test void remoteCoverBorrowIsReleasedWhenSyncFails() throws Exception { check("CLOUD115", true); }
    @Test void localOriginalCoverIsNeverReleased() throws Exception { check("LOCAL", false); }
    @Test void verifiedStagedBytesAvoidTheRemoteDownload() throws Exception { check("CLOUD115", false, new byte[]{1,2,3}, true); }
    @Test void changedStagedBytesFallBackToThePublishedAttachment() throws Exception { check("CLOUD115", false, new byte[]{4,5,6}, false); }

    private void check(String provider, boolean fail) throws Exception {
        check(provider, fail, null, false);
    }

    private void check(String provider, boolean fail, byte[] stagedBytes, boolean reused) throws Exception {
        var groupId=UUID.randomUUID(); var versionId=UUID.randomUUID(); var coverId=UUID.randomUUID();
        var groups=mock(CollectionGroupRepository.class); var versions=mock(AssetContentVersionRepository.class);
        var attachments=mock(AssetAttachmentRepository.class); var metadata=mock(CollectionMetadataService.class);
        var adapters=mock(StorageAdapterRegistry.class,RETURNS_DEEP_STUBS); var temporary=mock(TemporaryFileService.class);
        var service=mock(LibraryPublicationIndexer.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service,"groups",groups);ReflectionTestUtils.setField(service,"versions",versions);
        ReflectionTestUtils.setField(service,"attachments",attachments);ReflectionTestUtils.setField(service,"metadata",metadata);
        ReflectionTestUtils.setField(service,"adapters",adapters);ReflectionTestUtils.setField(service,"temporary",temporary);
        when(groups.findById(groupId)).thenReturn(Optional.of(CollectionGroup.builder().id(groupId).adoptedMetadata(Map.of()).build()));
        var version=AssetContentVersion.builder().id(versionId).build();version.setCoverAttachmentId(coverId);
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType(provider).build();
        byte[] recordedBytes = {1, 2, 3};
        String attachmentHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeBytesHash(recordedBytes);
        when(attachments.findById(coverId)).thenReturn(Optional.of(AssetAttachment.builder().storageNode(node).fileName("cover.jpg").relativePath("/cover.jpg").fileSize(3L).contentHash(attachmentHash).build()));
        Path borrowed=Files.write(root.resolve("cover.jpg"),recordedBytes);
        when(adapters.getAdapter(provider).downloadToSandbox(eq(node),any(),eq("library-cover"))).thenReturn(borrowed);
        if(fail)when(metadata.storeCover(eq(groupId),any(),eq("jpg"))).thenThrow(new IllegalStateException("sync unavailable"));
        else when(metadata.storeCover(eq(groupId),any(),eq("jpg"))).thenReturn(Map.of("syncState","SYNCED"));
        if(fail)assertThatThrownBy(()->service.sync(groupId,versionId)).hasMessage("sync unavailable");
        else if (stagedBytes == null) assertThat(service.sync(groupId,versionId)).isTrue();
        else assertThat(service.sync(groupId, versionId, Files.write(root.resolve("staged.jpg"), stagedBytes))).isTrue();
        if(provider.equals("LOCAL") || reused) verifyNoInteractions(temporary);
        else verify(temporary).releaseFile(borrowed);
        verify(adapters.getAdapter(provider), times(reused ? 0 : 1)).downloadToSandbox(eq(node), any(), eq("library-cover"));
        verify(metadata).storeCover(groupId, recordedBytes, "jpg");
        assertThat(borrowed).hasBinaryContent(recordedBytes);
    }
}
