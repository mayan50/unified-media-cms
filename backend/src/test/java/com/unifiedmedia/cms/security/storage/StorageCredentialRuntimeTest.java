package com.unifiedmedia.cms.security.storage;

import com.github.sardine.Sardine;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.storage.S3ClientFactory;
import com.unifiedmedia.cms.pipeline.storage.S3StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.WebDAVStorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.WebDavClientFactory;
import com.unifiedmedia.cms.security.resolve.ResolvedSecret;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StorageCredentialRuntimeTest {

    @Test
    void webDavAdapterResolvesPasswordAtClientBoundaryAndClosesSecret() throws Exception {
        SecretConfigValueResolver resolver = mock(SecretConfigValueResolver.class);
        WebDavClientFactory factory = mock(WebDavClientFactory.class);
        Sardine sardine = mock(Sardine.class);
        ResolvedSecret secret = ResolvedSecret.of(
                "fixture-webdav-password".getBytes(StandardCharsets.UTF_8),
                ResolvedSecret.Source.MANAGED);
        when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.of(secret));
        when(factory.create("example-user", "fixture-webdav-password")).thenReturn(sardine);
        when(sardine.exists(anyString())).thenReturn(true);

        WebDAVStorageAdapter adapter =
                new WebDAVStorageAdapter(resolver, new StorageCredentialPolicy(), factory,
                        mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),
                        mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID())
                .name("example-webdav")
                .providerType("WEBDAV")
                .connectionConfig("""
                        {"url":"https://example.invalid/dav","username":"example-user",
                         "password":{"$secretRef":"managed:00000000-0000-0000-0000-000000000001"}}
                        """)
                .build();

        ConnectionTestResult result = adapter.testConnection(node);

        assertThat(result.success()).isTrue();
        verify(factory).create("example-user", "fixture-webdav-password");
        assertThat(secret.isClosed()).isTrue();
    }

    @Test
    void s3AdapterResolvesBothCredentialsAtClientBoundaryAndClosesSecrets() {
        SecretConfigValueResolver resolver = mock(SecretConfigValueResolver.class);
        S3ClientFactory factory = mock(S3ClientFactory.class);
        S3Client client = mock(S3Client.class);
        ResolvedSecret access = ResolvedSecret.of(
                "example-access-key".getBytes(StandardCharsets.UTF_8),
                ResolvedSecret.Source.MANAGED);
        ResolvedSecret secret = ResolvedSecret.of(
                "example-secret-key".getBytes(StandardCharsets.UTF_8),
                ResolvedSecret.Source.MANAGED);
        when(resolver.resolveSensitiveValue(any()))
                .thenReturn(Optional.of(access), Optional.of(secret));
        when(factory.create("https://s3.example.invalid", "us-east-1",
                "example-access-key", "example-secret-key")).thenReturn(client);
        when(client.headBucket(any(HeadBucketRequest.class)))
                .thenReturn(HeadBucketResponse.builder().build());

        S3StorageAdapter adapter =
                new S3StorageAdapter(resolver, new StorageCredentialPolicy(), factory,
                        mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),
                        mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID())
                .name("example-s3")
                .providerType("S3")
                .connectionConfig("""
                        {"endpoint":"https://s3.example.invalid","region":"us-east-1","bucket":"example-bucket",
                         "accessKey":{"$secretRef":"managed:00000000-0000-0000-0000-000000000001"},
                         "secretKey":{"$secretRef":"managed:00000000-0000-0000-0000-000000000002"}}
                        """)
                .build();

        ConnectionTestResult result = adapter.testConnection(node);

        assertThat(result.success()).isTrue();
        verify(factory).create("https://s3.example.invalid", "us-east-1",
                "example-access-key", "example-secret-key");
        assertThat(access.isClosed()).isTrue();
        assertThat(secret.isClosed()).isTrue();
    }
}
