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
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL, native directory events and two actual application lifecycles; no paid providers. */
class OrganizerAutomationLifecycleIntegrationTest {
    @TempDir Path root;
    Path plugins;
    final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    final String database="organizer_auto_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    ConfigurableApplicationContext start(){return new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
        "--spring.datasource.url="+admin.substring(0,admin.lastIndexOf('/')+1)+database,"--spring.datasource.username="+user,"--spring.datasource.password="+password,
        "--server.address=127.0.0.1","--server.port=0","--spring.config.import=","--cms.plugin.dir="+plugins,
        "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+root.resolve("secrets/master.key"),
        "--cms.content.root="+root.resolve("content"),"--cms.resources.temporary-root="+root.resolve("resources"),
        "--cms.metadata-cache.redis-host=","--cms.organizer.automation-enabled=false","--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false");}
    OrganizerDirectoryWatchService.Update update(UUID id,UUID node,Path dir,boolean enabled,OrganizerDirectoryWatchService.Mode mode,boolean include){
        return new OrganizerDirectoryWatchService.Update(id,node,dir.toString(),60,enabled,mode,"02:00","Asia/Shanghai","0 0 2 * * *",include);
    }
    void age(JdbcTemplate jdbc,UUID id){
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",id);
        jdbc.update("UPDATE organizer_directory_watches SET next_check_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",id);
    }
    void success(ConfigurableApplicationContext context,UUID id,int count){
        var watches=context.getBean(OrganizerDirectoryWatchService.class);var runs=context.getBean(PipelineRunRepository.class);
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(()->{
            assertThat(watches.history(id)).hasSize(count);
            assertThat(watches.history(id)).allSatisfy(h->assertThat(runs.findById(h.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        });
    }
    @Test void firstScopeSchedulesManualAndOfflineCatchupRemainIndependent()throws Exception{
        plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+database);}
        try{
            Path ignored=Files.createDirectory(root.resolve("new-only")).toRealPath(),included=Files.createDirectory(root.resolve("include")).toRealPath(),scheduled=Files.createDirectory(root.resolve("scheduled")).toRealPath(),cronDir=Files.createDirectory(root.resolve("cron")).toRealPath();
            for(Path dir:List.of(ignored,included,scheduled,cronDir))Files.writeString(dir.resolve("《已有作品》作者.txt"),"第一章\n用于隔离测试的完整正文。");
            UUID watchId,includedId,intervalId,cronId,nodeId;Instant nextInterval,nextCron;
            try(var context=start()){
                context.getBean(ProductService.class).saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
                nodeId=context.getBean(StorageNodeRepository.class).saveAndFlush(StorageNode.builder().name("隔离自动来源").providerType("LOCAL").connectionConfig("{}").autoSwitchThreshold(0L).build()).getId();
                var watches=context.getBean(OrganizerDirectoryWatchService.class);var jdbc=context.getBean(JdbcTemplate.class);
                watchId=watches.save(update(null,nodeId,ignored,true,OrganizerDirectoryWatchService.Mode.WATCH,false));
                includedId=watches.save(update(null,nodeId,included,true,OrganizerDirectoryWatchService.Mode.WATCH,true));
                intervalId=watches.save(update(null,nodeId,scheduled,true,OrganizerDirectoryWatchService.Mode.INTERVAL,false));
                cronId=watches.save(update(null,nodeId,cronDir,true,OrganizerDirectoryWatchService.Mode.CRON,false));
                assertThat(jdbc.queryForObject("SELECT state FROM organizer_directory_observations WHERE watch_id=?",String.class,watchId)).isEqualTo("BASELINE");
                assertThat(jdbc.queryForObject("SELECT state FROM organizer_directory_observations WHERE watch_id=?",String.class,includedId)).isEqualTo("WAITING");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id IN (?,?)",Integer.class,intervalId,cronId)).isZero();
                watches.tick();assertThat(watches.history(includedId)).isEmpty();
                age(jdbc,includedId);watches.tick();success(context,includedId,1);
                watches.save(update(includedId,nodeId,included,true,OrganizerDirectoryWatchService.Mode.WATCH,false));
                assertThat(watches.list().stream().filter(w->w.id().equals(includedId)).findFirst().orElseThrow().includeExisting()).isFalse();
                // Real native event, no explicit scan/check call needed to discover this file.
                Files.writeString(ignored.resolve("《在线新增》作者.txt"),"第一章\n事件通知应发现这一文件。");
                // macOS JDK WatchService polls internally (up to 10s), rather than emitting immediately.
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(()->{watches.tick();assertThat(watches.list().stream().filter(w->w.id().equals(watchId)).findFirst().orElseThrow().waiting()).isEqualTo(1);});
                age(jdbc,watchId);watches.tick();success(context,watchId,1);
                // Vanished waiting inputs must not leave a permanently inflated pending count.
                Path transientFile=ignored.resolve("《临时写入》作者.txt");Files.writeString(transientFile,"第一章\n临时内容");watches.scanOnce(watchId);Files.delete(transientFile);watches.scanOnce(watchId);
                assertThat(watches.list().stream().filter(w->w.id().equals(watchId)).findFirst().orElseThrow().waiting()).isZero();
                nextInterval=watches.list().stream().filter(w->w.id().equals(intervalId)).findFirst().orElseThrow().nextScanAt();
                assertThat(context.getBean(OrganizerManualExecutionService.class).request(intervalId)).isEqualTo(1);
                jdbc.update("UPDATE organizer_manual_inputs SET observed_at=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=?",intervalId);
                jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",intervalId);
                context.getBean(OrganizerManualExecutionService.class).tick();success(context,intervalId,1);
                assertThat(watches.list().stream().filter(w->w.id().equals(intervalId)).findFirst().orElseThrow().nextScanAt()).isEqualTo(nextInterval);
                // First due scheduled scan includes existing files, but still waits for stability.
                jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",cronId);watches.tick();
                assertThat(watches.history(cronId)).isEmpty();assertThat(jdbc.queryForObject("SELECT state FROM organizer_directory_observations WHERE watch_id=?",String.class,cronId)).isEqualTo("WAITING");
                nextCron=watches.list().stream().filter(w->w.id().equals(cronId)).findFirst().orElseThrow().nextScanAt();
                // Simulate an overdue interval and pending scheduled continuation before shutdown.
                jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=CURRENT_TIMESTAMP-INTERVAL '1 hour' WHERE id=?",intervalId);
                age(jdbc,cronId);
                // Completion with reminders remains completed, not another pending/failed file.
                jdbc.update("UPDATE pipeline_tasks SET status='WARN' WHERE run_id=?",watches.history(watchId).get(0).runId());
                var withReminder=watches.list().stream().filter(w->w.id().equals(watchId)).findFirst().orElseThrow();
                assertThat(withReminder.completed()).isEqualTo(1);assertThat(withReminder.attention()).isZero();assertThat(withReminder.processing()).isZero();
                jdbc.update("UPDATE pipeline_runs SET status='FAILED' WHERE id=?",watches.history(watchId).get(0).runId());
                jdbc.update("UPDATE pipeline_tasks SET status='FAILED' WHERE run_id=?",watches.history(watchId).get(0).runId());
                assertThat(watches.list().stream().filter(w->w.id().equals(watchId)).findFirst().orElseThrow().attention()).isEqualTo(1);
            }
            Files.writeString(ignored.resolve("《停机期间新增》作者.txt"),"第一章\n停机期间新增也必须发现。");
            try(var context=start()){
                var watches=context.getBean(OrganizerDirectoryWatchService.class);var jdbc=context.getBean(JdbcTemplate.class);
                var interval=watches.list().stream().filter(w->w.id().equals(intervalId)).findFirst().orElseThrow();
                assertThat(interval.nextScanAt()).isAfter(Instant.now());assertThat(interval.nextCheckAt()).isNull();
                var cron=watches.list().stream().filter(w->w.id().equals(cronId)).findFirst().orElseThrow();
                assertThat(cron.nextScanAt()).isEqualTo(nextCron);assertThat(cron.nextCheckAt()).isNull();
                watches.tick();assertThat(watches.history(cronId)).isEmpty();assertThat(watches.history(intervalId)).hasSize(1);
                var watch=watches.list().stream().filter(w->w.id().equals(watchId)).findFirst().orElseThrow();
                assertThat(watch.watching()).isTrue();assertThat(watch.waiting()).isEqualTo(1);assertThat(watch.attention()).isEqualTo(1);assertThat(watches.history(watchId)).hasSize(1);
                age(jdbc,watchId);watches.tick();
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(()->assertThat(watches.history(watchId).stream().filter(h->h.status().equals("SUCCESS")).count()).isEqualTo(1));
                assertThat(watches.history(watchId)).hasSize(2);assertThat(watches.history(includedId)).hasSize(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='BASELINE'",Integer.class,watchId)).isEqualTo(1);
                assertThat(Files.readString(ignored.resolve("《已有作品》作者.txt"))).contains("完整正文");
                Path bulk=Files.createDirectory(root.resolve("bulk")).toRealPath();
                for(int i=0;i<55;i++)Files.writeString(bulk.resolve("《同批作品"+i+"》作者.txt"),"第一章\n同一次目录整理的第"+i+"个文件。");
                UUID bulkRule=watches.save(update(null,nodeId,bulk,true,OrganizerDirectoryWatchService.Mode.WATCH,true));
                age(jdbc,bulkRule);watches.scanOnce(bulkRule);
                assertThat(watches.history(bulkRule)).hasSize(1);
                assertThat(watches.history(bulkRule).get(0).fileCount()).isEqualTo(55);
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(90)).until(()->context.getBean(PipelineRunRepository.class).findById(watches.history(bulkRule).get(0).runId()).orElseThrow().getStatus()==PipelineRunStatus.SUCCESS);
                Path changed=Files.createDirectory(root.resolve("changed-directory")).toRealPath();
                Files.writeString(changed.resolve("《变更目录作品》作者.txt"),"第一章\n编辑目录不删除历史。");
                watches.save(update(bulkRule,nodeId,changed,true,OrganizerDirectoryWatchService.Mode.WATCH,true));
                assertThat(watches.history(bulkRule)).hasSize(1);
                age(jdbc,bulkRule);watches.scanOnce(bulkRule);success(context,bulkRule,2);
                assertThat(watches.history(bulkRule).stream().mapToLong(OrganizerDirectoryWatchService.History::fileCount).sum()).isEqualTo(56);

                // E01（2026-12-01 用户确认）：自动整理规则显式指定目标资源库 → 复制归档入目标库正式目录并保留原目录文件
                Path inboxForLib=Files.createDirectory(root.resolve("inbox-for-lib")).toRealPath();
                Path formalLibRoot=Files.createDirectory(root.resolve("formal-target-lib")).toRealPath();
                var targetLib=context.getBean(com.unifiedmedia.cms.repository.MediaLibraryRepository.class).saveAndFlush(
                        com.unifiedmedia.cms.entity.MediaLibrary.builder().name("自动归档目标库")
                                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                                .localMetadataRoot(root.resolve("meta-auto-lib").toString()).build());
                context.getBean(com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository.class).saveAndFlush(
                        com.unifiedmedia.cms.entity.MediaLibraryDirectory.builder().libraryId(targetLib.getId())
                                .storageNodeId(nodeId).rootPath(formalLibRoot.toString()).role("MEDIA_FORMAL").displayName("自动正式位").build());
                Path inboxBook=inboxForLib.resolve("《自动入库验证》作者甲.txt");
                String inboxContent="书名：自动入库验证\n作者：作者甲\n第一章 开始\n自动规则复制到目标资源库的正文。";
                Files.writeString(inboxBook,inboxContent);
                UUID libRule=watches.save(new OrganizerDirectoryWatchService.Update(
                        null,nodeId,inboxForLib.toString(),5,true,OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai","0 */5 * * * *",true,targetLib.getId()));
                assertThat(watches.list().stream().filter(w->w.id().equals(libRule)).findFirst().orElseThrow().targetLibraryId()).isEqualTo(targetLib.getId());
                age(jdbc,libRule);watches.scanOnce(libRule);success(context,libRule,1);
                UUID libRunId=watches.history(libRule).get(0).runId();
                assertThat(context.getBean(PipelineRunRepository.class).findById(libRunId).orElseThrow().getSourceFileActionSnapshot()).isEqualTo("COPY");
                assertThat(Files.readString(inboxBook)).as("复制归档必须保留收件箱原件").isEqualTo(inboxContent);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,targetLib.getId())).isEqualTo(1L);
                try(var walked=Files.walk(formalLibRoot)){
                    assertThat(walked.filter(Files::isRegularFile).anyMatch(p->p.getFileName().toString().endsWith(".txt"))).isTrue();
                }

            }
        }finally{try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE "+database+" WITH (FORCE)");}}
    }
}
