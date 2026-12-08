package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Real fixed-flow dispatch and database aggregation; only the file-read failure is injected. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=FailurePolicyFileSchedulingIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class FailurePolicyFileSchedulingIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "plugin03a_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-batch-it-");
            plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库（需要本地 PostgreSQL 且当前用户可建库）", e);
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
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard cancellationGuard;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService;

    static UUID localNodeId;
    static void dropTestDatabase() {
        dropDatabase(DB_NAME);
    }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seedStorage() throws Exception {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地存储-03A").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskInformationStage information;

    private PipelineRun batch(String mode) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        for(int i=1;i<=3;i++)Files.writeString(directory.resolve("book-"+i+".txt"),"第一章\n独立的测试正文"+i);
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of()));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode",mode);run.setJobConfigsSnapshot(config);
        assertThat(run.getCompiledPlanSnapshot()).isNull();
        return runRepository.saveAndFlush(run);
    }

    private void failSecondFile() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->{
            com.unifiedmedia.cms.pipeline.core.VfsFile file=invocation.getArgument(3);
            if(file.getFileName().equals("book-2.txt"))throw new java.io.IOException("fixture read failure");
            return invocation.callRealMethod();
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
    }

    private void verifyMixedResult(PipelineRun run) {
        var tasks=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(tasks).hasSize(3);
        for(var task:tasks){
            assertThat(task.getStatus()).isEqualTo(task.getFilePath().endsWith("book-2.txt")?"FAILED":"SUCCESS");
            assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
            if(task.getStatus().equals("SUCCESS"))assertThat(task.getContentVersionId()).isNotNull();
        }
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void serialSecondFileFailureDoesNotStopThird() throws Exception {
        var run=batch("serial");failSecondFile();
        jobService.executeRun(run.getId());
        verifyMixedResult(run);
    }

    @Test void parallelSingleFailureDoesNotCancelOthers() throws Exception {
        var run=batch("parallel");failSecondFile();
        jobService.executeRun(run.getId());
        verifyMixedResult(run);
    }

    @Test void cancelDuringFailureStopsRemainingFiles() throws Exception {
        var run=batch("serial");
        var calls=new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation->{
            calls.incrementAndGet();
            cancellationService.cancel(run.getId(),"fixture cancellation");
            throw new java.io.IOException("failure racing cancellation");
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        jobService.executeRun(run.getId());
        assertThat(calls.get()).isEqualTo(1);
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).singleElement()
                .satisfies(task->assertThat(task.getStatus()).isEqualTo("CANCELLED"));
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"serial","parallel"})
    void cancellationWaitsForEveryStartedFileAndStopsUnstartedFiles(String mode) throws Exception {
        var run=batch(mode);
        // FIX-01 二段新约：parallel 是全量 fan-out——3 个文件一次性提交三队列，
        // 读取段并发建行、全部同时进入处理段并挂在测试门闩上；serial 逐件派发，
        // 仅第 1 件开始。取消后每个已开始文件走完自身生命周期才收敛
        // （CANCELLED + errorMessage=null + 无节点日志），Run 取消且释放执行权；
        // 排队件不做任何处理即在处理段守卫处收敛的边界由
        // SourceArbitrationClosedLoopIntegrationTest#cancelledParallelBatchDoesNotLookupSourcesForQueuedFiles
        // 独立锁定。
        int expected=mode.equals("serial")?1:3;
        var entered=new java.util.concurrent.CountDownLatch(expected);
        var release=new java.util.concurrent.CountDownLatch(1);
        var calls=new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation->{
            calls.incrementAndGet();entered.countDown();
            if(!release.await(20,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("文件处理释放超时");
            throw new java.io.IOException("取消后的读取异常");
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(entered.await(20,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            cancellationService.cancel(run.getId(),"多文件执行中取消");
            cancellationService.cancel(run.getId(),"重复取消");
            var cancelling=runRepository.findById(run.getId()).orElseThrow();
            assertThat(cancelling.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(cancelling.getExecutionOwner()).isNotNull();
            assertThat(future.isDone()).isFalse();
            release.countDown();future.get(20,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(calls.get()).isEqualTo(expected);
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(expected).allSatisfy(task->{
                assertThat(task.getStatus()).isEqualTo("CANCELLED");
                assertThat(task.getErrorMessage()).isNull();assertThat(task.getContentVersionId()).isNull();
                assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
            });
            var saved=runRepository.findById(run.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(saved.getExecutionOwner()).isNull();assertThat(saved.getFinishedAt()).isNotNull();
        } finally { release.countDown();executor.shutdownNow();executor.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS); }
    }
}
