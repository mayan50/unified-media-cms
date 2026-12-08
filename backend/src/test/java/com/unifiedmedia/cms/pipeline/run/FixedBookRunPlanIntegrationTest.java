package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Immutable fixed-workflow plans: real persistence, dispatch, drift and recovery. */
@SpringBootTest
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=FixedBookRunPlanIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class FixedBookRunPlanIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "fixed_plan_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-plan-it-");
            plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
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
        registry.add("cms.plugin.dir",()->plugins.toString());
        registry.add("cms.content.root",()->fixtureRoot.resolve("content").toString());
        registry.add("cms.resources.temporary-root",()->fixtureRoot.resolve("resources").toString());
        registry.add("cms.organizer.automation-enabled",()->"false");
        registry.add("cms.conversions.refresh.enabled",()->"false");
        registry.add("cms.covers.refresh.enabled",()->"false");
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunService runService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository nodeLogs;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.plugin.Pf4jPluginManager pluginManager;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.unifiedmedia.cms.controller.MetadataDecisionController metadataDecisions;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository metaDecisionRepository;

    static UUID localNodeId;

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach void seed() {
        if(localNodeId==null)localNodeId=storageNodeRepository.saveAndFlush(StorageNode.builder()
                .name("固定方案验证").providerType("LOCAL").isReadonly(false).connectionConfig("{}").build()).getId();
    }
    private com.unifiedmedia.cms.entity.PipelineJob fixedJob() throws Exception {
        var file=mediaDir.toRealPath().resolve(UUID.randomUUID()+".txt");
        Files.writeString(file,"第一章\n冻结方案 "+file.getFileName());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var result=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,file.getParent().toString()),
                Map.of(),Map.of(),List.of(file.toString())));
        return jobRepository.findById(result.id()).orElseThrow();
    }
    private void assertSuccess(UUID runId) {
        assertThat(runRepository.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runId)).singleElement().satisfies(task->{
            assertThat(task.getStatus()).isEqualTo("SUCCESS");
            assertThat(task.getContentVersionId()).isNotNull();
            assertThat(task.getOrganizationOutcome()).isNotNull();
            assertThat(nodeLogs.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
        });
    }
    private void corruptCurrentRequest(UUID jobId) {
        var job=jobRepository.findById(jobId).orElseThrow();
        job.setBookRequest(Map.of("broken",true));jobRepository.saveAndFlush(job);
    }

    @Test void historicalGraphCannotCreateExecutableRun() {
        var job=jobRepository.saveAndFlush(com.unifiedmedia.cms.entity.PipelineJob.builder()
                .name("只读旧图").status("PENDING").graphDefinition(Map.of("nodes",List.of(),"edges",List.of()))
                .inputStorageNodeId(localNodeId).inputPathText(mediaDir.toString()).build());
        assertThatThrownBy(()->jobService.startRun(job.getId())).isInstanceOf(RuntimeException.class);
        assertThat(runRepository.countByJobId(job.getId())).isZero();
    }

    @Test void fixedPlanCapturesDirectPluginVersionsWithoutGraph() throws Exception {
        var run=jobService.startRun(fixedJob().getId());
        var stored=runRepository.findById(run.getId()).orElseThrow();
        assertThat(stored.getCompiledPlanSnapshot()).isNull();
        assertThat(stored.getGraphDefinitionSnapshot()).isNull();
        var plan=json.convertValue(stored.getBookPlan(),com.unifiedmedia.cms.product.BookRunConfiguration.Plan.class);
        assertThat(plan.content()).isNotEmpty();
        assertThat(plan.content()).allSatisfy(content->{
            var information=content.information().plugins();
            assertThat(information.readerPlugin()).isNotBlank();
            assertThat(information.readerVersion()).isNotBlank();
            assertThat(information.identityPlugin()).isNotBlank();
            assertThat(information.chapterPlugin()).isNotBlank();
        });
    }

    @Test void executionIgnoresLaterJobRequestChanges() throws Exception {
        var job=fixedJob();var run=jobService.startRun(job.getId());
        var frozen=run.getBookPlan();corruptCurrentRequest(job.getId());
        jobService.executeRun(run.getId());assertSuccess(run.getId());
        assertThat(runRepository.findById(run.getId()).orElseThrow().getBookPlan()).isEqualTo(frozen);
    }

    private void driftReader(boolean remove) {
        org.mockito.Mockito.doAnswer(invocation->{
            var original=(com.unifiedmedia.cms.organizer.spi.BookReaderCatalog)invocation.callRealMethod();
            if(remove)return new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(List.of());
            var entries=original.formats().stream().map(original::require).distinct().map(entry->
                    new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog.Entry(entry.pluginId(),"changed-version",entry.reader())).toList();
            return new com.unifiedmedia.cms.organizer.spi.BookReaderCatalog(entries);
        }).when(pluginManager).captureBookReaders();
    }
    private void assertFailedWithoutPublication(UUID runId) {
        var saved=runRepository.findById(runId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runId)).allSatisfy(task->{
            assertThat(task.getStatus()).isEqualTo("FAILED");
            assertThat(task.getContentVersionId()).isNull();
            assertThat(nodeLogs.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
        });
    }

    @Test void changedReaderVersionFailsBeforePublishing() throws Exception {
        var run=jobService.startRun(fixedJob().getId());driftReader(false);
        jobService.executeRun(run.getId());assertFailedWithoutPublication(run.getId());
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(1);
    }
    @Test void removedReaderFailsBeforePublishing() throws Exception {
        var run=jobService.startRun(fixedJob().getId());driftReader(true);
        jobService.executeRun(run.getId());assertFailedWithoutPublication(run.getId());
    }
    @Test void restoringPluginAllowsOnlyFailedTaskToRetryUsingFrozenPlan() throws Exception {
        var job=fixedJob();var run=jobService.startRun(job.getId());driftReader(false);
        jobService.executeRun(run.getId());assertFailedWithoutPublication(run.getId());
        var task=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        org.mockito.Mockito.doCallRealMethod().when(pluginManager).captureBookReaders();
        corruptCurrentRequest(job.getId());
        var activated=jobService.activateRunForRetry(task.getId());
        jobService.retryTask(task.getId(),activated.getId());
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline) {
            if(runRepository.findById(run.getId()).orElseThrow().getStatus()==PipelineRunStatus.SUCCESS)break;
            Thread.sleep(100);
        }
        assertSuccess(run.getId());
        assertThat(runRepository.countByJobId(job.getId())).isEqualTo(1);
    }
    @Test void corruptFrozenPlanFailsClosed() throws Exception {
        var run=jobService.startRun(fixedJob().getId());
        run.setBookPlan(Map.of("broken",true));runRepository.saveAndFlush(run);
        jobService.executeRun(run.getId());assertFailedWithoutPublication(run.getId());
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).isEmpty();
    }
    @Test void onlyOneActiveRunPerJob() throws Exception {
        var job=fixedJob();jobService.startRun(job.getId());
        assertThatThrownBy(()->jobService.startRun(job.getId())).isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
        assertThat(runRepository.countByJobId(job.getId())).isEqualTo(1);
    }
}
