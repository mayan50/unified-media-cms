package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.DriverManager;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V10→V11 in a disposable owned database; preserves legacy evidence without trusting it. */
class FullContentIdentityMigrationTest {
    @Test
    void preservesOldRowsAndAcceptsFullSha256() throws Exception {
        String admin = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
        String user = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
        String password = env("IT_ADMIN_PASSWORD", "");
        String database = "content_identity_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String url = admin.substring(0, admin.lastIndexOf('/') + 1) + database;
        try (var connection = DriverManager.getConnection(admin, user, password); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        Thread hook = new Thread(() -> drop(admin, user, password, database));
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            Flyway.configure().dataSource(url, user, password).locations("classpath:db/migration")
                    .target("10").cleanDisabled(true).load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
            UUID node = UUID.randomUUID(), asset = UUID.randomUUID(), file = UUID.randomUUID();
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')", node);
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'fixture','BOOK')", asset);
            jdbc.update("""
                    INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,media_category,media_format,mime_type,media_details,content_hash)
                    VALUES(?,?,?,'/fixture.txt','fixture.txt','BOOK','TXT','text/plain','{}',?)
                    """, file, asset, node, "a".repeat(32));
            Flyway latest = Flyway.configure().dataSource(url, user, password).locations("classpath:db/migration")
                    .target("11").cleanDisabled(true).load();
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT content_hash FROM asset_files WHERE id=?", String.class, file))
                    .isEqualTo("a".repeat(32));
            jdbc.update("UPDATE asset_files SET content_hash=? WHERE id=?", "b".repeat(64), file);
            assertThat(jdbc.queryForObject("SELECT content_hash FROM asset_files WHERE id=?", String.class, file))
                    .isEqualTo("b".repeat(64));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM assets", Integer.class)).isEqualTo(1);
            assertThat(latest.migrate().migrationsExecuted).isZero();
        } finally {
            drop(admin, user, password, database);
            Runtime.getRuntime().removeShutdownHook(hook);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void drop(String admin, String user, String password, String database) {
        try (var connection = DriverManager.getConnection(admin, user, password); var statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        } catch (Exception failure) {
            throw new IllegalStateException("Owned test database cleanup failed", failure);
        }
    }
}
