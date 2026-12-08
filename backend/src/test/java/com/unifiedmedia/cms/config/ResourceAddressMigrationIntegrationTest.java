package com.unifiedmedia.cms.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V9→V10 proof in an owned, disposable PostgreSQL database. No user files or databases. */
class ResourceAddressMigrationIntegrationTest {
    private static final String ADMIN = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB = "resource_address_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final String URL = ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB;
    private static final UUID JOB = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final UUID OLD_TASK = UUID.randomUUID();
    private static JdbcTemplate jdbc;
    private static Thread hook;

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    @BeforeAll
    static void setup() throws Exception {
        try (Connection c = DriverManager.getConnection(ADMIN, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + DB);
        }
        hook = new Thread(ResourceAddressMigrationIntegrationTest::drop);
        Runtime.getRuntime().addShutdownHook(hook);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(URL, USER, PASSWORD));
        try {
            flyway("9").migrate();
            jdbc.update("INSERT INTO pipeline_jobs(id,status,graph_definition,input_path) VALUES(?,'STOPPED','{}','/old')", JOB);
            insertRun(RUN);
            insertTask(OLD_TASK, RUN, "/old/book.txt");
            jdbc.update("""
                    INSERT INTO pipeline_task_node_logs
                      (id, task_id, node_name, status, trigger_type, task_attempt_no, node_attempt_no,
                       execution_try_no, execution_try_limit)
                    VALUES (?,?,'fixture','FAILED','INITIAL',1,1,1,3)
                    """, UUID.randomUUID(), OLD_TASK);
            flyway("10").migrate();
        } catch (Exception e) {
            drop();
            throw e;
        }
    }

    private static Flyway flyway(String target) {
        return Flyway.configure().dataSource(URL, USER, PASSWORD).locations("classpath:db/migration")
                .target(target).cleanDisabled(true).load();
    }

    @AfterAll
    static void cleanup() {
        drop();
        if (hook != null) Runtime.getRuntime().removeShutdownHook(hook);
    }

    private static void drop() {
        try (Connection c = DriverManager.getConnection(ADMIN, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception e) {
            throw new IllegalStateException("Test database cleanup failed", e);
        }
    }

    private static void insertRun(UUID run) {
        jdbc.update("""
                INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot)
                VALUES (?,?,'SUCCESS','MANUAL','{}','{}')
                """, run, JOB);
    }

    private static void insertTask(UUID id, UUID run, String path) {
        jdbc.update("INSERT INTO pipeline_tasks(id,job_id,run_id,status,file_path) VALUES(?,?,?,'SUCCESS',?)",
                id, JOB, run, path);
    }

    @Test
    void upgradePreservesExistingHistoryAndIsIdempotent() {
        assertThat(jdbc.queryForObject("SELECT file_path FROM pipeline_tasks WHERE id=?", String.class, OLD_TASK))
                .isEqualTo("/old/book.txt");
        assertThat(jdbc.queryForObject("SELECT execution_try_limit FROM pipeline_task_node_logs WHERE task_id=?",
                Integer.class, OLD_TASK)).isEqualTo(3);
        assertThat(flyway("10").migrate().migrationsExecuted).isZero();
    }

    @Test
    void allResourceAddressColumnsAreTextAndRetainLongUnicodeValues() {
        String path = "/" + "书籍目录/".repeat(1800) + "book.txt";
        assertThat(path.length()).isGreaterThan(8192);
        UUID job = UUID.randomUUID(), run = UUID.randomUUID(), task = UUID.randomUUID();
        UUID node = UUID.randomUUID(), asset = UUID.randomUUID(), file = UUID.randomUUID();
        UUID attachment = UUID.randomUUID(), route = UUID.randomUUID(), trash = UUID.randomUUID();
        jdbc.update("INSERT INTO pipeline_jobs(id,status,graph_definition,input_path) VALUES(?,'STOPPED','{}',?)", job, path);
        jdbc.update("""
                INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot,input_path_snapshot)
                VALUES (?,?,'SUCCESS','MANUAL','{}','{}',?)
                """, run, job, path);
        jdbc.update("INSERT INTO pipeline_tasks(id,job_id,run_id,status,file_path) VALUES(?,?,?,'SUCCESS',?)", task, job, run, path);
        jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'fixture','LOCAL','{}')", node);
        jdbc.update("INSERT INTO assets(id,media_type,title,cover_url) VALUES(?,'BOOK','fixture',?)", asset, path);
        jdbc.update("""
                INSERT INTO asset_files(id,asset_id,storage_node_id,remote_path,file_name,media_category,media_format,mime_type,media_details)
                VALUES(?,?,?,?,'book.txt','BOOK','TXT','text/plain','{}')
                """, file, asset, node, path);
        jdbc.update("""
                INSERT INTO asset_attachments(id,asset_id,storage_node_id,relative_path,file_name,attachment_role,is_primary)
                VALUES(?,?,?,?,'cover.png','COVER',true)
                """, attachment, asset, node, path);
        jdbc.update("""
                INSERT INTO storage_routings(id,primary_node_id,media_category,attachment_role,path_template,priority,output_directory)
                VALUES(?,?,'ALL','ALL','{{material.fileName}}',0,?)
                """, route, node, path);
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,status,source) VALUES(?,?,?,'PENDING','PIPELINE')",
                trash, node, path);
        record AddressColumn(String table, String column, UUID id) {}
        for (AddressColumn c : new AddressColumn[]{
                new AddressColumn("pipeline_jobs", "input_path", job),
                new AddressColumn("pipeline_runs", "input_path_snapshot", run),
                new AddressColumn("pipeline_tasks", "file_path", task),
                new AddressColumn("asset_files", "remote_path", file),
                new AddressColumn("asset_attachments", "relative_path", attachment),
                new AddressColumn("storage_routings", "output_directory", route),
                new AddressColumn("trash_files", "file_path", trash),
                new AddressColumn("assets", "cover_url", asset)}) {
            assertThat(jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema='public' AND table_name=? AND column_name=?",
                    String.class, c.table(), c.column())).isEqualTo("text");
            assertThat(jdbc.queryForObject("SELECT " + c.column() + " FROM " + c.table() + " WHERE id=?", String.class, c.id()))
                    .isEqualTo(path);
        }
    }

    @Test
    void longPathUniquenessUsesTheFullAddressAndIsScopedToRun() {
        String prefix = "/" + "directory/".repeat(1200);
        String first = prefix + "first.txt";
        UUID firstId = UUID.randomUUID();
        insertTask(firstId, RUN, first);
        insertTask(UUID.randomUUID(), RUN, prefix + "second.txt");
        assertThatThrownBy(() -> insertTask(UUID.randomUUID(), RUN, first))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        UUID otherRun = UUID.randomUUID();
        insertRun(otherRun);
        insertTask(UUID.randomUUID(), otherRun, first);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE file_path=?", Integer.class, first)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT file_path FROM pipeline_tasks WHERE id=?", String.class, firstId)).isEqualTo(first);
    }
}
