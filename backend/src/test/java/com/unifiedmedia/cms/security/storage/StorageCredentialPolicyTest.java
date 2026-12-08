package com.unifiedmedia.cms.security.storage;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class StorageCredentialPolicyTest {

    private final StorageCredentialPolicy policy = new StorageCredentialPolicy();

    @Test
    void providerSchemasAreAuthoritative() {
        assertThat(policy.schema("LOCAL").sensitiveFields()).isEmpty();
        assertThat(policy.schema("WEBDAV").sensitiveFields()).containsExactly("password");
        assertThat(policy.schema("S3").sensitiveFields()).containsExactlyInAnyOrder("accessKey", "secretKey");
        assertThat(policy.schema("MINIO").sensitiveFields()).containsExactlyInAnyOrder("accessKey", "secretKey");
        assertThat(policy.schema("S3").requiredCredentials())
                .containsExactlyInAnyOrder("accessKey", "secretKey");
    }

    @Test
    void ordinaryConfigRejectsSensitiveAndCrossProviderFields() {
        assertThat(policy.validateOrdinaryConfig("WEBDAV",
                Map.of("url", "https://example.invalid/dav", "username", "example")))
                .containsOnlyKeys("url", "username");

        assertThatThrownBy(() -> policy.validateOrdinaryConfig("WEBDAV",
                Map.of("password", "fixture-secret-not-real")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.validateCredentialField("WEBDAV", "accessKey"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void configuredStateAcceptsOnlySupportedExactSecretRef() {
        assertThat(policy.credentialConfigured("WEBDAV", "password",
                Map.of("$secretRef", "managed:" + UUID.randomUUID()))).isTrue();
        assertThat(policy.credentialConfigured("WEBDAV", "password",
                Map.of("$secretRef", "env:WEBDAV_PASSWORD"))).isTrue();
        assertThat(policy.credentialConfigured("WEBDAV", "password",
                "fixture-secret-not-real")).isFalse();
        assertThat(policy.credentialConfigured("WEBDAV", "password",
                Map.of("$secretRef", "managed:" + UUID.randomUUID(), "extra", "x"))).isFalse();
    }
}
