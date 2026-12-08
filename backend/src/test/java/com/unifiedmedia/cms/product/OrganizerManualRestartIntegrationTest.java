package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Two actual application lifecycles, an owned PG database and current plugins. */
class OrganizerManualRestartIntegrationTest {
    @TempDir Path root;
    Path plugins;
    final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    final String database="organizer_restart_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
            "--spring.datasource.url="+admin.substring(0,admin.lastIndexOf('/')+1)+database,
            "--spring.datasource.username="+user,"--spring.datasource.password="+password,
            "--server.address=127.0.0.1","--server.port=0","--spring.config.import=",
            "--cms.plugin.dir="+plugins,
            "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+root.resolve("secrets/master.key"),
            "--cms.content.root="+root.resolve("content"),"--cms.resources.temporary-root="+root.resolve("resources"),
            "--cms.metadata-cache.redis-host=","--cms.organizer.automation-enabled=false",
            "--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false");
    }
    @Test void pausedPendingSnapshotSurvivesRestartAndDoesNotAcquireLateFiles()throws Exception {
        plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
        try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("CREATE DATABASE "+database);}
        try {
            Path directory=Files.createDirectory(root.resolve("input")).toRealPath();
            Files.writeString(directory.resolve("《重启手动》作者.txt"),"第一章\n重启后保留的正文。");
            UUID id;Map<String,Object> schedule;
            try(var context=start()){
                var products=context.getBean(ProductService.class);
                products.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
                var node=context.getBean(StorageNodeRepository.class).saveAndFlush(StorageNode.builder().name("隔离手动来源").providerType("LOCAL").connectionConfig("{}").autoSwitchThreshold(0L).build());
                id=context.getBean(OrganizerDirectoryWatchService.class).save(new OrganizerDirectoryWatchService.Update(null,node.getId(),directory.toString(),60,false));
                schedule=context.getBean(JdbcTemplate.class).queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id);
                assertThat(context.getBean(OrganizerManualExecutionService.class).request(id)).isEqualTo(1);
            }
            Files.writeString(directory.resolve("《重启期间新增》作者.txt"),"第一章\n不能混入已保存的范围。");
            try(var context=start()){
                var jdbc=context.getBean(JdbcTemplate.class);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_manual_inputs WHERE watch_id=?",Integer.class,id)).isEqualTo(1);
                // Control due time only, independent of sleeps; browser test proves real 10s wait.
                jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",id);
                jdbc.update("UPDATE organizer_manual_inputs SET observed_at=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=?",id);
                context.getBean(OrganizerManualExecutionService.class).tick();
                var watches=context.getBean(OrganizerDirectoryWatchService.class);
                assertThat(watches.history(id)).hasSize(1);
                UUID run=watches.history(id).get(0).runId();
                var runs=context.getBean(PipelineRunRepository.class);
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
                assertThat(jdbc.queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id)).isEqualTo(schedule);
                assertThat(context.getBean(PipelineTaskRepository.class).findByRunIdOrderByCreatedAtAsc(run)).singleElement().satisfies(task->assertThat(task.getFilePath()).contains("重启手动").doesNotContain("期间新增"));
            }
        } finally {
            try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("DROP DATABASE "+database+" WITH (FORCE)");}
        }
    }
}
