package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookContentStorageTest {
    @TempDir Path root;
    final StorageAdapterRegistry registry=mock(StorageAdapterRegistry.class);
    final TemporaryFileService temporary=mock(TemporaryFileService.class);
    final StorageAdapter adapter=mock(StorageAdapter.class);
    final BookContentStorage storage=new BookContentStorage(registry,temporary,"gzip");

    @Test void remoteOutageCannotBeClassifiedAsMissing() {
        var node=node("S3"); var file=file(root.resolve("missing"));
        when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.exists(node,file.getRemotePath())).thenThrow(new IllegalStateException("https://private/?token=fixture"));
        assertState(node,file,ContentResourceException.State.UNAVAILABLE);
        verify(adapter,never()).downloadToSandbox(any(),any(),any());
    }

    @Test void missingObjectInUnavailableBucketIsUnavailable() {
        var node=node("S3"); var file=file(root.resolve("missing"));
        when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.testConnection(node)).thenReturn(ConnectionTestResult.fail("fixture"));
        assertState(node,file,ContentResourceException.State.UNAVAILABLE);
    }

    @Test void missingObjectInAccessibleBucketIsMissing() {
        var node=node("S3"); var file=file(root.resolve("missing"));
        when(registry.getAdapter("S3")).thenReturn(adapter);
        when(adapter.testConnection(node)).thenReturn(ConnectionTestResult.ok("fixture"));
        assertState(node,file,ContentResourceException.State.MISSING);
    }

    @Test void localMissingFileAndMissingRootAreDifferent() throws Exception {
        var node=node("LOCAL"); var file=file(root.resolve("resource/body.gz"));
        assertState(node,file,ContentResourceException.State.MISSING);
        file.setResourceRoot(root.resolve("offline-volume").toString());
        assertState(node,file,ContentResourceException.State.UNAVAILABLE);
    }

    @Test void verifiedStorageBytesStillNeedValidEncodingAndLogicalSize() throws Exception {
        var node=node("LOCAL"); var path=root.resolve("body.gz");
        long logical=BookContentCodec.write(path,"正文",BookContentCodec.Encoding.GZIP,100);
        var file=file(path); file.setFileSize(Files.size(path));file.setContentHash(DigestUtil.computeContentHash(path));
        file.setContentEncoding("GZIP");file.setLogicalSize(logical);
        when(registry.getAdapter("LOCAL")).thenReturn(adapter);
        when(adapter.downloadToSandbox(eq(node),any(),any())).thenReturn(path);
        assertThat(storage.read(node,file)).isEqualTo("正文");
        file.setLogicalSize(logical+1);
        assertState(node,file,ContentResourceException.State.CORRUPT);
        verify(temporary,times(2)).releaseFile(path);
    }

    @Test void invalidCompressionConfigFailsWithSafeMessage() {
        assertThatThrownBy(()->new BookContentStorage(registry,temporary,"fixture-secret"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("fixture-secret");
    }

    StorageNode node(String type) { return StorageNode.builder().id(UUID.randomUUID()).providerType(type).build(); }
    AssetFile file(Path path) { return AssetFile.builder().id(UUID.randomUUID()).remotePath(path.toString()).resourceRoot(root.toString()).build(); }
    void assertState(StorageNode node,AssetFile file,ContentResourceException.State state) {
        assertThatThrownBy(()->storage.read(node,file)).isInstanceOfSatisfying(ContentResourceException.class,
                e->{assertThat(e.state()).isEqualTo(state);assertThat(e.toString()).doesNotContain("private","token=",root.toString());});
    }
}
