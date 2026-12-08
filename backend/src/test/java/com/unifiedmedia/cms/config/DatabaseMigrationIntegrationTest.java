package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DB-01 PostgreSQL integration proof: Flyway owns schema creation, Hibernate validates it, repeated
 * migration is a no-op, and a pre-Flyway non-empty schema is rejected instead of silently baselined.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=DatabaseMigrationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class DatabaseMigrationIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { cleanup(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = randomDbName("db01_it_");

    static {
        createDatabase(DB_NAME);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> databaseUrl(DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
    }

    @Autowired Flyway flyway;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ApplicationContext applicationContext;

    static void cleanup() {
        dropDatabase(DB_NAME);
    }

    @Test
    @DisplayName("V1 在空库执行且 Hibernate validate 后完整上下文可启动")
    void cleanDatabaseMigratesBeforeJpaValidation() {
        Integer successfulV1 = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM flyway_schema_history
                WHERE version = '1' AND success = true
                """, Integer.class);
        Integer domainTables = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_name IN ('assets', 'pipeline_runs', 'pipeline_tasks',
                                     'pipeline_task_node_logs', 'pipeline_asset_decisions',
                                     'managed_secrets')
                """, Integer.class);

        assertThat(successfulV1).isEqualTo(1);
        assertThat(domainTables).isEqualTo(6);
        assertThat(applicationContext.containsBean("entityManagerFactory")).isTrue();
        assertThat(applicationContext.containsBeanDefinition("pipelineRunSchemaBootstrapper")).isFalse();
    }

    @Test
    @DisplayName("重复 migrate 为零变更且关键约束由 V1 创建")
    void repeatedMigrationIsNoOpAndConstraintsExist() {
        assertThat(flyway.migrate().migrationsExecuted).isZero();

        Integer activeIndex = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE schemaname='public' AND indexname='ux_pipeline_runs_active'",
                Integer.class);
        Integer taskRunForeignKey = jdbcTemplate.queryForObject("""
                SELECT count(*)
                FROM information_schema.table_constraints
                WHERE table_schema='public' AND table_name='pipeline_tasks'
                  AND constraint_type='FOREIGN KEY' AND constraint_name='fk_task_run'
                """, Integer.class);
        assertThat(activeIndex).isEqualTo(1);
        assertThat(taskRunForeignKey).isEqualTo(1);
    }

    @Test
    @DisplayName("非空旧 schema 不会被自动冒充为 V1")
    void nonEmptyLegacySchemaFailsClosed() throws Exception {
        String legacyDb = randomDbName("db01_legacy_");
        createDatabase(legacyDb);
        try {
            try (Connection connection = DriverManager.getConnection(databaseUrl(legacyDb), ADMIN_USER, ADMIN_PASSWORD);
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE legacy_marker(id integer primary key)");
            }
            Flyway legacyFlyway = Flyway.configure()
                    .dataSource(databaseUrl(legacyDb), ADMIN_USER, ADMIN_PASSWORD)
                    .locations("classpath:db/migration")
                    .baselineOnMigrate(false)
                    .cleanDisabled(true)
                    .load();

            assertThatThrownBy(legacyFlyway::migrate)
                    .isInstanceOf(FlywayException.class)
                    .hasMessageContaining("non-empty schema");
        } finally {
            dropDatabase(legacyDb);
        }
    }

    @Test void executionIdentityMigrationPreservesCompletedResultsAndSeparatesOperations()throws Exception{
        String database=randomDbName("extension_migration_");createDatabase(database);
        try{
            Flyway.configure().dataSource(databaseUrl(database),ADMIN_USER,ADMIN_PASSWORD).locations("classpath:db/migration").target("55").cleanDisabled(true).load().migrate();
            var sql=new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(databaseUrl(database),ADMIN_USER,ADMIN_PASSWORD));
            UUID job=UUID.randomUUID(),run=UUID.randomUUID(),task=UUID.randomUUID();
            sql.update("INSERT INTO pipeline_jobs(id,status,graph_definition) VALUES (?,'SUCCESS','{}'::jsonb)",job);
            sql.update("INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot) VALUES (?,?,'SUCCESS','MANUAL','{}'::jsonb,'{}'::jsonb)",run,job);
            sql.update("INSERT INTO pipeline_tasks(id,job_id,run_id,status) VALUES (?,?,?,'SUCCESS')",task,job,run);
            sql.update("INSERT INTO pipeline_ai_metadata(task_id,consumer,input_hash,request_fingerprint,state,result) VALUES (?,'book-content-analysis',?,?,'COMPLETED','{\"fields\":{}}'::jsonb)",task,"a".repeat(64),"b".repeat(64));
            assertThat(Flyway.configure().dataSource(databaseUrl(database),ADMIN_USER,ADMIN_PASSWORD).locations("classpath:db/migration").target("56").cleanDisabled(true).load().migrate().migrationsExecuted).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT execution_key FROM pipeline_ai_metadata WHERE task_id=?",String.class,task)).isEqualTo("book-content-analysis");
            assertThat(sql.queryForObject("SELECT state FROM pipeline_ai_metadata WHERE task_id=?",String.class,task)).isEqualTo("COMPLETED");
            assertThat(sql.queryForObject("SELECT result->'fields' FROM pipeline_ai_metadata WHERE task_id=?",String.class,task)).isEqualTo("{}");
            sql.update("INSERT INTO pipeline_ai_metadata(task_id,consumer,input_hash,request_fingerprint,execution_key,state) VALUES (?,'book-content-analysis',?,?,'another-operation','IN_FLIGHT')",task,"a".repeat(64),"c".repeat(64));
            assertThat(sql.queryForObject("SELECT count(*) FROM pipeline_ai_metadata WHERE task_id=?",Integer.class,task)).isEqualTo(2);
        }finally{dropDatabase(database);}
    }
    private static String envOr(String key, String fallback) {
        String value = System.getenv(key);
        return value != null && !value.isBlank() ? value : fallback;
    }

    private static String randomDbName(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static String databaseUrl(String databaseName) {
        return ADMIN_URL.replaceAll("/[^/]*$", "/" + databaseName);
    }

    private static void createDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + databaseName);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 DB-01 一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String databaseName) {
        try (Connection connection = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + databaseName + " WITH (FORCE)");
        } catch (Exception ignored) {
            // JVM shutdown hook best effort; test assertions expose primary failures.
        }
    }
}
