package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * GRAPH-01B.1：V6 旧数据回滚迁移测试（真实 PostgreSQL，自建一次性随机库并清理）。
 * <p>
 * 场景：先执行 V1–V5（旧 schema 形态），再种入旧 Graph V1 数据
 * （templates.graph_payload / pipeline_jobs.execution_graph / pipeline_runs.execution_graph_snapshot），
 * 然后执行 V6 —— 必须以固定安全消息失败、事务回滚、旧数据原样保留。
 * 与 DatabaseMigrationIntegrationTest 的"非空 schema 拒绝 baseline"是不同场景，不互相冒充。
 */
class Graph01bV6MigrationRollbackIntegrationTest {

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "g1bv6_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    static {
        createDatabase(DB_NAME);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
    }

    @AfterAll
    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    @Test
    @DisplayName("V6 遇旧 V1 工作流数据：固定安全消息失败、回滚、旧数据原样保留")
    void v6RollsBackAndPreservesLegacyData() throws Exception {
        // 1. 迁移到 V5（V6 之前）：V1–V5 均无旧数据检查，应全部成功
        Flyway flywayToV5 = Flyway.configure()
                .dataSource(databaseUrl(DB_NAME), ADMIN_USER, ADMIN_PASSWORD)
                .locations("classpath:db/migration")
                .target("5")
                .cleanDisabled(true)
                .load();
        flywayToV5.migrate();

        // 2. 种入旧 Graph V1 数据（V6 应拒绝）
        try (Connection c = connection(); Statement st = c.createStatement()) {
            UUID templateId = UUID.randomUUID();
            st.execute("""
                    INSERT INTO templates (id, name, graph_payload, is_default)
                    VALUES ('%s', 'legacy-tpl', '{"nodes": [], "edges": []}', false)
                    """.formatted(templateId));
            UUID jobId = UUID.randomUUID();
            st.execute("""
                    INSERT INTO pipeline_jobs (id, name, status, execution_graph, input_path, trigger_mode)
                    VALUES ('%s', 'legacy-job', 'PENDING', '{"nodes": [], "edges": []}', '/legacy', 'MANUAL')
                    """.formatted(jobId));
            UUID runId = UUID.randomUUID();
            st.execute("""
                    INSERT INTO pipeline_runs (id, job_id, status, trigger_type, execution_graph_snapshot)
                    VALUES ('%s', '%s', 'FAILED', 'MANUAL', '{"nodes": [], "edges": []}')
                    """.formatted(runId, jobId));
        }

        // 3. 执行 V6 → 必须失败，消息固定且不含数据内容
        Flyway flywayToV6 = Flyway.configure()
                .dataSource(databaseUrl(DB_NAME), ADMIN_USER, ADMIN_PASSWORD)
                .locations("classpath:db/migration")
                .cleanDisabled(true)
                .load();
        assertThatThrownBy(flywayToV6::migrate)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("GRAPH-01B");

        // 4. V6 未记录为成功；旧数据原样保留（旧列名/旧行都在）
        try (Connection c = connection()) {
            assertThat(count(c, "SELECT count(*) FROM flyway_schema_history WHERE version = '6' AND success = true"))
                    .as("V6 不得记录为成功").isZero();

            assertThat(count(c, "SELECT count(*) FROM templates WHERE graph_payload IS NOT NULL AND name = 'legacy-tpl'"))
                    .as("templates 旧行保留（graph_payload 未改名）").isEqualTo(1);
            assertThat(count(c, "SELECT count(*) FROM pipeline_jobs WHERE execution_graph IS NOT NULL AND name = 'legacy-job'"))
                    .as("pipeline_jobs 旧行保留（execution_graph 未改名）").isEqualTo(1);
            assertThat(count(c, "SELECT count(*) FROM pipeline_runs WHERE execution_graph_snapshot IS NOT NULL"))
                    .as("pipeline_runs 旧行保留（execution_graph_snapshot 未改名）").isEqualTo(1);

            // 旧列仍在（V6 的 RENAME 已回滚）
            assertThat(columnExists(c, "templates", "graph_payload")).isTrue();
            assertThat(columnExists(c, "templates", "graph_definition")).isFalse();
            assertThat(columnExists(c, "pipeline_runs", "execution_graph_snapshot")).isTrue();
            assertThat(columnExists(c, "pipeline_runs", "compiled_plan_snapshot")).isFalse();
        }

        // 5. 清掉旧数据后重放：V6 应成功（失败可恢复，不是永久死锁）
        try (Connection c = connection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM pipeline_runs");
            st.execute("DELETE FROM pipeline_jobs");
            st.execute("DELETE FROM templates");
        }
        flywayToV6.migrate();
        try (Connection c = connection()) {
            assertThat(count(c, "SELECT count(*) FROM flyway_schema_history WHERE version = '6' AND success = true"))
                    .isEqualTo(1);
            assertThat(columnExists(c, "templates", "graph_definition")).isTrue();
            assertThat(columnExists(c, "pipeline_runs", "compiled_plan_snapshot")).isTrue();
        }
    }

    // ── helpers ──

    private static Connection connection() throws Exception {
        return DriverManager.getConnection(databaseUrl(DB_NAME), ADMIN_USER, ADMIN_PASSWORD);
    }

    private static int count(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static boolean columnExists(Connection c, String table, String column) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND table_name=? AND column_name=?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) > 0;
            }
        }
    }

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static String databaseUrl(String db) {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + db);
    }

    private static void createDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {
        }
    }
}
