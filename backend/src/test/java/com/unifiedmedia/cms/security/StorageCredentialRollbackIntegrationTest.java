package com.unifiedmedia.cms.security;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.resolve.SecretConfigErrorCode;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteException;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import com.unifiedmedia.cms.security.store.ManagedSecretRepository;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;

/** SEC-02：多凭据写入中途失败时，StorageNode 与已创建 managed secret 必须同事务回滚。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners=StorageCredentialRollbackIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class StorageCredentialRollbackIntegrationTest {

    private static final String ADMIN_URL =
            envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER =
            envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME =
            "sec02_rb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final String TEST_MASTER_KEY_B64 = Base64.getEncoder().encodeToString(new byte[]{
            5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
            21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 1, 2, 3, 4});

    static {
        createDatabase(DB_NAME);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> databaseUrl(DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("cms.security.secrets.master-key", () -> TEST_MASTER_KEY_B64);
    }

    @Autowired StorageService storageService;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired ManagedSecretRepository managedSecretRepository;
    @SpyBean SecretConfigWriteService secretConfigWriteService;

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) {cleanup();}
    }

    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    @Test
    void secondCredentialFailureRollsBackNodeAndFirstManagedSecret() {
        long nodesBefore = storageNodeRepository.count();
        long secretsBefore = managedSecretRepository.count();
        AtomicInteger calls = new AtomicInteger();

        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 2) {
                throw new SecretConfigWriteException(
                        "托管密钥写入失败", SecretConfigErrorCode.PERSISTENCE_FAILURE);
            }
            return invocation.callRealMethod();
        }).when(secretConfigWriteService).protectForUpdate(any(), any());

        try {
            assertThatThrownBy(() -> storageService.createNode(
                    "sec02-rollback-s3", "S3",
                    Map.of("endpoint", "https://s3.example.invalid",
                            "region", "us-east-1", "bucket", "example-bucket"),
                    Map.of(
                            "accessKey", new SecretFieldUpdate(
                                    SecretUpdateAction.REPLACE, "example-access-key"),
                            "secretKey", new SecretFieldUpdate(
                                    SecretUpdateAction.REPLACE, "example-secret-key")),
                    false, false))
                    .isInstanceOf(SecretConfigWriteException.class);

            assertThat(calls.get()).isEqualTo(2);
            assertThat(storageNodeRepository.count()).isEqualTo(nodesBefore);
            assertThat(managedSecretRepository.count()).isEqualTo(secretsBefore);
            assertThat(storageNodeRepository.findAll())
                    .noneMatch(n -> "sec02-rollback-s3".equals(n.getName()));
        } finally {
            doCallRealMethod().when(secretConfigWriteService).protectForUpdate(any(), any());
        }
    }

    @Test
    void webDavUsernameWithReplacementPasswordSucceeds() {
        StorageNode created = storageService.createNode(
                "sec02-webdav-auth-ok", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", "example-user"),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password")),
                false, false);

        StorageNode reloaded = storageNodeRepository.findById(created.getId()).orElseThrow();
        assertThat(reloaded.getConfig().get("username")).isEqualTo("example-user");
        assertThat(reloaded.getConfig().get("password")).isInstanceOf(Map.class);
    }

    @Test
    void webDavUsernameWithoutPasswordFails() {
        long nodesBefore = storageNodeRepository.count();
        long secretsBefore = managedSecretRepository.count();

        assertThatThrownBy(() -> storageService.createNode(
                "sec02-webdav-missing-password", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", "example-user"),
                Map.of(), false, false))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("400 BAD_REQUEST");

        assertThat(storageNodeRepository.count()).isEqualTo(nodesBefore);
        assertThat(managedSecretRepository.count()).isEqualTo(secretsBefore);
    }

    @Test
    void anonymousWebDavWithReplacementPasswordFailsAndRollsBackNewSecret() {
        long nodesBefore = storageNodeRepository.count();
        long secretsBefore = managedSecretRepository.count();

        assertThatThrownBy(() -> storageService.createNode(
                "sec02-webdav-anon-replace", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", ""),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password")),
                false, false))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("400 BAD_REQUEST");

        assertThat(storageNodeRepository.count()).isEqualTo(nodesBefore);
        assertThat(managedSecretRepository.count()).isEqualTo(secretsBefore);
    }

    @Test
    void clearingUsernameWhileKeepingExistingPasswordFailsWithoutChangingNode() {
        StorageNode created = storageService.createNode(
                "sec02-webdav-keep-rejected", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", "example-user"),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password")),
                false, false);
        String configBefore = storageNodeRepository.findById(created.getId()).orElseThrow().getConnectionConfig();
        long secretsBefore = managedSecretRepository.count();

        assertThatThrownBy(() -> storageService.updateNode(
                created.getId(), null, "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", ""),
                Map.of("password", SecretFieldUpdate.keep()),
                null, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("400 BAD_REQUEST");

        StorageNode reloaded = storageNodeRepository.findById(created.getId()).orElseThrow();
        assertThat(reloaded.getConnectionConfig()).isEqualTo(configBefore);
        assertThat(managedSecretRepository.count()).isEqualTo(secretsBefore);
    }

    @Test
    void clearingUsernameAndPasswordExplicitlySwitchesWebDavToAnonymous() {
        StorageNode created = storageService.createNode(
                "sec02-webdav-clear-ok", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", "example-user"),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password")),
                false, false);

        storageService.updateNode(
                created.getId(), null, "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", ""),
                Map.of("password", new SecretFieldUpdate(SecretUpdateAction.CLEAR, null)),
                null, null);

        StorageNode reloaded = storageNodeRepository.findById(created.getId()).orElseThrow();
        assertThat(reloaded.getConfig().get("username")).isEqualTo("");
        assertThat(reloaded.getConfig()).doesNotContainKey("password");
    }

    @Test
    void failedAnonymousReplaceUpdateCreatesNoOrphanAndLeavesNodeUnchanged() {
        StorageNode created = storageService.createNode(
                "sec02-webdav-anon-existing", "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", ""),
                Map.of(), false, false);
        String configBefore = storageNodeRepository.findById(created.getId()).orElseThrow().getConnectionConfig();
        long secretsBefore = managedSecretRepository.count();

        assertThatThrownBy(() -> storageService.updateNode(
                created.getId(), null, "WEBDAV",
                Map.of("url", "https://dav.example.invalid/root", "username", ""),
                Map.of("password", new SecretFieldUpdate(
                        SecretUpdateAction.REPLACE, "fixture-webdav-password-2")),
                null, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("400 BAD_REQUEST");

        StorageNode reloaded = storageNodeRepository.findById(created.getId()).orElseThrow();
        assertThat(reloaded.getConnectionConfig()).isEqualTo(configBefore);
        assertThat(managedSecretRepository.count()).isEqualTo(secretsBefore);
    }

    private static String envOr(String key, String fallback) {
        String value = System.getenv(key);
        return value != null && !value.isBlank() ? value : fallback;
    }

    private static String databaseUrl(String databaseName) {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + databaseName);
    }

    private static void createDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + databaseName);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 SEC-02 rollback 一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + databaseName + " WITH (FORCE)");
        } catch (Exception ignored) {
            // @AfterAll + shutdown hook best effort。
        }
    }
}
