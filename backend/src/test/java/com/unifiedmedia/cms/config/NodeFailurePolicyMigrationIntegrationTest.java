package com.unifiedmedia.cms.config;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PLUGIN-03A 真实 PostgreSQL 迁移与约束验证 —
 * V1→V2 迁移、新列类型/NOT NULL/DEFAULT/CHECK 约束、Hibernate validate、
 * Attempt 历史行（每次尝试独立行，FAILED 历史不被覆盖）与字段值正确性。
 * 一次性随机库（plugin03a_migration_it_），AfterAll + shutdown hook 只删除自己创建的库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=NodeFailurePolicyMigrationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class NodeFailurePolicyMigrationIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { cleanup(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03a_migration_it_"
            + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
    }

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskRepository taskRepository;

    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @Test
    @DisplayName("V1→V2 迁移成功且 Hibernate validate 通过（上下文完整启动）")
    void v2MigratesAndHibernateValidates() {
        Integer v2 = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM flyway_schema_history
                WHERE version = '2' AND success = true
                """, Integer.class);
        assertThat(v2).isEqualTo(1);
        assertThat(applicationContext.containsBean("entityManagerFactory")).isTrue();
    }

    @Test
    @DisplayName("新列类型 / NOT NULL / DEFAULT 正确")
    void newColumnsHaveCorrectTypesAndDefaults() {
        List<Map<String, Object>> cols = jdbcTemplate.queryForList("""
                SELECT column_name, data_type, character_maximum_length, is_nullable, column_default
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'pipeline_task_node_logs'
                  AND column_name IN ('failure_mode', 'execution_try_no', 'execution_try_limit')
                """);
        assertThat(cols).hasSize(3);
        Map<String, Map<String, Object>> byName = new java.util.LinkedHashMap<>();
        for (Map<String, Object> c : cols) {
            byName.put(String.valueOf(c.get("column_name")), c);
        }
        Map<String, Object> fm = byName.get("failure_mode");
        assertThat(fm.get("data_type")).isEqualTo("character varying");
        assertThat(fm.get("character_maximum_length")).isEqualTo(20);
        assertThat(fm.get("is_nullable")).isEqualTo("NO");
        assertThat(String.valueOf(fm.get("column_default"))).contains("REQUIRED");

        for (String name : List.of("execution_try_no", "execution_try_limit")) {
            Map<String, Object> c = byName.get(name);
            assertThat(c.get("data_type")).isEqualTo("integer");
            assertThat(c.get("is_nullable")).isEqualTo("NO");
            assertThat(String.valueOf(c.get("column_default"))).contains("1");
        }
    }

    @Test
    @DisplayName("CHECK 保留正数及交叉约束，不再限制配置次数为三次")
    void checkConstraintsEnforced() {
        // 约束存在
        Integer checks = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.table_constraints
                WHERE table_schema='public' AND table_name='pipeline_task_node_logs'
                  AND constraint_type='CHECK'
                  AND constraint_name LIKE 'pipeline_task_node_logs_%'
                """, Integer.class);
        assertThat(checks).isGreaterThanOrEqualTo(3);

        // 插入合法行成功
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO pipeline_task_node_logs
                  (id, task_id, node_id, node_name, status, trigger_type,
                   task_attempt_no, node_attempt_no, failure_mode, execution_try_no, execution_try_limit)
                VALUES (?, ?, ?, ?, 'FAILED', 'INITIAL', 1, 1, 'BEST_EFFORT', 2, 3)
                """, id, UUID.randomUUID(), "n1", "X");
        int bad = 0;
        try {
            jdbcTemplate.update("""
                    INSERT INTO pipeline_task_node_logs
                      (id, task_id, node_id, node_name, status, trigger_type, task_attempt_no, node_attempt_no, failure_mode)
                    VALUES (?, ?, ?, ?, 'FAILED', 'INITIAL', 1, 1, 'WHATEVER')
                    """, UUID.randomUUID(), UUID.randomUUID(), "n1", "X");
        } catch (Exception e) {
            bad++;
        }
        assertThat(bad).isEqualTo(1); // 非法 failure_mode 被数据库拒绝

        for (int limit : new int[]{4, 7}) {
            jdbcTemplate.update("""
                    INSERT INTO pipeline_task_node_logs
                      (id, task_id, node_id, node_name, status, trigger_type, task_attempt_no, node_attempt_no, execution_try_limit)
                    VALUES (?, ?, ?, ?, 'FAILED', 'INITIAL', 1, 1, ?)
                    """, UUID.randomUUID(), UUID.randomUUID(), "n1", "X", limit);
        }

        // PLUGIN-03A.1 六：交叉约束 —— tryNo=0、limit=0、tryNo>limit 均被数据库拒绝
        record BadRow(String desc, int tryNo, int limit) {}
        for (BadRow bad2 : List.of(new BadRow("execution_try_no=0", 0, 1),
                new BadRow("execution_try_limit=0", 1, 0),
                new BadRow("execution_try_no>limit", 3, 2))) {
            try {
                jdbcTemplate.update("""
                        INSERT INTO pipeline_task_node_logs
                          (id, task_id, node_id, node_name, status, trigger_type,
                           task_attempt_no, node_attempt_no, failure_mode, execution_try_no, execution_try_limit)
                        VALUES (?, ?, ?, ?, 'FAILED', 'INITIAL', 1, 1, 'REQUIRED', ?, ?)
                        """, UUID.randomUUID(), UUID.randomUUID(), "n1", "X",
                        bad2.tryNo(), bad2.limit());
                throw new AssertionError(bad2.desc() + " 必须被数据库拒绝");
            } catch (AssertionError e) {
                throw e;
            } catch (Exception expected) {
                // 数据库 CHECK 拒绝 —— 符合预期
            }
        }
    }

    @Test
    @DisplayName("Attempt 历史行：同 taskAttemptNo/nodeId 多行并存，FAILED 历史不被覆盖，字段值正确")
    void attemptHistoryRowsPreserved() {
        UUID taskId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        for (int tryNo = 1; tryNo <= 2; tryNo++) {
            jdbcTemplate.update("""
                    INSERT INTO pipeline_task_node_logs
                      (id, run_id, task_id, node_id, node_name, status, trigger_type,
                       task_attempt_no, node_attempt_no, sequence_no,
                       failure_mode, execution_try_no, execution_try_limit, error_message)
                    VALUES (?, ?, ?, ?, 'RetriedNode', ?, 'INITIAL', 1, ?, ?, 'REQUIRED', ?, 2, ?)
                    """, UUID.randomUUID(), runId, taskId, "n1",
                    tryNo == 1 ? "FAILED" : "SUCCESS", tryNo, tryNo, tryNo,
                    tryNo == 1 ? "第一次失败原因" : null);
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT status, execution_try_no, failure_mode, error_message
                FROM pipeline_task_node_logs
                WHERE task_id = ? AND node_name = 'RetriedNode'
                ORDER BY execution_try_no
                """, taskId);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("status")).isEqualTo("FAILED");
        assertThat(rows.get(0).get("error_message")).isEqualTo("第一次失败原因");
        assertThat(rows.get(1).get("status")).isEqualTo("SUCCESS");
        assertThat(rows.get(1).get("error_message")).isNull();
    }

    @Test
    void productionRepositoryFindsTheFullLongAddress() {
        UUID job = UUID.randomUUID(), run = UUID.randomUUID(), task = UUID.randomUUID();
        String path = "/" + "directory/".repeat(1200) + "book.txt";
        jdbcTemplate.update("INSERT INTO pipeline_jobs(id,status,graph_definition) VALUES(?,'STOPPED','{}')", job);
        jdbcTemplate.update("""
                INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot)
                VALUES(?,?,'SUCCESS','MANUAL','{}','{}')
                """, run, job);
        jdbcTemplate.update("INSERT INTO pipeline_tasks(id,job_id,run_id,status,file_path) VALUES(?,?,?,'SUCCESS',?)",
                task, job, run, path);
        var found = taskRepository.findByRunIdAndFilePath(run, path).orElseThrow();
        assertThat(found.getId()).isEqualTo(task);
        assertThat(found.getFilePath()).isEqualTo(path);
        assertThat(taskRepository.findByRunIdAndFilePath(run, path + "-other")).isEmpty();
    }
}
