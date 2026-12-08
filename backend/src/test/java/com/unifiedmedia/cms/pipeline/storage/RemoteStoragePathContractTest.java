package com.unifiedmedia.cms.pipeline.storage;

import com.github.sardine.DavResource;
import com.github.sardine.Sardine;
import com.github.sardine.impl.SardineException;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.security.resolve.ResolvedSecret;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real adapters, fake HTTP/SDK clients; no external storage or credentials. */
class RemoteStoragePathContractTest {
    private final Sardine dav = mock(Sardine.class);
    private final WebDavClientFactory davFactory = mock(WebDavClientFactory.class);
    private final StorageNode davNode = StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV")
            .connectionConfig("{\"url\":\"https://example.invalid/dav\"}").build();
    private WebDAVStorageAdapter webdav() {
        when(davFactory.create(null, null)).thenReturn(dav);
        return new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class), new StorageCredentialPolicy(), davFactory,
                mock(TemporaryFileService.class), mock(FileContentCache.class));
    }
    @Test void webdavEncodesLiteralPercentPlusAndSpacesExactlyOnce() throws Exception {
        var adapter = webdav();
        when(dav.exists(anyString())).thenReturn(true);
        assertThat(adapter.exists(davNode, "/books/name+%20 a.txt")).isTrue();
        verify(dav).exists("https://example.invalid/dav/books/name+%2520%20a.txt");
    }
    @Test void webdavBrowseReturnsServicePathAndRoundTripsWithoutPrefixDrift() throws Exception {
        var adapter = webdav();
        DavResource resource = mock(DavResource.class);
        when(resource.getName()).thenReturn("name+%20 a.txt");
        when(resource.getHref()).thenReturn(URI.create("/dav/books/name+%2520%20a.txt"));
        when(dav.list("https://example.invalid/dav/books", 1)).thenReturn(List.of(resource));
        when(dav.exists(anyString())).thenReturn(true);
        var files = adapter.listFiles(davNode, "/books");
        assertThat(files).hasSize(1);
        assertThat(files.get(0).getRemotePath()).isEqualTo("/books/name+%20 a.txt");
        adapter.exists(davNode, files.get(0).getRemotePath());
        verify(dav).exists("https://example.invalid/dav/books/name+%2520%20a.txt");
    }
    @Test void webdavRejectsOutOfServiceHrefInsteadOfGuessingFilename() throws Exception {
        var adapter = webdav();
        DavResource resource = mock(DavResource.class);
        when(resource.getName()).thenReturn("book.txt");
        when(resource.getHref()).thenReturn(URI.create("https://other.invalid/dav/book.txt"));
        when(dav.list(anyString(), eq(1))).thenReturn(List.of(resource));
        assertThatThrownBy(() -> adapter.listFiles(davNode, "/"))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("other.invalid");
    }
    @Test void webdavMoveUsesServerMoveAndProtectsReadOnlyAndRoot() throws Exception {
        var adapter = webdav();
        when(dav.exists(anyString())).thenReturn(true);
        adapter.rename(davNode, "/input/a.txt", "/output/a.txt");
        verify(dav).move("https://example.invalid/dav/input/a.txt", "https://example.invalid/dav/output/a.txt");
        verify(dav, never()).delete(anyString());
        davNode.setIsReadonly(true);
        assertThatThrownBy(() -> adapter.rename(davNode, "/input/a.txt", "/output/b.txt")).isInstanceOf(IllegalStateException.class);
        davNode.setIsReadonly(false);
        assertThatThrownBy(() -> adapter.delete(davNode, "/")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void webdavFailuresAreNotEmptyDirectoriesOrFalseMissing() throws Exception {
        var adapter = webdav();
        when(dav.list(anyString(), eq(1))).thenThrow(new IOException("fixture-sensitive-body"));
        when(dav.exists(anyString())).thenThrow(new IOException("fixture-sensitive-body"));
        assertThatThrownBy(() -> adapter.listFiles(davNode, null)).isInstanceOf(IllegalStateException.class).hasMessageNotContaining("fixture-sensitive-body");
        assertThatThrownBy(() -> adapter.exists(davNode, "/a.txt")).isInstanceOf(IllegalStateException.class).hasMessageNotContaining("fixture-sensitive-body");
    }
    @Test void webdavMissingRevisionIsDistinctFromAnUnavailableConnection() throws Exception {
        var adapter = webdav();
        SardineException missing = mock(SardineException.class);
        when(missing.getStatusCode()).thenReturn(404);
        when(dav.list("https://example.invalid/dav/books/work.json", 0))
                .thenThrow(missing).thenThrow(new IOException("fixture-sensitive-body"));
        assertThatThrownBy(() -> adapter.sourceRevision(davNode, "/books/work.json"))
                .isInstanceOfSatisfying(StorageProviderException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StorageProviderException.Code.NOT_FOUND));
        assertThatThrownBy(() -> adapter.sourceRevision(davNode, "/books/work.json"))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("fixture-sensitive-body");
    }
    @Test void s3BrowseAndCopyUseFullKeysWithoutAddedPrefix() {
        S3Client client = mock(S3Client.class);
        S3ClientFactory factory = mock(S3ClientFactory.class);
        SecretConfigValueResolver resolver = mock(SecretConfigValueResolver.class);
        when(resolver.resolveSensitiveValue(any())).thenAnswer(invocation -> Optional.of(
                ResolvedSecret.of(new byte[]{1}, ResolvedSecret.Source.MANAGED)));
        when(factory.create(any(), any(), any(), any())).thenReturn(client);
        StorageNode node = StorageNode.builder().id(UUID.randomUUID()).providerType("S3")
                .connectionConfig("{\"bucket\":\"example-bucket\",\"accessKey\":{},\"secretKey\":{}}").build();
        var adapter = new S3StorageAdapter(resolver, new StorageCredentialPolicy(), factory,
                mock(TemporaryFileService.class), mock(FileContentCache.class));
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder()
                .contents(S3Object.builder().key("books/a.txt").size(12L).build()).isTruncated(false).build());
        assertThat(adapter.listFiles(node, "/books").get(0).getRemotePath()).isEqualTo("books/a.txt");
        verify(client).listObjectsV2(argThat((ListObjectsV2Request r) -> r.bucket().equals("example-bucket") && r.prefix().equals("books/")));
        adapter.copyTo(node, "/books/a.txt", "/output/a.txt");
        verify(client).copyObject(argThat((CopyObjectRequest r) -> "example-bucket".equals(r.sourceBucket())
                && "books/a.txt".equals(r.sourceKey()) && "example-bucket".equals(r.destinationBucket())
                && "output/a.txt".equals(r.destinationKey())));
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenThrow(new IllegalStateException("fixture-sensitive-body"));
        assertThatThrownBy(() -> adapter.listFiles(node, "/books")).isInstanceOf(IllegalStateException.class).hasMessageNotContaining("fixture-sensitive-body");
    }
}
