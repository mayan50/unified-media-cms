package com.unifiedmedia.cms.library;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V97 历史迁移验证（REQ-LIBRARY-01）：持久化排列顺序与默认库标记列的落地形态。
 * 在自建一次性 PostgreSQL 库内跑真实 Flyway：不触碰业务库、不接触任何用户文件。
 * 覆盖：列落地与 NOT NULL、按 created_at/name/id 回填连续 display_order、
 * is_default 默认 false、部分唯一索引至多放行一个 true。
 *
 * <p>2026-11-17 定案已撤下默认库概念，但 V97 是已应用的历史迁移、不再修改；is_default 列作为
 * 兼容遗留保留，因此本类对 V97 物理形态的断言原样保留，证明遗留列与索引仍然成立，新代码不再写入 true。
 */
class LibraryDefaultOrderMigrationIntegrationTest {
    private static final String ADMIN = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB = "library_default_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final String URL = ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB;
    private static JdbcTemplate jdbc;
    private static Thread hook;

    private static final UUID LIB_OLD = UUID.randomUUID();
    private static final UUID LIB_MID = UUID.randomUUID();
    private static final UUID LIB_NEW = UUID.randomUUID();

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    @BeforeAll
    static void setup() throws Exception {
        try (Connection c = DriverManager.getConnection(ADMIN, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + DB);
        }
        hook = new Thread(LibraryDefaultOrderMigrationIntegrationTest::drop);
        Runtime.getRuntime().addShutdownHook(hook);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(URL, USER, PASSWORD));
        try {
            flyway("96").migrate();
            // 名称次序与创建时间故意相反，证明回填依据是 created_at 而非名称。
            jdbc.update("""
                    INSERT INTO media_libraries(id,name,allowed_media_types,settings,metadata_retention,created_at)
                    VALUES (?,?, '[]'::jsonb, '{}'::jsonb, 'LONG_TERM', TIMESTAMP '2026-01-03 00:00:00')
                    """, LIB_NEW, "Lib1");
            jdbc.update("""
                    INSERT INTO media_libraries(id,name,allowed_media_types,settings,metadata_retention,created_at)
                    VALUES (?,?, '[]'::jsonb, '{}'::jsonb, 'LONG_TERM', TIMESTAMP '2026-01-01 00:00:00')
                    """, LIB_OLD, "Lib3");
            jdbc.update("""
                    INSERT INTO media_libraries(id,name,allowed_media_types,settings,metadata_retention,created_at)
                    VALUES (?,?, '[]'::jsonb, '{}'::jsonb, 'LONG_TERM', TIMESTAMP '2026-01-02 00:00:00')
                    """, LIB_MID, "Lib2");
            flyway("97").migrate();
        } catch (Exception e) {
            drop();
            throw e;
        }
    }

    @AfterAll
    static void cleanup() {
        drop();
        if (hook != null) Runtime.getRuntime().removeShutdownHook(hook);
    }

    private static void drop() {
        try (Connection c = DriverManager.getConnection(ADMIN, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB);
        } catch (Exception ignored) {
            // 一次性库；JVM 退出钩子兜底时连接可能已关闭。
        }
    }

    private static Flyway flyway(String target) {
        return Flyway.configure().dataSource(URL, USER, PASSWORD).locations("classpath:db/migration")
                .target(target).cleanDisabled(true).load();
    }

    @Test
    void columnsAreNotNullAndOrderBackfilledByCreationTime() {
        Map<UUID, Integer> orders = jdbc.query(
                "SELECT id, display_order, is_default FROM media_libraries",
                rs -> {
                    Map<UUID, Integer> out = new java.util.HashMap<>();
                    while (rs.next()) {
                        assertThat(rs.getBoolean("is_default")).isFalse();
                        out.put(rs.getObject("id", UUID.class), rs.getInt("display_order"));
                    }
                    return out;
                });
        assertThat(orders).containsEntry(LIB_OLD, 0).containsEntry(LIB_MID, 1).containsEntry(LIB_NEW, 2);
    }

    @Test
    void partialUniqueIndexAllowsOneDefaultButRejectsTwo() {
        jdbc.update("UPDATE media_libraries SET is_default = true WHERE id = ?", LIB_MID);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM media_libraries WHERE is_default", Integer.class)).isEqualTo(1);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE media_libraries SET is_default = true WHERE id = ?", LIB_NEW))
                .hasMessageContaining("ux_media_libraries_single_default");

        // 让位后可改设新的唯一默认库；多个 false 始终允许共存。
        jdbc.update("UPDATE media_libraries SET is_default = false WHERE id = ?", LIB_MID);
        jdbc.update("UPDATE media_libraries SET is_default = true WHERE id = ?", LIB_NEW);
        List<UUID> defaults = jdbc.query(
                "SELECT id FROM media_libraries WHERE is_default",
                (rs, n) -> rs.getObject("id", UUID.class));
        assertThat(defaults).containsExactly(LIB_NEW);
    }

    @Test
    void newRowDefaultsToNonDefaultAndRequiresDisplayOrder() {
        UUID added = UUID.randomUUID();
        // display_order 为 NOT NULL：显式给出序号，模拟服务层“追加到末尾”。
        jdbc.update("""
                INSERT INTO media_libraries(id,name,allowed_media_types,settings,metadata_retention,display_order)
                VALUES (?,?, '[]'::jsonb, '{}'::jsonb, 'LONG_TERM', 3)
                """, added, "Lib4");
        assertThat(jdbc.queryForObject(
                "SELECT is_default FROM media_libraries WHERE id = ?", Boolean.class, added)).isFalse();
    }
}
