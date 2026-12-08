package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Fresh Flyway database + actual Spring/JPA/HTTP; no organizer execution or external providers. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PipelineTaskWarningIntegrationTest {
    @TempDir static Path root;
    final String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
    final String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
    final String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
    final String database="warnings_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
    ConfigurableApplicationContext context;
    ConfigurableApplicationContext start(){return new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
        "--spring.datasource.url="+admin.substring(0,admin.lastIndexOf('/')+1)+database,"--spring.datasource.username="+user,"--spring.datasource.password="+password,
        "--server.address=127.0.0.1","--server.port=0","--spring.config.import=","--cms.plugin.dir="+root.resolve("plugins"),
        "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+root.resolve("secrets/master.key"),
        "--cms.content.root="+root.resolve("content"),"--cms.resources.temporary-root="+root.resolve("resources"),
        "--cms.metadata-cache.redis-host=","--cms.organizer.automation-enabled=false","--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false");}
    @BeforeAll void before()throws Exception{
        Files.createDirectory(root.resolve("plugins"));
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+database);}
        context=start();
    }
    @AfterAll void after()throws Exception{
        if(context!=null)context.close();
        try(var c=DriverManager.getConnection(admin,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");}
    }
    JdbcTemplate jdbc(){return context.getBean(JdbcTemplate.class);}
    PipelineTaskWarningService warnings(){return context.getBean(PipelineTaskWarningService.class);}
    PipelineTaskService queries(){return context.getBean(PipelineTaskService.class);}
    record Fixture(UUID job,UUID run,List<PipelineTask> tasks){}
    Fixture fixture(String...statuses){
        var job=context.getBean(PipelineJobRepository.class).saveAndFlush(PipelineJob.builder().name("警告闭环隔离验收").build());
        var run=context.getBean(PipelineRunRepository.class).saveAndFlush(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.PENDING_ARBITRATION).build());
        var tasks=new ArrayList<PipelineTask>();
        for(int i=0;i<statuses.length;i++)tasks.add(context.getBean(PipelineTaskRepository.class).saveAndFlush(PipelineTask.builder().jobId(job.getId()).runId(run.getId()).filePath("/fixture/书籍"+i+".txt").status(statuses[i]).organizationOutcome(Map.of("information",Map.of("assistance","CONFLICT"))).build()));
        return new Fixture(job.getId(),run.getId(),tasks);
    }
    PipelineTaskWarningService.Item item(PipelineTask task){var read=queries().getTask(task.getId()).orElseThrow();return new PipelineTaskWarningService.Item(task.getId(),read.getWarning().fingerprint());}

    @Test void recordsReturnStorageTypeAndPreserveTheExactSourcePath() throws Exception {
        var run = fixture("SUCCESS").run();
        var node = context.getBean(StorageNodeRepository.class).saveAndFlush(StorageNode.builder()
                .name("记录来源样本").providerType("LOCAL").connectionConfig("{}").build());
        jdbc().update("UPDATE pipeline_runs SET input_storage_node_id_snapshot=?, input_path_snapshot=? WHERE id=?",
                node.getId(), "/3570926491166312014", run);
        var port = ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) context)
                .getWebServer().getPort();
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://127.0.0.1:" + port + "/api/processing-records?q=3570926491166312014")).GET().build();
        var response = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var record = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body()).path("items").get(0);
        assertThat(record.path("inputPath").asText()).isEqualTo("/3570926491166312014");
        assertThat(record.path("storageName").asText()).isEqualTo("记录来源样本");
        assertThat(record.path("storageProviderType").asText()).isEqualTo("LOCAL");
    }
    @Test void confirmationPersistsWithoutChangingExecutionAndNewAttemptWarnsAgain(){
        var f=fixture("WARN","SUCCESS","PENDING_ARBITRATION","FAILED");var task=f.tasks().get(0);var old=item(task);
        var before=jdbc().queryForMap("SELECT status,updated_at,organization_outcome FROM pipeline_tasks WHERE id=?",task.getId());
        assertThat(warnings().acknowledgeTasks(List.of(old)).acknowledged()).isEqualTo(1);
        assertThat(warnings().acknowledgeTasks(List.of(old)).acknowledged()).isZero();
        assertThat(jdbc().queryForMap("SELECT status,updated_at,organization_outcome FROM pipeline_tasks WHERE id=?",task.getId())).isEqualTo(before);
        assertThat(queries().getTask(task.getId()).orElseThrow().getWarning().acknowledgedAt()).isNotNull();
        assertThat(queries().getRunTasksPaged(f.run(),1,50,null,"SUCCESS").get("total")).isEqualTo(2L);
        assertThat(queries().getRunTasksPaged(f.run(),1,50,null,"WARN").get("total")).isEqualTo(0L);
        jdbc().update("UPDATE pipeline_tasks SET current_attempt_no=current_attempt_no+1 WHERE id=?",task.getId());
        assertThat(queries().getTask(task.getId()).orElseThrow().getWarning().acknowledgedAt()).isNull();
        assertThatThrownBy(()->warnings().acknowledgeTasks(List.of(old))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(queries().getRunTasksPaged(f.run(),1,50,null,"WARN").get("total")).isEqualTo(1L);
        assertThat(warnings().snapshot(f.run()).count()).isEqualTo(1);
        assertThat(jdbc().queryForObject("SELECT task_attempt_no FROM pipeline_task_warning_acknowledgements WHERE task_id=?",Integer.class,task.getId())).isEqualTo(1);
        assertThat(jdbc().queryForObject("SELECT outcome->'information'->>'assistance' FROM pipeline_task_warning_acknowledgements WHERE task_id=?",String.class,task.getId())).isEqualTo("CONFLICT");
    }

    @Test void queuedCredentialsAgreeAcrossTaskRowsFiltersAndRunCounts() {
        var fixture = fixture("PENDING_ARBITRATION", "PENDING_ARBITRATION", "PENDING_ARBITRATION", "FAILED", "RUNNING");
        var queuedDecision = fixture.tasks().get(0);
        var laterWait = fixture.tasks().get(1);
        var queuedRetry = fixture.tasks().get(3);
        for (var task : List.of(queuedDecision, laterWait)) {
            task.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "SOURCE")));
            assertThat(ResumeCredential.grant(task)).isTrue();
        }
        laterWait.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));
        assertThat(ResumeCredential.grantRetry(queuedRetry)).isTrue();
        context.getBean(PipelineTaskRepository.class).saveAllAndFlush(fixture.tasks());

        var counts = context.getBean(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class)
                .getRun(fixture.run()).taskCounts();
        assertThat(counts).containsExactlyInAnyOrderEntriesOf(
                Map.of("QUEUED_RESUME", 2L, "PENDING_ARBITRATION", 2L, "RUNNING", 1L));
        var records = (List<?>) context.getBean(ProcessingRecordsService.class)
                .list(null, "警告闭环隔离验收", 1, 100).get("items");
        assertThat(records.stream().map(ProcessingRecordsService.Record.class::cast)
                .filter(record -> record.id().equals(fixture.run())).findFirst().orElseThrow().counts())
                .containsExactlyInAnyOrderEntriesOf(counts);
        assertThat(queries().getRunTasksPaged(fixture.run(), 1, 1, null, "QUEUED_RESUME").get("total")).isEqualTo(2L);
        assertThat(queries().getRunTasksPaged(fixture.run(), 1, 50, null, "PENDING_ARBITRATION").get("total")).isEqualTo(2L);
        assertThat(queries().getRunTasksPaged(fixture.run(), 1, 50, null, "FAILED").get("total")).isEqualTo(0L);
        assertThat(RunResumeHandover.awaitsResume(queries().getTask(queuedDecision.getId()).orElseThrow())).isTrue();
        assertThat(RunResumeHandover.awaitsResume(queries().getTask(laterWait.getId()).orElseThrow())).isFalse();
    }
    @Test void selectedBatchIsAtomicAndChangedOutcomesCannotBeDismissed(){
        var f=fixture("WARN","WARN","FAILED");var one=item(f.tasks().get(0));var two=item(f.tasks().get(1));
        jdbc().update("UPDATE pipeline_tasks SET organization_outcome='{}'::jsonb WHERE id=?",two.taskId());
        assertThatThrownBy(()->warnings().acknowledgeTasks(List.of(one,two))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(queries().getTask(one.taskId()).orElseThrow().getWarning().acknowledgedAt()).isNull();
        assertThat(warnings().acknowledgeTasks(List.of(one,item(f.tasks().get(1)))).acknowledged()).isEqualTo(2);
        var outstanding=(List<?>)queries().getAllTasksPaged(1,500,"/fixture/","WARN").get("items");
        assertThat(outstanding).allSatisfy(value->assertThat(((Map<?,?>)value).get("id")).isNotIn(one.taskId(),two.taskId()));
        var successful=(List<?>)queries().getAllTasksPaged(1,500,"/fixture/","SUCCESS").get("items");
        assertThat(successful.stream().map(value->String.valueOf(((Map<?,?>)value).get("id"))).toList()).contains(one.taskId().toString(),two.taskId().toString());
        assertThatThrownBy(()->warnings().acknowledgeTasks(List.of(new PipelineTaskWarningService.Item(f.tasks().get(2).getId(),one.fingerprint())))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(()->warnings().acknowledgeTasks(List.of(one,one))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test void wholeRunCoversPaginationButNeverAnotherRunAndStaleSnapshotFails(){
        String[] statuses=new String[55];Arrays.fill(statuses,"WARN");var f=fixture(statuses);var other=fixture("WARN");
        var snapshot=warnings().snapshot(f.run());assertThat(snapshot.count()).isEqualTo(55);
        warnings().acknowledgeTasks(List.of(item(f.tasks().get(0))));
        assertThatThrownBy(()->warnings().acknowledgeRun(f.run(),snapshot.token())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(warnings().snapshot(f.run()).count()).isEqualTo(54);
        assertThat(warnings().acknowledgeRun(f.run(),warnings().snapshot(f.run()).token()).acknowledged()).isEqualTo(54);
        assertThat(warnings().snapshot(other.run()).count()).isEqualTo(1);
        assertThat(warnings().snapshot(f.run()).count()).isZero();
    }
    @Test void simultaneousConfirmationIsIdempotentAndSurvivesApplicationRestart()throws Exception{
        var f=fixture("WARN");var selected=item(f.tasks().get(0));
        jdbc().update("UPDATE pipeline_runs SET status='WARN' WHERE id=?",f.run());
        assertThat(context.getBean(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class).getRun(f.run()).displayStatus()).isEqualTo("WARN");
        var executor=Executors.newFixedThreadPool(2);
        try{
            var gate=new CountDownLatch(1);
            Callable<Long> work=()->{gate.await();return warnings().acknowledgeTasks(List.of(selected)).acknowledged();};
            var first=executor.submit(work);var second=executor.submit(work);gate.countDown();
            assertThat(first.get(10,TimeUnit.SECONDS)+second.get(10,TimeUnit.SECONDS)).isEqualTo(1);
        }finally{executor.shutdownNow();}
        context.close();context=start();
        assertThat(queries().getTask(selected.taskId()).orElseThrow().getWarning().acknowledgedAt()).isNotNull();
        assertThat(queries().getTask(selected.taskId()).orElseThrow().getStatus()).isEqualTo("WARN");
        var run=context.getBean(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class).getRun(f.run());
        assertThat(run.status()).isEqualTo("WARN");assertThat(run.displayStatus()).isEqualTo("SUCCESS");
        var records=(List<?>)context.getBean(ProcessingRecordsService.class).list("SUCCESS",null,1,100).get("items");
        assertThat(records.stream().filter(value->((ProcessingRecordsService.Record)value).id().equals(f.run())).toList()).singleElement().satisfies(value->assertThat(((ProcessingRecordsService.Record)value).displayStatus()).isEqualTo("SUCCESS"));
        var unhandled=(List<?>)context.getBean(ProcessingRecordsService.class).list("WARN",null,1,100).get("items");
        assertThat(unhandled).allSatisfy(value->assertThat(((ProcessingRecordsService.Record)value).id()).isNotEqualTo(f.run()));
    }
    @Test void httpContractRejectsInvalidAndStaleRequestsAndReturnsPersistedConfirmation()throws Exception{
        var f=fixture("WARN","FAILED");var selected=item(f.tasks().get(0));
        int port=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)context).getWebServer().getPort();
        var client=java.net.http.HttpClient.newHttpClient();
        String base="http://127.0.0.1:"+port+"/api/pipeline";
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        java.util.function.Function<String,java.net.http.HttpResponse<String>> post=body->{try{return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+"/warnings/acknowledge")).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),java.net.http.HttpResponse.BodyHandlers.ofString());}catch(Exception e){throw new RuntimeException(e);}};
        assertThat(post.apply("{\"items\":[]}").statusCode()).isEqualTo(400);
        assertThat(post.apply(mapper.writeValueAsString(Map.of("items",List.of(new PipelineTaskWarningService.Item(selected.taskId(),"0".repeat(32)))))).statusCode()).isEqualTo(409);
        assertThat(queries().getTask(selected.taskId()).orElseThrow().getWarning().acknowledgedAt()).isNull();
        assertThat(post.apply(mapper.writeValueAsString(Map.of("items",List.of(selected)))).statusCode()).isEqualTo(200);
        var read=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+"/tasks/"+selected.taskId())).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(read.statusCode()).isEqualTo(200);var data=mapper.readTree(read.body());
        assertThat(data.path("status").asText()).isEqualTo("WARN");assertThat(data.path("warning").path("acknowledgedAt").isTextual()).isTrue();
        var missing=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base+"/runs/"+UUID.randomUUID()+"/warnings")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(missing.statusCode()).isEqualTo(404);
    }
    @Test void displayedOutcomeAndConfirmationTokenShareAReadSnapshot()throws Exception{
        var f=fixture("WARN");var id=f.tasks().get(0).getId();var original=item(f.tasks().get(0));
        var transaction=new org.springframework.transaction.support.TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        transaction.setReadOnly(true);transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.executeWithoutResult(status->{
            assertThat(queries().getTask(id).orElseThrow().getWarning().fingerprint()).isEqualTo(original.fingerprint());
            var executor=Executors.newSingleThreadExecutor();
            try{executor.submit(()->jdbc().update("UPDATE pipeline_tasks SET current_attempt_no=current_attempt_no+1 WHERE id=?",id)).get(10,TimeUnit.SECONDS);}
            catch(Exception e){throw new IllegalStateException(e);}finally{executor.shutdownNow();}
            assertThat(queries().getTask(id).orElseThrow().getWarning().fingerprint()).isEqualTo(original.fingerprint());
        });
        assertThat(queries().getTask(id).orElseThrow().getWarning().fingerprint()).isNotEqualTo(original.fingerprint());
        assertThatThrownBy(()->warnings().acknowledgeTasks(List.of(original))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_WARNINGS_AUTO_BROWSER",matches="1")
    void actualBrowserAcknowledgesSingleAndBatchWithoutChangingSuccessCountOrPendingDecision()throws Exception{
        var f=fixture("WARN","WARN","PENDING_ARBITRATION","SUCCESS");
        int port=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)context).getWebServer().getPort();
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.warning-real.config.ts")
                .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-warning-closure-final-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+port);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+port);
        command.environment().put("CMS_WARNING_JOB",f.job().toString());command.environment().put("CMS_WARNING_RUN",f.run().toString());
        var browser=command.start();
        try{assertThat(browser.waitFor(60,TimeUnit.SECONDS)).isTrue();assertThat(browser.exitValue()).as("see /tmp/cms-warning-closure-final-browser.log").isZero();}
        finally{if(browser.isAlive()){browser.descendants().forEach(ProcessHandle::destroyForcibly);browser.destroyForcibly();}}
        assertThat(warnings().snapshot(f.run()).count()).isZero();
        assertThat(jdbc().queryForObject("SELECT count(*) FROM pipeline_task_warning_acknowledgements WHERE task_id IN (SELECT id FROM pipeline_tasks WHERE run_id=?)",Long.class,f.run())).isEqualTo(2);
        assertThat(queries().getTask(f.tasks().get(2).getId()).orElseThrow().getStatus()).isEqualTo("PENDING_ARBITRATION");
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_WARNINGS_BROWSER",matches="1")
    void interactiveWarningBrowser()throws Exception{
        var f=fixture("WARN","WARN","PENDING_ARBITRATION","SUCCESS");
        int port=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)context).getWebServer().getPort();
        System.out.println("WARNING_BROWSER_READY backend="+port+" job="+f.job()+" run="+f.run()+" finish="+root.resolve("browser-finished"));
        org.awaitility.Awaitility.await().atMost(Duration.ofMinutes(15)).pollInterval(Duration.ofMillis(250)).until(()->Files.exists(root.resolve("browser-finished")));
        assertThat(warnings().snapshot(f.run()).count()).isZero();
        assertThat(jdbc().queryForObject("SELECT count(*) FROM pipeline_task_warning_acknowledgements WHERE task_id IN (SELECT id FROM pipeline_tasks WHERE run_id=?)",Long.class,f.run())).isEqualTo(2);
        assertThat(queries().getTask(f.tasks().get(2).getId()).orElseThrow().getStatus()).isEqualTo("PENDING_ARBITRATION");
    }
}
