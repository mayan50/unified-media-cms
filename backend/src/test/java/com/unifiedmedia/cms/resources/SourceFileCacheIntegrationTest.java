package com.unifiedmedia.cms.resources;

import com.github.sardine.DavResource;
import com.github.sardine.Sardine;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实适配器+真实资源文件/索引，只有远端 SDK 被替换；不是外部 WebDAV/S3 服务验收。 */
class SourceFileCacheIntegrationTest {
    @TempDir Path temp;
    private FilesystemTemporaryFileService files;
    @BeforeEach void setup() { files = new FilesystemTemporaryFileService(temp.resolve("resources").toString()); }
    private VfsFile source() { return VfsFile.builder().remotePath("book.txt").fileName("book.txt").build(); }
    private StorageNode webNode() {
        return StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV")
                .connectionConfig("{\"url\":\"https://example.invalid/dav\"}").build();
    }
    private WebDAVStorageAdapter webDav(Sardine client) {
        WebDavClientFactory factory = mock(WebDavClientFactory.class);
        when(factory.create(null, null)).thenReturn(client);
        return new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class), new StorageCredentialPolicy(), factory, files, files);
    }
    private DavResource etag(String value) {
        DavResource resource = mock(DavResource.class); when(resource.getEtag()).thenReturn(value); return resource;
    }
    @Test void webDavChecksCurrentRevisionOnEachUseAndUsesIfMatchOnDownload() throws Exception {
        Sardine client = mock(Sardine.class);
        DavResource metadata = etag("\"v1\"");
        when(client.list(anyString(), eq(0))).thenReturn(List.of(metadata));
        when(client.get(anyString(), anyMap())).thenAnswer(inv -> new ByteArrayInputStream("book".getBytes()));
        var adapter = webDav(client); StorageNode node = webNode();
        Path a = adapter.downloadToSandbox(node, source(), "a"); files.releaseFile(a);
        Path b = adapter.downloadToSandbox(node, source(), "b");
        assertThat(a).isNotEqualTo(b); assertThat(Files.readString(b)).isEqualTo("book"); files.releaseFile(b);
        verify(client, times(2)).list(anyString(), eq(0));
        verify(client, times(1)).get(anyString(), eq(Map.of("If-Match", "\"v1\"")));
    }
    @Test void weakWebDavTagNeverBecomesReusableCache() throws Exception {
        Sardine client = mock(Sardine.class);
        DavResource metadata = etag("W/\"v1\"");
        when(client.list(anyString(), eq(0))).thenReturn(List.of(metadata));
        when(client.get(anyString())).thenAnswer(inv -> new ByteArrayInputStream("book".getBytes()));
        var adapter = webDav(client); StorageNode node = webNode();
        files.releaseFile(adapter.downloadToSandbox(node, source(), "a"));
        files.releaseFile(adapter.downloadToSandbox(node, source(), "b"));
        verify(client, times(2)).get(anyString()); assertThat(files.cacheRecords()).isEmpty();
    }
    @Test void versionChangedBetweenMetadataAndGetCannotPublishOldVersionCache() throws Exception {
        Sardine client = mock(Sardine.class);
        DavResource metadata = etag("\"v1\"");
        when(client.list(anyString(), eq(0))).thenReturn(List.of(metadata));
        when(client.get(anyString(), anyMap())).thenThrow(new IOException("fixture conditional request failed"));
        assertThatThrownBy(() -> webDav(client).downloadToSandbox(webNode(), source(), "a"))
                .hasMessage("WebDAV 下载失败，请检查连接与路径配置");
        assertThat(files.cacheRecords()).isEmpty();
    }
    @Test void webDavMetadataUnsupportedStillUsesOrdinaryDownloadWithoutCache() throws Exception {
        Sardine client = mock(Sardine.class);
        when(client.list(anyString(), eq(0))).thenThrow(new IOException("unsupported"));
        when(client.get(anyString())).thenReturn(new ByteArrayInputStream("book".getBytes()));
        Path file = webDav(client).downloadToSandbox(webNode(), source(), "a");
        assertThat(Files.readString(file)).isEqualTo("book"); files.releaseFile(file);
        assertThat(files.cacheRecords()).isEmpty();
    }
    private S3StorageAdapter s3(S3Client client) {
        var resolver = mock(SecretConfigValueResolver.class);
        when(resolver.resolveSensitiveValue(any())).thenAnswer(inv -> Optional.of(
                ResolvedSecret.of("fixture".getBytes(), ResolvedSecret.Source.MANAGED)));
        var factory = mock(S3ClientFactory.class); when(factory.create(any(), any(), any(), any())).thenReturn(client);
        return new S3StorageAdapter(resolver, new StorageCredentialPolicy(), factory, files, files);
    }
    private StorageNode s3Node() {
        return StorageNode.builder().id(UUID.randomUUID()).providerType("S3")
                .connectionConfig("{\"endpoint\":\"https://example.invalid\",\"bucket\":\"fixture\",\"region\":\"us-east-1\",\"accessKey\":\"fixture\",\"secretKey\":\"fixture\"}")
                .build();
    }
    private void response(S3Client client) {
        when(client.getObject(any(GetObjectRequest.class))).thenAnswer(inv -> new software.amazon.awssdk.core.ResponseInputStream<>(
                GetObjectResponse.builder().build(), software.amazon.awssdk.http.AbortableInputStream.create(
                new ByteArrayInputStream("book".getBytes()))));
    }
    @Test void s3ChecksHeadEveryTimeButDownloadsBodyOncePerVersion() throws Exception {
        S3Client client = mock(S3Client.class); response(client);
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().eTag("\"v1\"").build());
        var adapter = s3(client); StorageNode node = s3Node();
        files.releaseFile(adapter.downloadToSandbox(node, source(), "a"));
        Path b = adapter.downloadToSandbox(node, source(), "b"); assertThat(Files.readString(b)).isEqualTo("book"); files.releaseFile(b);
        verify(client, times(2)).headObject(any(HeadObjectRequest.class));
        verify(client, times(1)).getObject(argThat((GetObjectRequest r) -> "\"v1\"".equals(r.ifMatch())));
        verify(client, times(2)).close();
    }
    @Test void s3VersionIdChangeForcesNewDownloadAndBindsEachGetToVersion() {
        S3Client client = mock(S3Client.class); response(client);
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().versionId("one").build(), HeadObjectResponse.builder().versionId("two").build());
        var adapter = s3(client); StorageNode node = s3Node();
        files.releaseFile(adapter.downloadToSandbox(node, source(), "a"));
        files.releaseFile(adapter.downloadToSandbox(node, source(), "b"));
        verify(client).getObject(argThat((GetObjectRequest r) -> "one".equals(r.versionId())));
        verify(client).getObject(argThat((GetObjectRequest r) -> "two".equals(r.versionId())));
        assertThat(files.cacheRecords()).hasSize(2);
    }
    @Test void sourceScopeAndRevisionKeysAreIsolatedAndDoNotExposeRawConfiguration() {
        StorageNode a = s3Node(), b = s3Node();
        var first = SourceFileCacheIdentity.forVersion(a, "path/book.txt", "v1", "book.txt");
        assertThat(first.opaqueKey()).isNotEqualTo(SourceFileCacheIdentity.forVersion(b, "path/book.txt", "v1", "book.txt").opaqueKey());
        assertThat(first.opaqueKey()).isNotEqualTo(SourceFileCacheIdentity.forVersion(a, "path/book.txt", "v2", "book.txt").opaqueKey());
        assertThat(first.toString()).doesNotContain("path", "fixture", "example.invalid");
    }
    @Test void disabledCachingDoesNotAddMetadataRoundTrips() {
        files.configure(new FileCachePolicy(false, 100, true));
        S3Client client = mock(S3Client.class); response(client);
        var adapter = s3(client); StorageNode node = s3Node();
        files.releaseFile(adapter.downloadToSandbox(node, source(), "a"));
        files.releaseFile(adapter.downloadToSandbox(node, source(), "b"));
        verify(client, never()).headObject(any(HeadObjectRequest.class));
        verify(client, times(2)).getObject(any(GetObjectRequest.class));
        assertThat(files.cacheRecords()).isEmpty();
    }
}
