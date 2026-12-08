package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FIX-01 复核六轮：批次总量与未派发数的只读计数验收（隔离一次性 PG＋受控
 * LOCAL 存储＋关闭联网能力；{@code cms.schedule.batch-window=2} 钉住
 * 「计划 8 本、目前只派发 2 本」样本——窗口满员即恰两本建行，其余 6 本
 * 留清单未派发）。
 * <p>
 * 计数口径与执行同源：plannedTotal 只读自冻结清单（显式选择＝
 * {@code product.selectedInputs}、目录扫描＝派发前固化的
 * {@code product.plannedInputs}），已派发＝已建任务行数；运行中随补位推进、
 * 取消后不再变化、重复查询（刷新）数值一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=RunBatchProgressCountIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class RunBatchProgressCountIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "batchcount_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("batch-count-it-");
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
        // 样本口径：窗口满员＝恰 2 本派发（8 本批次中 6 本留清单未派发）。
        registry.add("cms.schedule.batch-window",()->"2");
        registry.add("cms.organizer.automation-enabled",()->"false");
        registry.add("cms.conversions.refresh.enabled",()->"false");
        registry.add("cms.covers.refresh.enabled",()->"false");
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskInformationStage information;

    static UUID localNodeId;
    static void dropTestDatabase() { dropDatabase(DB_NAME); }
    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seedStorage() {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地存储-批次计数").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    /** 慢书门闩：窗口内最先进入资料段的两本即挂起（行已建、窗口满员），
     * 直到测试放行；期间其余 6 本留清单未派发。按到达次序而非文件名——
     * 目录扫描的枚举顺序不保证 book-1/book-2 排最前。每用例重建。 */
    final CountDownLatch holdEntered=new CountDownLatch(2);
    final CountDownLatch holdGate=new CountDownLatch(1);
    final java.util.concurrent.atomic.AtomicInteger heldArrivals=new java.util.concurrent.atomic.AtomicInteger();
    volatile boolean gateInstalled;

    private void installHoldGate() throws Exception {
        gateInstalled=true;
        org.mockito.Mockito.doAnswer(invocation->{
            var file=invocation.getArgument(3,com.unifiedmedia.cms.pipeline.core.VfsFile.class);
            if(file!=null&&heldArrivals.incrementAndGet()<=2){
                holdEntered.countDown();
                if(!holdGate.await(180,TimeUnit.SECONDS))throw new AssertionError("计数验收门闩未放行");
            }
            return invocation.callRealMethod();
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    private static final String SHORT="第一章 开始\n独立的短篇正文。\n第二章 结束\n保存属于自己的资料。\n";

    private PipelineRun submitBatch(int books,boolean explicitSelection) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var selected=new java.util.ArrayList<String>();
        for(int i=0;i<books;i++){
            Path file=directory.resolve("book-"+(i+1)+".txt");
            Files.writeString(file,SHORT);selected.add(file.toString());
        }
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),explicitSelection?selected:null));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        return runRepository.saveAndFlush(run);
    }

    private void assertMidFlightCounts(PipelineRun run,long expectedDispatched) {
        var mid=runService.getRun(run.getId());
        assertThat(mid.plannedTotal()).as("计划总量只读自冻结清单").isEqualTo(8L);
        assertThat(mid.taskCount()).as("窗口满员即已派发行数").isEqualTo(expectedDispatched);
        assertThat(mid.status()).isEqualTo(PipelineRunStatus.RUNNING.name());
        // 刷新（重复只读查询）：数值一致，不随重复读取漂移。
        var refreshed=runService.getRun(run.getId());
        assertThat(refreshed.plannedTotal()).isEqualTo(8L);
        assertThat(refreshed.taskCount()).isEqualTo(expectedDispatched);
        // 摘要列表接口同源计数（运行列表页同口径展示）。
        var page=runService.getRunsPaged(run.getJobId(),1,20);
        @SuppressWarnings("unchecked")
        var items=(List<RunSummaryDTO>)page.get("items");
        assertThat(items).isNotEmpty();
        assertThat(items.stream().filter(item->item.id().equals(run.getId())).findFirst().orElseThrow()
                .plannedTotal()).isEqualTo(8L);
    }

    @Test void explicitBatchShowsPlannedEightTwoDispatchedThenBackfillsToEight() throws Exception {
        // 样本：显式选中 8 本、窗口满员恰 2 本建行 → 计划 8／已派发 2／未派发 6；
        // 放行后补位推进到 8／8／0，全程计数与冻结清单同源。
        installHoldGate();
        var run=submitBatch(8,true);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(holdEntered.await(20,TimeUnit.SECONDS)).as("窗口内两本应先建行并进入资料段").isTrue();
            assertMidFlightCounts(run,2);
        } finally {
            holdGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var done=runService.getRun(run.getId());
        assertThat(done.status()).isEqualTo(PipelineRunStatus.SUCCESS.name());
        assertThat(done.plannedTotal()).isEqualTo(8L);
        assertThat(done.taskCount()).as("补位后全部 8 本派发建行").isEqualTo(8L);
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void cancelKeepsUndispatchedSixHonestAfterConvergence() throws Exception {
        // 取消：窗口满员 2 本建行后取消——剩余 6 本永不派发，收敛后仍如实显示
        // 计划 8／已派发 2（两行 CANCELLED）／未派发 6；重复查询数值一致。
        installHoldGate();
        var run=submitBatch(8,true);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(holdEntered.await(20,TimeUnit.SECONDS)).isTrue();
            assertMidFlightCounts(run,2);
            var outcome=cancellationService.cancel(run.getId(),"批次计数验收取消");
            assertThat(outcome.isTransitioned()).isTrue();
            // 取消提交后放行：在飞两本沿取消守卫收敛，派发循环停止补位。
            holdGate.countDown();
        } finally {
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var done=runService.getRun(run.getId());
        assertThat(done.status()).isEqualTo(PipelineRunStatus.CANCELLED.name());
        assertThat(done.plannedTotal()).isEqualTo(8L);
        assertThat(done.taskCount()).as("取消后只保留已派发 2 行，未派发 6 如实").isEqualTo(2L);
        assertThat(runService.getRun(run.getId()).taskCount()).isEqualTo(2L);
        var rows=taskRows(run.getId());
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(task->assertThat(task).extracting("status").isEqualTo("CANCELLED"));
        assertThat(runRepository.findById(run.getId()).orElseThrow().getExecutionOwner()).isNull();
    }

    @Test void scanBatchPlannedInputsCountTheSameAfterFreeze() throws Exception {
        // 目录扫描：派发前固化的 product.plannedInputs 与显式选择同构——
        // 窗口满员 2 本建行时计划 8／已派发 2，同口径计数到收敛 8／8。
        installHoldGate();
        var run=submitBatch(8,false);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(holdEntered.await(20,TimeUnit.SECONDS)).isTrue();
            assertMidFlightCounts(run,2);
        } finally {
            holdGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var done=runService.getRun(run.getId());
        assertThat(done.status()).isEqualTo(PipelineRunStatus.SUCCESS.name());
        assertThat(done.plannedTotal()).isEqualTo(8L);
        assertThat(done.taskCount()).isEqualTo(8L);
    }

    private List<com.unifiedmedia.cms.entity.PipelineTask> taskRows(UUID runId) {
        return taskRepository.findByRunIdOrderByCreatedAtAsc(runId);
    }
}
