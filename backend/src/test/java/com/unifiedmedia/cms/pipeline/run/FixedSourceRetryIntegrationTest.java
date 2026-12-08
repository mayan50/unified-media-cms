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
@org.springframework.test.context.TestExecutionListeners(listeners=FixedSourceRetryIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class FixedSourceRetryIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "source_retry_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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

    @Autowired com.unifiedmedia.cms.plugin.PluginRuntimeGate pluginRuntime;
    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunService runService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository nodeLogs;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.plugin.Pf4jPluginManager pluginManager;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.unifiedmedia.cms.service.AssetService assetService;
    @Autowired PipelineRunCancellationService cancellation;
    private final AtomicInteger calls=new AtomicInteger();
    private java.util.function.Function<com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input,com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result> behavior;
    private volatile UUID activeRun;
    private static final String SECRET="private-fixture-secret";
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
                .name("固定来源重试").providerType("LOCAL").isReadonly(false).connectionConfig("{}").build()).getId();
        var source=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin() {
            @Override public String sourceId(){return "retry-source";}
            @Override public Declaration declaration(){return new Declaration("FixtureRetry","测试重试",false,
                    new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),java.util.Set.of()),java.util.Set.of());}
            @Override public Result lookup(Input input){calls.incrementAndGet();return behavior.apply(input);}
        };
        org.mockito.Mockito.doReturn(Map.of("retry-source",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture-retry","1",source)))
                .when(pluginManager).captureBookMetadata();
        org.mockito.Mockito.doAnswer(invocation->{
            @SuppressWarnings("unchecked") var settings=new LinkedHashMap<String,com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability>(
                    (Map<String,com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability>)invocation.callRealMethod());
            settings.put("FixtureRetry",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability("fixture-retry","1",
                    new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("FixtureRetry",source.declaration().globalConfiguration())));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
    }
    private com.unifiedmedia.cms.entity.PipelineRun run(boolean proceed) throws Exception {
        var file=mediaDir.toRealPath().resolve(UUID.randomUUID()+".txt");
        Files.writeString(file,"第一章\n重试边界 "+file.getFileName());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",1,"exhausted",proceed?"continue":"stop"));
        var created=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,file.getParent().toString()),
                Map.of(),Map.of(),List.of(file.toString())));
        var job=jobRepository.findById(created.id()).orElseThrow();
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("sources",List.of("retry-source"));request.put("requiredFields",List.of());
        job.setBookRequest(request);jobRepository.saveAndFlush(job);
        var run=jobService.startRun(job.getId());activeRun=run.getId();
        jobService.executeRun(run.getId());
        return runRepository.findById(run.getId()).orElseThrow();
    }
    private static com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result found(String title) {
        return new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                Map.of("title",com.unifiedmedia.cms.pipeline.core.FieldValue.of(title,com.unifiedmedia.cms.pipeline.core.Confidence.HIGH)),
                null,true,List.of(),null);
    }
    private static com.unifiedmedia.cms.pipeline.spi.MetadataSourceException failure() {
        return new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT);
    }
    private PipelineTask task(com.unifiedmedia.cms.entity.PipelineRun run) throws Exception {
        var tasks=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(tasks).hasSize(1);
        var task=tasks.get(0);
        assertThat(task.getOrganizationOutcome()).isNotNull();
        assertThat(nodeLogs.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
        assertThat(json.writeValueAsString(task.getOrganizationOutcome())).doesNotContain(SECRET);
        assertThat(String.valueOf(task.getErrorMessage())).doesNotContain(SECRET);
        assertThat(String.valueOf(run.getErrorMessage())).doesNotContain(SECRET);
        assertThat(run.getExecutionOwner()).isNull();
        return task;
    }

    @Test void retryThenSuccessAdoptsOnlyCompletedResult() throws Exception {
        behavior=input->{if(calls.get()==1){found("未完成结果");throw failure();}return found("成功结果");};
        var run=run(true);var task=task(run);
        assertThat(calls.get()).isEqualTo(2);assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(assetService.getAssetDetail(task.getAssetId()).getEffectiveTitle()).isEqualTo("成功结果");
    }
    @Test void exhaustedOptionalSourceKeepsBodyButReportsWarning() throws Exception {
        behavior=input->{throw failure();};
        var run=run(true);var task=task(run);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(task.getStatus()).isEqualTo("WARN");
        assertThat(task.getContentVersionId()).isNotNull();
        assertThat(json.writeValueAsString(task.getOrganizationOutcome())).contains("\"status\":\"ERROR\"");
    }
    @Test void exhaustedRequiredSourceStopsBeforePublication() throws Exception {
        behavior=input->{throw failure();};
        var run=run(false);var task=task(run);
        assertThat(calls.get()).isEqualTo(2);assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(task.getContentVersionId()).isNull();
    }
    @Test void cancelledSourceNeverRetriesOrPublishes() throws Exception {
        behavior=input->{cancellation.cancel(activeRun,"测试取消");throw failure();};
        var run=run(true);var task=task(run);
        assertThat(calls.get()).isEqualTo(1);assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(task.getStatus()).isEqualTo("CANCELLED");assertThat(task.getContentVersionId()).isNull();
        assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void cancellationDuringRealPluginCallWinsOverReturnOrFailure(boolean failAfterRelease) throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        behavior=input->{
            entered.countDown();
            try {
                if(!release.await(20,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("插件等待释放超时");
            } catch(InterruptedException e) { Thread.currentThread().interrupt();throw new java.util.concurrent.CancellationException(); }
            if(failAfterRelease)throw failure();
            return found("取消后不得采用的资料");
        };
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->run(true));
        try {
            assertThat(entered.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var first=cancellation.cancel(activeRun,"执行中取消");
            assertThat(first.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            var repeated=cancellation.cancel(activeRun,"重复取消");
            assertThat(repeated.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            release.countDown();
            var completed=future.get(20,java.util.concurrent.TimeUnit.SECONDS);
            var task=task(completed);
            assertThat(completed.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(task.getStatus()).isEqualTo("CANCELLED");
            assertThat(task.getErrorMessage()).isNull();
            assertThat(task.getContentVersionId()).isNull();
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();executor.shutdownNow();
            assertThat(executor.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test void interruptedSourceNeverBecomesAnOptionalWarning() throws Exception {
        behavior=input->{throw new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INTERRUPTED);};
        var run=run(true);var task=task(run);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(task.getStatus()).isEqualTo("CANCELLED");assertThat(task.getContentVersionId()).isNull();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void cancellationDuringRetryOrResumePreservesPriorAttempt(boolean resume) throws Exception {
        behavior=input->{throw new IllegalStateException("首次插件执行失败");};
        var failed=run(false);var original=task(failed);
        assertThat(failed.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(original.getCurrentAttemptNo()).isEqualTo(1);
        var priorSnapshots=original.getResultSnapshots()==null?Map.of():Map.copyOf(original.getResultSnapshots());
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        behavior=input->{
            entered.countDown();
            try { if(!release.await(20,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("插件释放超时"); }
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.util.concurrent.CancellationException();}
            return found("取消后不得保存");
        };
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.Future<?> execution=null;
        try {
            if(resume) {
                var activated=jobService.continueLatestRun(failed.getJobId());
                execution=executor.submit(()->jobService.executeRun(activated.getId()));
            } else {
                var activated=jobService.activateRunForRetry(original.getId());
                jobService.retryTask(original.getId(),activated.getId());
            }
            assertThat(entered.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->pluginRuntime.reload(()->true)).isInstanceOf(com.unifiedmedia.cms.plugin.PluginOperationException.class);
            cancellation.cancel(failed.getId(),"恢复期间取消");release.countDown();
            if(execution!=null)execution.get(20,java.util.concurrent.TimeUnit.SECONDS);
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
            while(System.nanoTime()<deadline){
                var current=runRepository.findById(failed.getId()).orElseThrow();
                if(current.getStatus()==PipelineRunStatus.CANCELLED&&current.getExecutionOwner()==null)break;
                Thread.sleep(25);
            }
            var completed=runRepository.findById(failed.getId()).orElseThrow();
            var after=task(completed);
            assertThat(completed.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(after.getStatus()).isEqualTo("CANCELLED");
            assertThat(after.getCurrentAttemptNo()).isEqualTo(2);
            assertThat(after.getErrorMessage()).isNull();assertThat(after.getContentVersionId()).isNull();
            priorSnapshots.forEach((key,value)->assertThat(after.getResultSnapshots().get(key)).isEqualTo(value));
            assertThat(calls.get()).isEqualTo(2);
        } finally { release.countDown();executor.shutdownNow();executor.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS); }
    }
    @Test void authenticationIsNotRetried() throws Exception {
        behavior=input->{throw new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.AUTHENTICATION);};
        var run=run(false);task(run);
        assertThat(calls.get()).isEqualTo(1);assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
    }
    @Test void unexpectedFailureIsNotSwallowedAndPublicResultIsRedacted() throws Exception {
        behavior=input->{throw new IllegalStateException("https://example.test/private?token="+SECRET);};
        var run=run(true);var task=task(run);
        assertThat(calls.get()).isEqualTo(1);assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(task.getContentVersionId()).isNull();
    }
    @Test void exhaustedCheckpointDoesNotSpendMoreAttemptsOnRetry() throws Exception {
        behavior=input->{throw failure();};
        var run=run(false);var task=task(run);assertThat(calls.get()).isEqualTo(2);
        var activated=jobService.activateRunForRetry(task.getId());
        jobService.retryTask(task.getId(),activated.getId());
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline){
            if(runRepository.findById(run.getId()).orElseThrow().getStatus()==PipelineRunStatus.FAILED)break;
            Thread.sleep(100);
        }
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(1);
    }
}
