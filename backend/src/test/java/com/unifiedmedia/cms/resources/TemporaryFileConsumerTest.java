package com.unifiedmedia.cms.resources;

import com.github.sardine.Sardine;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.VfsManagerImpl;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TemporaryFileConsumerTest {
    @TempDir Path temp;
    private FilesystemTemporaryFileService files;
    @BeforeEach void setup() { files = new FilesystemTemporaryFileService(temp.resolve("resources").toString()); }

    @Test void webDavDownloadUsesRegisteredRandomFileAndDoesNotUseRemoteNameAsLocalPath() throws Exception {
        Sardine client = mock(Sardine.class);
        when(client.get(anyString())).thenReturn(new ByteArrayInputStream("fixture".getBytes()));
        WebDavClientFactory factory = mock(WebDavClientFactory.class);
        when(factory.create(null, null)).thenReturn(client);
        var adapter = new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),
                new StorageCredentialPolicy(), factory, files, files);
        StorageNode node = StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV")
                .connectionConfig("{\"url\":\"https://example.invalid/dav\"}").build();
        VfsFile source = VfsFile.builder().remotePath("book.txt").fileName("../../escape.txt").build();
        Path downloaded = adapter.downloadToSandbox(node, source, "same-id");
        assertThat(Files.readString(downloaded)).isEqualTo("fixture");
        assertThat(downloaded.getFileName().toString()).startsWith("resource-");
        assertThat(files.releaseFile(downloaded).deleted()).isEqualTo(1);
        assertThat(temp.resolve("escape.txt")).doesNotExist();
    }

    @Test void webDavDownloadFailureReleasesPartialFile() throws Exception {
        Sardine client = mock(Sardine.class);
        when(client.get(anyString())).thenThrow(new IOException("fixture error"));
        WebDavClientFactory factory = mock(WebDavClientFactory.class);
        when(factory.create(null, null)).thenReturn(client);
        var adapter = new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),
                new StorageCredentialPolicy(), factory, files, files);
        StorageNode node = StorageNode.builder().providerType("WEBDAV")
                .connectionConfig("{\"url\":\"https://example.invalid/dav\"}").build();
        assertThatThrownBy(() -> adapter.downloadToSandbox(node, VfsFile.builder().remotePath("book.txt").build(), "same-id"))
                .hasMessageNotContaining("fixture error");
        try (var staged = Files.list(temp.resolve("resources/staging"))) { assertThat(staged.count()).isZero(); }
    }

    @Test void vfsStreamRetainsFileUntilCloseThenReleasesIt() throws Exception {
        Path staged = files.createStagingFile();
        Files.writeString(staged, "fixture");
        var manager = manager(staged);
        try (var stream = manager.getAsStream("webdav://fixture/book.txt")) {
            assertThat(staged).exists();
            assertThat(new String(stream.readAllBytes())).isEqualTo("fixture");
        }
        assertThat(staged).doesNotExist();
    }

    @Test void s3DownloadUsesTheSameTemporaryServiceAndClosesClient() throws Exception {
        var client = mock(software.amazon.awssdk.services.s3.S3Client.class);
        var response = new software.amazon.awssdk.core.ResponseInputStream<>(
                software.amazon.awssdk.services.s3.model.GetObjectResponse.builder().build(),
                software.amazon.awssdk.http.AbortableInputStream.create(new ByteArrayInputStream("s3 fixture".getBytes())));
        when(client.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class))).thenReturn(response);
        Path downloaded = s3(client).downloadToSandbox(s3Node(),
                VfsFile.builder().remotePath("book.txt").fileName("../not-a-local-path").build(), "same-id");
        assertThat(Files.readString(downloaded)).isEqualTo("s3 fixture");
        assertThat(files.releaseFile(downloaded).deleted()).isEqualTo(1);
        verify(client).close();
    }

    @Test void s3DownloadFailureReleasesTheAllocatedFile() throws Exception {
        var client = mock(software.amazon.awssdk.services.s3.S3Client.class);
        when(client.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class)))
                .thenThrow(new IllegalStateException("fixture sensitive detail"));
        assertThatThrownBy(() -> s3(client).downloadToSandbox(s3Node(),
                VfsFile.builder().remotePath("book.txt").build(), "same-id"))
                .hasMessageNotContaining("fixture sensitive detail");
        try (var staged = Files.list(temp.resolve("resources/staging"))) { assertThat(staged.count()).isZero(); }
        verify(client).close();
    }

    private S3StorageAdapter s3(software.amazon.awssdk.services.s3.S3Client client) {
        var resolver = mock(SecretConfigValueResolver.class);
        when(resolver.resolveSensitiveValue(any())).thenAnswer(inv -> Optional.of(
                com.unifiedmedia.cms.security.resolve.ResolvedSecret.of("fixture".getBytes(),
                        com.unifiedmedia.cms.security.resolve.ResolvedSecret.Source.MANAGED)));
        S3ClientFactory factory = mock(S3ClientFactory.class);
        when(factory.create(any(), any(), any(), any())).thenReturn(client);
        return new S3StorageAdapter(resolver, new StorageCredentialPolicy(), factory, files, files);
    }

    private StorageNode s3Node() {
        return StorageNode.builder().id(UUID.randomUUID()).providerType("S3")
                .connectionConfig("{\"endpoint\":\"https://example.invalid\",\"bucket\":\"fixture\",\"region\":\"us-east-1\",\"accessKey\":\"fixture\",\"secretKey\":\"fixture\"}")
                .build();
    }

    @Test void vfsWorkspaceCopyReleasesDownloadButRetainsWorkspaceForTask() throws Exception {
        Path staged = files.createStagingFile();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",staged.toFile());
        byte[] expected=Files.readAllBytes(staged);
        UUID taskId=UUID.randomUUID();
        var service=new com.unifiedmedia.cms.content.BookConversionCoverService(null,null,manager(staged));
        var cover=new com.unifiedmedia.cms.content.BookConversionCoverService.Cover("webdav://fixture/cover.png",DigestUtil.computeContentHash(staged),"image/png",expected.length);
        Path workspace=Path.of(service.copy(cover,name->files.createWorkspaceFile(taskId,name)).getLocalPath());
        assertThat(staged).doesNotExist();
        assertThat(Files.readAllBytes(workspace)).isEqualTo(expected);
        files.releaseWorkspace(taskId);
        assertThat(workspace).doesNotExist();
    }

    @Test void vfsCopyFailureAlsoReleasesDownloadedFile() {
        Path staged = files.createStagingFile();
        UUID taskId=UUID.randomUUID();
        var service=new com.unifiedmedia.cms.content.BookConversionCoverService(null,null,manager(staged));
        var cover=new com.unifiedmedia.cms.content.BookConversionCoverService.Cover("webdav://fixture/cover.png","f".repeat(64),"image/png",0);
        assertThatThrownBy(() -> service.copy(cover,name->files.createWorkspaceFile(taskId,name)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("内容已变化");
        assertThat(staged).doesNotExist();
        files.releaseWorkspace(taskId);
    }

    private VfsManagerImpl manager(Path sourcePath) {
        UUID nodeId = UUID.randomUUID();
        VfsFile source = VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                .remotePath("book.txt").fileName("book.txt").build();
        VfsUriResolverImpl resolver = mock(VfsUriResolverImpl.class);
        when(resolver.resolve(anyString())).thenReturn(source);
        StorageNodeRepository nodes = mock(StorageNodeRepository.class);
        StorageNode node = StorageNode.builder().id(nodeId).providerType("WEBDAV").build();
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));
        StorageAdapter adapter = mock(StorageAdapter.class);
        when(adapter.supports()).thenReturn("WEBDAV");
        when(adapter.downloadToSandbox(eq(node), any(), anyString())).thenReturn(sourcePath);
        return new VfsManagerImpl(resolver, new StorageAdapterRegistry(List.of(adapter)), nodes,
                files, mock(RemoteArtifactDownloader.class));
    }
}
