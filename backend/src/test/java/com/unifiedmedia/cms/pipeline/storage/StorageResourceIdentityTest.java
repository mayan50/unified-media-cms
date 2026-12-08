package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class StorageResourceIdentityTest {
    @TempDir Path root;
    StorageNode node(String type,String config) {
        return StorageNode.builder().id(UUID.randomUUID()).providerType(type).connectionConfig(config).build();
    }
    @Test void duplicateWebdavConnectionsRecognizeSameServiceAndAddress() {
        var a=node("WEBDAV","{\"url\":\"https://example.com/dav/\"}");
        var b=node("WEBDAV","{\"url\":\"https://EXAMPLE.com:443/dav\"}");
        assertThat(StorageResourceIdentity.sameResource(a,"/books/a.txt",b,"/books/a.txt")).isTrue();
        assertThat(StorageResourceIdentity.sameResource(a,"/books/a.txt",b,"/books/b.txt")).isFalse();
    }
    @Test void differentWebdavServicesAreNotTheSameConnection() {
        assertThat(StorageResourceIdentity.sameRemoteConnection(node("WEBDAV","{\"url\":\"https://example.com/dav-a\"}"),
                node("WEBDAV","{\"url\":\"https://example.com/dav-b\"}"))).isFalse();
    }
    @Test void s3AndMinioCanReferToSameBucket() {
        var a=node("S3","{\"endpoint\":\"https://example.com/\",\"bucket\":\"books\"}");
        var b=node("MINIO","{\"endpoint\":\"https://example.com\",\"bucket\":\"books\"}");
        assertThat(StorageResourceIdentity.sameResource(a,"a.txt",b,"a.txt")).isTrue();
    }
    @Test void differentBucketsAndUnknownEndpointsAreNotConflated() {
        var a=node("S3","{\"endpoint\":\"https://example.com\",\"bucket\":\"a\"}");
        var b=node("S3","{\"endpoint\":\"https://example.com\",\"bucket\":\"b\"}");
        assertThat(StorageResourceIdentity.sameRemoteConnection(a,b)).isFalse();
        assertThat(StorageResourceIdentity.sameRemoteConnection(node("S3","{}"),node("S3","{}"))).isFalse();
    }
    @Test void localHardlinkAcrossConnectionIdsIsTheSameResource() throws Exception {
        var a=Files.writeString(root.resolve("a.txt"),"fixture");var b=root.resolve("b.txt");Files.createLink(b,a);
        assertThat(StorageResourceIdentity.sameResource(node("LOCAL","{}"),a.toString(),node("LOCAL","{}"),b.toString())).isTrue();
    }
}
