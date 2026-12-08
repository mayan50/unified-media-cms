package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.schedule.ResourceGate;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;

/**
 * FIX-01 复核一轮二段验收：排队写额度的取消独立收口（隔离一次性 PG +
 * 受控 LOCAL 存储 + 测试配置写入闸门 + 关闭联网能力）。
 *
 * <p>反例契约（修前为红）：A 占着远端写额度上传中，B 已处理完正排队等同一
 * 额度——旧实现 B 只能挂在队列里等 A 归还额度才进闭包收口；修后取消 B 即
 * 按组移除排队件、B 无需 A 放行立即收敛 CANCELLED 并释放执行权，A 与其
 * 兄弟件继续各自生命周期（误伤即红），B 的写入闭包零次执行（零次新存储调用）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=TwoRunCancelConvergenceIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class TwoRunCancelConvergenceIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "two_run_cancel_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("two-run-cancel-it-");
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

    /** 受控写入闸门：每个 storage-write 键 1 件并发，仅本测试上下文生效。 */
    @org.springframework.boot.test.context.TestConfiguration
    static class GateConfig {
        @org.springframework.context.annotation.Bean
        ResourceGate controlledWriteGate() { return new ControlledWriteGate(); }
    }
    static final class ControlledWriteGate implements ResourceGate {
        private final Map<String,Integer> held=new java.util.concurrent.ConcurrentHashMap<>();
        @Override public boolean supports(String resource){return resource!=null&&resource.startsWith("storage-write:");}
        @Override public synchronized boolean acquire(String resource){
            int current=held.getOrDefault(resource,0);
            if(current>=1)return false;
            held.put(resource,1);return true;
        }
        @Override public synchronized void release(String resource){held.merge(resource,-1,Integer::sum);}
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired PipelineRunCancellationService cancellationService;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskPublicationWorkflow publication;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskContentWorkflow content;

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
                    .name("IT-本地存储-两轮取消").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    // 写入闭包夹具：第一件进闭包即挂起占住额度直至测试放行；额度持有期间
    // 出现任何第二件写入闭包执行即红（B 不得开工、兄弟件在队列等待不算执行）。
    final CountDownLatch writeEntered=new CountDownLatch(1);
    final CountDownLatch writeRelease=new CountDownLatch(1);
    final AtomicInteger writeClosures=new AtomicInteger();
    final CountDownLatch bProcessed=new CountDownLatch(1);
    volatile UUID bRunId;

    private void interceptWrites() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->{
            if(writeClosures.compareAndSet(0,1)) {
                writeEntered.countDown();
                if(!writeRelease.await(180,TimeUnit.SECONDS))throw new AssertionError("写入门闩未放行");
                var executed=org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookPublicationStage.Executed.class,
                        org.mockito.Mockito.RETURNS_DEEP_STUBS);
                return executed;
            }
            int seen=writeClosures.incrementAndGet();
            if(seen==2)return org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookPublicationStage.Executed.class,
                    org.mockito.Mockito.RETURNS_DEEP_STUBS);
            // 额度持有期间第三件写入闭包（B）执行即红。
            throw new AssertionError("写额度持有期间出现未预期写入闭包（第 "+seen+" 件）");
        }).when(publication).execute(any(),any(),any(),any(),any(),any(),any(),any(),anyBoolean(),any());
        org.mockito.Mockito.doAnswer(invocation->{
            Object result=invocation.callRealMethod();
            if(bRunId!=null&&bRunId.equals(invocation.getArgument(0)))bProcessed.countDown();
            return result;
        }).when(content).execute(any(),any(),any(),any(),any(),any(),anyBoolean(),any(),any(),anyBoolean());
    }

    /** 三份互异的短正文（各 60 字节，结构相同），避免复用捷径跳过完整链条。 */
    private static final String SIXTY_A="第一章  开始\n独立的短篇正文。\n第二章 结束\n";
    private static final String SIXTY_B="第五章  开始\n第三篇短篇正文。\n第六章 结束\n";
    private static final String SIXTY_C="第三章  开始\n第二篇短篇正文。\n第四章 结束\n";

    private PipelineRun parallelBatch(String... contents) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var selected=new java.util.ArrayList<String>();
        for(int i=0;i<contents.length;i++){
            Path file=directory.resolve("book-"+(i+1)+".txt");
            Files.writeString(file,contents[i]);selected.add(file.toString());
            assertThat(Files.size(file)).isEqualTo(60L);
        }
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),selected));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        // 输出指向受控闸门计量的同一目标键：写入按目标串行（本夹具为 LOCAL，
        // 生产中 115／网盘类远程目标同样经 storage-write 键入队）。
        var plan=new LinkedHashMap<>(run.getBookPlan());
        var publication=new LinkedHashMap<>((Map<String,Object>)plan.get("publication"));
        publication.put("outputStorageNode",localNodeId.toString());
        plan.put("publication",publication);
        run.setBookPlan(plan);
        return runRepository.saveAndFlush(run);
    }

    private com.unifiedmedia.cms.entity.PipelineTask awaitTaskStatus(UUID runId,String suffix,long timeoutMillis,String... statuses) throws Exception {
        long deadline=System.currentTimeMillis()+timeoutMillis;
        StringBuilder observed=new StringBuilder("<none>");
        while(System.currentTimeMillis()<deadline){
            var rows=taskRepository.findByRunIdOrderByCreatedAtAsc(runId);
            observed=new StringBuilder();
            for(var task:rows){
                observed.append(task.getFilePath().substring(task.getFilePath().lastIndexOf('/'))).append('=').append(task.getStatus()).append(' ');
                if(task.getFilePath().endsWith(suffix)&&java.util.Arrays.asList(statuses).contains(task.getStatus()))
                    return task;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("Task "+suffix+" 未在期限内到达状态 "+java.util.Arrays.toString(statuses)+"（观测到 "+observed+"）");
    }

    @Test void cancellingQueuedRunDoesNotWaitForSiblingGateHolder() throws Exception {
        // 二段反例：A 占着目标写额度上传中（A 的第二件与 B 均已处理完在队列
        // 等同一额度）。取消 B 后：B 无需 A 放行即收敛 CANCELLED 并释放执行权
        // （修前 B 挂队等 A，此处超时为红）；A 与其兄弟件继续各自生命周期、
        // 终态不受 B 取消误伤（误伤即红）；B 的写入闭包零次执行。
        interceptWrites();
        var runA=parallelBatch(SIXTY_A,SIXTY_B);
        var executorA=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureA=executorA.submit(()->jobService.executeRun(runA.getId()));
        assertThat(writeEntered.await(20,TimeUnit.SECONDS)).as("A 应先占住目标写额度").isTrue();
        var runB=parallelBatch(SIXTY_C);
        bRunId=runB.getId();
        var executorB=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureB=executorB.submit(()->jobService.executeRun(runB.getId()));
        try {
            // B 处理完：写入件已在队列等额度（bProcessed 后同线程即刻入队）。
            assertThat(bProcessed.await(20,TimeUnit.SECONDS)).as("B 应先完成处理段").isTrue();
            Thread.sleep(500);
            // 取消 B：不得等 A 放行即收口（额度门闩此刻仍扣着）。
            cancellationService.cancel(runB.getId(),"FIX-01 二段：排队写额度取消");
            var bTask=awaitTaskStatus(runB.getId(),"book-1.txt",10_000,"CANCELLED");
            assertThat(bTask.getStatus()).isEqualTo("CANCELLED");
            // A 仍在持有额度上传；A 的排队兄弟件未被 B 的取消误伤。
            assertThat(runRepository.findById(runA.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            assertThat(writeClosures.get()).as("B 取消时额度持有期间无新写入闭包执行").isEqualTo(1);
        } finally {
            writeRelease.countDown();
            futureA.get(60,TimeUnit.SECONDS);
            futureB.get(60,TimeUnit.SECONDS);
            executorA.shutdownNow();executorA.awaitTermination(20,TimeUnit.SECONDS);
            executorB.shutdownNow();executorB.awaitTermination(20,TimeUnit.SECONDS);
        }
        // 放行后 A 兄弟件补位完成：两件均成功（被误伤为 CANCELLED 即红）。
        assertThat(awaitTaskStatus(runA.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        assertThat(awaitTaskStatus(runA.getId(),"book-2.txt",10_000,"SUCCESS","WARN")).isNotNull();
        var savedA=runRepository.findById(runA.getId()).orElseThrow();
        assertThat(savedA.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedA.getExecutionOwner()).isNull();
        var savedB=runRepository.findById(runB.getId()).orElseThrow();
        assertThat(savedB.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(savedB.getExecutionOwner()).isNull();
        // B 的写入闭包零次执行：只有 A 的两件进入写入闭包。
        assertThat(writeClosures.get()).isEqualTo(2);
    }
}
