package com.unifiedmedia.cms.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.StorageNodeRequest;
import com.unifiedmedia.cms.dto.StorageNodeResponse;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialDtoLeakTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void storageEntityDoesNotSerializeRawConnectionConfig() throws Exception {
        String marker = "fixture-secret-not-real";
        StorageNode node = StorageNode.builder()
                .id(UUID.randomUUID())
                .name("example")
                .providerType("WEBDAV")
                .connectionConfig("{\"url\":\"https://example.invalid\",\"password\":\""
                        + marker + "\"}")
                .build();

        String json = mapper.writeValueAsString(node);
        assertThat(json).doesNotContain(marker)
                .doesNotContain("connectionConfig")
                .doesNotContain("password");
    }

    @Test
    void publicDtosContainStateButNoSecretReferenceField() throws Exception {
        StorageNodeResponse storage = StorageNodeResponse.builder()
                .id(UUID.randomUUID())
                .name("example")
                .providerType("WEBDAV")
                .connectionConfig(Map.of("url", "https://example.invalid"))
                .credentialStates(Map.of("password", true))
                .build();

        assertThat(mapper.writeValueAsString(storage))
                .doesNotContain("$secretRef")
                .doesNotContain("password\":\"")
                .contains("credentialStates");
    }

    @Test
    void requestDtoToStringNeverLeaksCredentialValues() {
        String managedUuid = "00000000-0000-0000-0000-000000000123";
        String apiKey = "fixture-api-key-not-real-managed:" + managedUuid;
        String password = "fixture-password-not-real";
        String accessKey = "fixture-access-key-not-real";
        String secretKey = "fixture-secret-key-not-real";

        SecretFieldUpdate update = new SecretFieldUpdate(SecretUpdateAction.REPLACE, apiKey);
        assertThat(update.toString())
                .contains("action=REPLACE")
                .contains("value=***")
                .doesNotContain(apiKey)
                .doesNotContain(managedUuid);

        StorageNodeRequest storage = new StorageNodeRequest();
        storage.setName("example-storage");
        storage.setProviderType("S3");
        storage.setConnectionConfig(Map.of("bucket", "example-bucket"));
        storage.setCredentialUpdates(Map.of(
                "password", new SecretFieldUpdate(SecretUpdateAction.REPLACE, password),
                "accessKey", new SecretFieldUpdate(SecretUpdateAction.REPLACE, accessKey),
                "secretKey", new SecretFieldUpdate(SecretUpdateAction.REPLACE, secretKey)));
        assertThat(storage.toString())
                .contains("name=example-storage")
                .contains("providerType=S3")
                .contains("example-bucket")
                .doesNotContain(password)
                .doesNotContain(accessKey)
                .doesNotContain(secretKey)
                .doesNotContain(managedUuid);
    }
}
