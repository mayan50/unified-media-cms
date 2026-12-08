package com.unifiedmedia.cms.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** SEC-02 V8：只清旧明文字段，保留普通字段、安全 secretRef 与业务行。 */
class CredentialV8MigrationIntegrationTest {

    private static final String ADMIN_URL =
            envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER =
            envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME =
            "sec02_v8_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    static {
        createDatabase(DB_NAME);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
    }

    @AfterAll
    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    @Test
    void v8RemovesOnlyPlaintextCredentialFieldsAndPreservesRowsAndSafeRefs() throws Exception {
        Flyway toV7 = Flyway.configure()
                .dataSource(databaseUrl(), ADMIN_USER, ADMIN_PASSWORD)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("7"))
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .load();
        toV7.migrate();

        UUID llmId = UUID.randomUUID();
        UUID webdavId = UUID.randomUUID();
        UUID s3Id = UUID.randomUUID();
        UUID minioId = UUID.randomUUID();
        String safe1 = "managed:00000000-0000-0000-0000-000000000001";
        String safe2 = "managed:00000000-0000-0000-0000-000000000002";

        try (Connection c = DriverManager.getConnection(databaseUrl(), ADMIN_USER, ADMIN_PASSWORD)) {
            insert(c, """
                    INSERT INTO app_settings(id, setting_key, setting_value, created_at, updated_at)
                    VALUES (?, 'llm_config', CAST(? AS jsonb), CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, llmId, """
                    {"provider":"openai","baseUrl":"https://example.invalid","modelName":"m",
                     "executionMode":"serial","thinkingMode":"off","apiKey":"old-llm-plaintext"}
                    """);
            insertStorage(c, webdavId, "WEBDAV", "sec02-webdav", """
                    {"url":"https://dav.example.invalid","username":"example","password":"old-webdav-plaintext"}
                    """);
            insertStorage(c, s3Id, "S3", "sec02-s3", """
                    {"endpoint":"https://s3.example.invalid","region":"us-east-1","bucket":"b",
                     "accessKey":"old-access-plaintext",
                     "secretKey":{"$secretRef":"managed:00000000-0000-0000-0000-000000000001"}}
                    """);
            insertStorage(c, minioId, "MINIO", "sec02-minio", """
                    {"endpoint":"https://minio.example.invalid","region":"us-east-1","bucket":"b",
                     "accessKey":{"$secretRef":"managed:00000000-0000-0000-0000-000000000002"},
                     "secretKey":"old-secret-plaintext"}
                    """);
        }

        int storageCountBefore = scalarInt("SELECT count(*) FROM storage_nodes");
        int appSettingsCountBefore = scalarInt("SELECT count(*) FROM app_settings");
        int assetsBefore = scalarInt("SELECT count(*) FROM assets");
        int jobsBefore = scalarInt("SELECT count(*) FROM pipeline_jobs");
        int runsBefore = scalarInt("SELECT count(*) FROM pipeline_runs");
        int templatesBefore = scalarInt("SELECT count(*) FROM templates");

        Flyway latest = Flyway.configure()
                .target(MigrationVersion.fromVersion("8"))
                .dataSource(databaseUrl(), ADMIN_USER, ADMIN_PASSWORD)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(latest.migrate().migrationsExecuted).isZero();

        Map<String, Object> llm = json("SELECT setting_value::text FROM app_settings WHERE id=?", llmId);
        assertThat(llm)
                .doesNotContainKey("apiKey")
                .containsEntry("provider", "openai")
                .containsEntry("modelName", "m");

        Map<String, Object> webdav = json(
                "SELECT connection_config::text FROM storage_nodes WHERE id=?", webdavId);
        assertThat(webdav)
                .doesNotContainKey("password")
                .containsEntry("url", "https://dav.example.invalid")
                .containsEntry("username", "example");

        Map<String, Object> s3 = json(
                "SELECT connection_config::text FROM storage_nodes WHERE id=?", s3Id);
        assertThat(s3).doesNotContainKey("accessKey");
        assertThat(s3.get("secretKey")).isEqualTo(Map.of("$secretRef", safe1));

        Map<String, Object> minio = json(
                "SELECT connection_config::text FROM storage_nodes WHERE id=?", minioId);
        assertThat(minio).doesNotContainKey("secretKey");
        assertThat(minio.get("accessKey")).isEqualTo(Map.of("$secretRef", safe2));

        assertThat(scalarInt("SELECT count(*) FROM storage_nodes")).isEqualTo(storageCountBefore);
        assertThat(scalarInt("SELECT count(*) FROM app_settings")).isEqualTo(appSettingsCountBefore);
        assertThat(scalarInt("SELECT count(*) FROM assets")).isEqualTo(assetsBefore);
        assertThat(scalarInt("SELECT count(*) FROM pipeline_jobs")).isEqualTo(jobsBefore);
        assertThat(scalarInt("SELECT count(*) FROM pipeline_runs")).isEqualTo(runsBefore);
        assertThat(scalarInt("SELECT count(*) FROM templates")).isEqualTo(templatesBefore);
    }

    private static void insertStorage(
            Connection c, UUID id, String provider, String name, String json) throws Exception {
        insert(c, """
                INSERT INTO storage_nodes(
                    id, provider_type, name, base_path, connection_config,
                    is_readonly, is_maintaining, auto_switch_threshold, created_at)
                VALUES (?, ?, ?, '/', CAST(? AS jsonb), false, false, 5368709120, CURRENT_TIMESTAMP)
                """, id, provider, name, json);
    }

    private static void insert(Connection c, String sql, Object... args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                Object value = args[i];
                if (value instanceof UUID uuid) ps.setObject(i + 1, uuid);
                else ps.setString(i + 1, String.valueOf(value));
            }
            ps.executeUpdate();
        }
    }

    private static Map<String, Object> json(String sql, UUID id) throws Exception {
        try (Connection c = DriverManager.getConnection(databaseUrl(), ADMIN_USER, ADMIN_PASSWORD);
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, id);
            ResultSet rs = ps.executeQuery();
            assertThat(rs.next()).isTrue();
            return MAPPER.readValue(rs.getString(1), new TypeReference<>() {});
        }
    }

    private static int scalarInt(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(databaseUrl(), ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private static String envOr(String key, String fallback) {
        String value = System.getenv(key);
        return value != null && !value.isBlank() ? value : fallback;
    }

    private static String databaseUrl() {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME);
    }

    private static void createDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + databaseName);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 SEC-02 V8 一次性测试数据库", e);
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
