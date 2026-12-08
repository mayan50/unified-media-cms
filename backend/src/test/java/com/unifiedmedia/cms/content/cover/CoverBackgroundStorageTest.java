package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoverBackgroundStorageTest {
    @TempDir Path root;
    final StorageAdapterRegistry registry=mock(StorageAdapterRegistry.class);
    final TemporaryFileService temporary=mock(TemporaryFileService.class);
    final StorageAdapter adapter=mock(StorageAdapter.class);
    final CoverBackgroundStorage storage=new CoverBackgroundStorage(registry,temporary);

    @Test void remoteOutageIsNotMissingAndProviderMessageIsNotExposed() {
        var node=node("S3");when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.exists(node,"background.png")).thenThrow(new IllegalStateException("https://private/?token=fixture"));
        state(node,"background.png",CoverBackgroundStorage.ResourceException.State.UNAVAILABLE);
        verify(adapter,never()).downloadToSandbox(any(),any(),any());
    }

    @Test void missingBucketAndMissingObjectHaveDifferentStates() {
        var node=node("S3");when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.testConnection(node)).thenReturn(ConnectionTestResult.fail("fixture"));
        state(node,"background.png",CoverBackgroundStorage.ResourceException.State.UNAVAILABLE);
        when(adapter.testConnection(node)).thenReturn(ConnectionTestResult.ok("fixture"));
        state(node,"background.png",CoverBackgroundStorage.ResourceException.State.MISSING);
    }

    @Test void maintainingStorageNeverAttemptsRead() {
        var node=node("S3");node.setIsMaintaining(true);
        state(node,"background.png",CoverBackgroundStorage.ResourceException.State.UNAVAILABLE);
        verifyNoInteractions(registry);
    }

    @Test void downloadedOversizedFileIsCorruptAndBorrowedFileIsReleased() throws Exception {
        var node=node("S3");when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.exists(node,"background.png")).thenReturn(true);
        Path downloaded=root.resolve("downloaded");
        Files.write(downloaded,new byte[CoverBackgroundCodec.MAX_UPLOAD_BYTES+2]);
        when(adapter.downloadToSandbox(eq(node),any(),any())).thenReturn(downloaded);
        assertThatThrownBy(()->storage.read(node,"bucket","background.png","a".repeat(64),Files.size(downloaded),80,50))
                .isInstanceOfSatisfying(CoverBackgroundStorage.ResourceException.class,
                        e->assertThat(e.state()).isEqualTo(CoverBackgroundStorage.ResourceException.State.CORRUPT));
        verify(temporary).releaseFile(downloaded);
    }

    @Test void failedUploadReleasesOnlyItsStagingFile() throws Exception {
        var node=node("S3");when(registry.getAdapter("S3")).thenReturn(adapter);
        Path staging=Files.createTempFile(root,"stage-",".png");when(temporary.createStagingFile()).thenReturn(staging);
        var prepared=prepared();
        doThrow(new IllegalStateException("private token=fixture")).when(adapter).uploadFromSandbox(eq(node),eq(staging),eq("background.png"));
        assertThatThrownBy(()->storage.upload(node,"bucket","background.png",prepared))
                .isInstanceOfSatisfying(CoverBackgroundStorage.ResourceException.class,
                        e->{assertThat(e.state()).isEqualTo(CoverBackgroundStorage.ResourceException.State.UNAVAILABLE);
                            assertThat(e.toString()).doesNotContain("private","fixture");});
        verify(temporary).releaseFile(staging);verify(adapter,never()).delete(any(),any());
        assertThat(Files.readAllBytes(staging)).isEqualTo(prepared.png());
    }

    @Test void readonlyUploadDoesNotAllocateOrWrite() throws Exception {
        var node=node("S3");node.setIsReadonly(true);
        assertThatThrownBy(()->storage.upload(node,"bucket","background.png",prepared()))
                .isInstanceOf(CoverBackgroundStorage.ResourceException.class);
        verifyNoInteractions(registry,temporary);
    }

    void state(StorageNode node,String address,CoverBackgroundStorage.ResourceException.State state) {
        assertThatThrownBy(()->storage.read(node,root.toString(),address,"a".repeat(64),1,80,50))
                .isInstanceOfSatisfying(CoverBackgroundStorage.ResourceException.class,
                        e->{assertThat(e.state()).isEqualTo(state);assertThat(e.toString()).doesNotContain("private","token=",root.toString());});
    }
    StorageNode node(String type) {return StorageNode.builder().id(UUID.randomUUID()).providerType(type).build();}
    CoverBackgroundCodec.Prepared prepared() throws Exception {
        var image=new java.awt.image.BufferedImage(80,50,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();assertThat(javax.imageio.ImageIO.write(image,"png",bytes)).isTrue();image.flush();
        return CoverBackgroundCodec.prepare(new java.io.ByteArrayInputStream(bytes.toByteArray()));
    }
}
