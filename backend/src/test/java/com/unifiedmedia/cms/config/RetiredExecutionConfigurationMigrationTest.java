package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.security.validation.RetiredExecutionConfigurationGuard;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** Real V71 -> V72 upgrade. Only the uniquely created test database is removed. */
class RetiredExecutionConfigurationMigrationTest {
    static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    static final String USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    static final String PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    @Test void retiresUnknownPluginPlansWithoutTouchingCredentialsBusinessDataOrFixedPlans() throws Exception {
        String database="retired_config_it_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        String url=ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+database;
        try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) { s.execute("CREATE DATABASE "+database); }
        try {
            Flyway.configure().dataSource(url,USER,PASSWORD).target("71").cleanDisabled(true).load().migrate();
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url,USER,PASSWORD));
            UUID secret=UUID.randomUUID(),job=UUID.randomUUID(),run=UUID.randomUUID(),task=UUID.randomUUID();
            jdbc.update("INSERT INTO managed_secrets(id,key_version,row_version,algorithm,ciphertext,nonce,created_at) VALUES(?,1,0,'fixture',decode('1234','hex'),decode('5678','hex'),now())",secret);
            String reference="{\"cookie\":{\"$secretRef\":\"managed:"+secret+"\"}}";
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,'plugin.node.fixture.secrets',?::jsonb)",UUID.randomUUID(),reference);
            String graph="{\"schemaVersion\":2,\"nodes\":[{\"id\":\"old\",\"typeId\":\"FileSourceNode\",\"config\":{\"sourcePath\":\"/fixture\"}}],\"edges\":[]}";
            jdbc.update("INSERT INTO templates(id,name,graph_definition) VALUES(?,'old',?::jsonb)",UUID.randomUUID(),graph);
            jdbc.update("INSERT INTO pipeline_jobs(id,name,status,graph_definition) VALUES(?,'old','SUCCESS',?::jsonb)",job,graph);
            jdbc.update("INSERT INTO pipeline_runs(id,job_id,status,trigger_type,graph_definition_snapshot,compiled_plan_snapshot) VALUES(?,?,'SUCCESS','MANUAL',?::jsonb,?::jsonb)",run,job,graph,graph);
            jdbc.update("INSERT INTO pipeline_tasks(id,job_id,run_id,file_path,status) VALUES(?,?,?,'/fixture.txt','SUCCESS')",task,job,run);
            jdbc.update("INSERT INTO pipeline_task_node_logs(id,task_id,run_id,node_name,status,trigger_type,task_attempt_no,node_attempt_no,log_output) VALUES(?,?,?,'OldReader','SUCCESS','INITIAL',1,1,'historical result')",UUID.randomUUID(),task,run);
            UUID fixedJob=UUID.randomUUID();
            jdbc.update("INSERT INTO pipeline_jobs(id,name,status,book_request) VALUES(?,'fixed','SUCCESS','{\"marker\":\"fixed request\"}')",fixedJob);
            jdbc.update("INSERT INTO pipeline_runs(id,job_id,status,trigger_type,book_plan,compiled_plan_snapshot) VALUES(?,?,'SUCCESS','MANUAL','{\"marker\":\"fixed plan\"}',NULL)",UUID.randomUUID(),fixedJob);
            jdbc.update("INSERT INTO assets(id,title,media_type) VALUES(?,'保留的作品','BOOK')",UUID.randomUUID());
            jdbc.update("INSERT INTO storage_nodes(id,name,provider_type,connection_config) VALUES(?,'保留的存储','LOCAL','{}')",UUID.randomUUID());
            var preserved=new LinkedHashMap<String,List<String>>();
            for(String table:List.of("app_settings","managed_secrets","assets","storage_nodes","pipeline_tasks","pipeline_task_node_logs"))
                preserved.put(table,jdbc.queryForList("SELECT row_to_json(t)::text FROM "+table+" t ORDER BY id",String.class));
            var fixedBefore=jdbc.queryForList("SELECT book_plan::text FROM pipeline_runs WHERE book_plan IS NOT NULL",String.class);
            var migration=Flyway.configure().dataSource(url,USER,PASSWORD).target("72").cleanDisabled(true).load();
            assertThat(migration.migrate().migrationsExecuted).isEqualTo(1);
            assertDoesNotThrow(()->new RetiredExecutionConfigurationGuard(jdbc).run(null));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_jobs",Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_runs",Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForList("SELECT book_plan::text FROM pipeline_runs WHERE book_plan IS NOT NULL",String.class)).isEqualTo(fixedBefore);
            for(var entry:preserved.entrySet())
                assertThat(jdbc.queryForList("SELECT row_to_json(t)::text FROM "+entry.getKey()+" t ORDER BY id",String.class))
                        .as("unchanged %s",entry.getKey()).isEqualTo(entry.getValue());
            assertThat(migration.migrate().migrationsExecuted).isZero();
        } finally {
            try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) { s.execute("DROP DATABASE "+database+" WITH (FORCE)"); }
        }
    }
}
