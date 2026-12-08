package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 第三步：本地批次滑动窗口调度验收（隔离一次性 PG + 受控 LOCAL 存储 + 关闭联网能力）。
 * <p>
 * 反例契约：并行批次仍最多 2 本，但一本完成/失败/转待裁决退出后，空位立即补下一本；
 * 慢书执行期间不得占住另一条空闲位置（旧实现按 2 本固定窗口 join，慢书不出窗口
 * 后续文件永不提交）。取消、串行旧快照与待裁决续跑仍由
 * {@code FailurePolicyFileSchedulingIntegrationTest} 与
 * {@code SourceArbitrationClosedLoopIntegrationTest} 的既有契约锁定，本类新增
 * 「空位补位」维度并以受控门闩记录夹具级时间。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=LocalBatchSlidingWindowSchedulingIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LocalBatchSlidingWindowSchedulingIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "slidingwin_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("sliding-window-it-");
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
        registry.add("cms.schedule.batch-window",()->"6");
        registry.add("cms.organizer.automation-enabled",()->"false");
        registry.add("cms.conversions.refresh.enabled",()->"false");
        registry.add("cms.covers.refresh.enabled",()->"false");
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineRunCancellationService cancellationService;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskInformationStage information;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskExecution bookTasks;

    @org.springframework.boot.test.mock.mockito.SpyBean(name="pipelineTaskExecutor")
    java.util.concurrent.Executor fileExecutor;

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
                    .name("IT-本地存储-滑动窗口").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    /** 慢书门闩：进入资料读取段即挂起，直到测试放行；期间空位补位必须已经发生。
     * CountDownLatch 不可重置——每用例新建实例字段并重新打桩覆盖旧桩。 */
    final CountDownLatch fullWindow=new CountDownLatch(2);
    boolean holdSecond;
    boolean failAllBeforeIo;
    volatile String slowFileName;
    volatile String watchFileName;
    volatile String failFileName;
    final CountDownLatch slowEntered=new CountDownLatch(1);
    final CountDownLatch watchEntered=new CountDownLatch(1);
    final CountDownLatch slowGate=new CountDownLatch(1);
    final AtomicLong slowEnteredAtMillis=new AtomicLong();
    final AtomicLong watchEnteredAtMillis=new AtomicLong();

    private void installFixtureGate(String slow,String watch,String fail) throws Exception {
        slowFileName=slow;watchFileName=watch;failFileName=fail;
        org.mockito.Mockito.doAnswer(invocation->{
            com.unifiedmedia.cms.pipeline.core.VfsFile file=invocation.getArgument(3);
            String name=file.getFileName();
            if(name.equals(slowFileName)||holdSecond&&name.equals("book-2.txt")){
                slowEnteredAtMillis.set(System.currentTimeMillis());
                slowEntered.countDown();
                fullWindow.countDown();
                if(!slowGate.await(180,TimeUnit.SECONDS))throw new AssertionError("慢书门闩未放行");
            }
            if(name.equals(watchFileName)){
                watchEnteredAtMillis.set(System.currentTimeMillis());
                watchEntered.countDown();
            }
            if(failAllBeforeIo||name.equals(failFileName))throw new java.io.IOException("fixture read failure");
            return invocation.callRealMethod();
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    private PipelineRun parallelBatch(String... contents) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var selected=new java.util.ArrayList<String>();
        for(int i=0;i<contents.length;i++){
            Path file=directory.resolve("book-"+(i+1)+".txt");
            Files.writeString(file,contents[i]);selected.add(file.toString());
        }
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        // 显式选择清单固定派发顺序（目录扫描不保证字典序），并保持本验收与
        // 「慢书=第一本、短书=第二/三本」的编号约定一致。
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),selected));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        return runRepository.saveAndFlush(run);
    }

    private static final String SHORT="第一章 开始\n独立的短篇正文。\n第二章 结束\n保存属于自己的资料。\n";
    private static final String CREDITS="《雨夜》剧情歌\n策编导：清风\n词作：白云\n歌基：远山\nCV-阿宁：小树\n混音：林间\n剧情后期：微光\n美术：星河\n原曲：《远行》\n原唱：归途\n";

    private PipelineTask awaitTaskStatus(UUID runId,String suffix,long timeoutMillis,String... statuses) throws Exception {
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

    private void recordFixtureMetrics(String label,long startedAtMillis,long firstShortDoneMillis,long watchMillis,long finishedMillis){
        long firstCompletion=firstShortDoneMillis-startedAtMillis;
        long watchStart=watchMillis-startedAtMillis;
        long total=finishedMillis-startedAtMillis;
        Runtime rt=Runtime.getRuntime();
        long usedMb=(rt.totalMemory()-rt.freeMemory())/(1024*1024);
        System.out.printf("[SLIDING-WINDOW][%s] 首次完成=%dms 第三本启动=%dms(相对批次开始) 总耗时=%dms JVM已用=%dMB%n",
                label,firstCompletion,watchStart,total,usedMb);
    }

    @Test void thirdFileStartsWhileSlowBookStillExecuting() throws Exception {
        // 反例：慢书(book-1)挂起期间，短书(book-2)完成后第三本(book-3)必须立即开始。
        // 旧固定窗口实现 join 等整窗：book-3 在慢书放行前永不进入读取段 → 红。
        installFixtureGate("book-1.txt","book-3.txt",null);
        var run=parallelBatch(SHORT,SHORT,SHORT);
        long startedAt=System.currentTimeMillis();
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        long firstShortDone=-1,watchAt=-1;
        try {
            assertThat(slowEntered.await(20,TimeUnit.SECONDS)).as("慢书应先进入读取段").isTrue();
            var second=awaitTaskStatus(run.getId(),"book-2.txt",20_000,"SUCCESS");
            firstShortDone=System.currentTimeMillis();
            assertThat(second.getContentVersionId()).isNotNull();
            boolean startedDuringSlow=watchEntered.await(12,TimeUnit.SECONDS);
            // 关键断言：此刻慢书门闩尚未放行（book-1 生命周期仍在读取段内）
            boolean slowStillRunning=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                    .filter(task->task.getFilePath().endsWith("book-1.txt"))
                    .allMatch(task->"RUNNING".equals(task.getStatus()));
            if(startedDuringSlow)watchAt=watchEnteredAtMillis.get();
            assertThat(startedDuringSlow).as("慢书仍在执行时第三本应已开始（旧窗口实现为红）").isTrue();
            assertThat(slowStillRunning).as("断言时慢书必须仍在执行").isTrue();
        } finally {
            slowGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        long finishedAt=System.currentTimeMillis();
        for(var suffix:new String[]{"book-1.txt","book-2.txt","book-3.txt"})
            assertThat(awaitTaskStatus(run.getId(),suffix,5_000,"SUCCESS").getContentVersionId()).isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getExecutionOwner()).isNull();
        if(watchAt>0)recordFixtureMetrics("慢书挂起+两短书",startedAt,firstShortDone,watchAt,finishedAt);
    }

    @Test void failedFileExitFreesSlotForNextBook() throws Exception {
        // 一本失败退出后空位补位：book-2 读取失败，book-3 必须在慢书放行前开始。
        installFixtureGate("book-1.txt","book-3.txt","book-2.txt");
        var run=parallelBatch(SHORT,SHORT,SHORT);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(slowEntered.await(20,TimeUnit.SECONDS)).isTrue();
            awaitTaskStatus(run.getId(),"book-2.txt",20_000,"FAILED");
            assertThat(watchEntered.await(12,TimeUnit.SECONDS)).as("失败退出后第三本应立即补位").isTrue();
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                    .filter(task->task.getFilePath().endsWith("book-1.txt"))
                    .allMatch(task->"RUNNING".equals(task.getStatus()))).isTrue();
        } finally {
            slowGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        assertThat(awaitTaskStatus(run.getId(),"book-3.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(3)
                .allSatisfy(task->assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty());
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void arbitrationExitFreesSlotForNextBook() throws Exception {
        // 转待裁决退出后空位补位：book-2 是剧情歌（目的复核 PENDING），
        // book-3 必须在慢书放行、人工裁决之前开始。
        installFixtureGate("book-1.txt","book-3.txt",null);
        var run=parallelBatch(SHORT,CREDITS,SHORT);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(slowEntered.await(20,TimeUnit.SECONDS)).isTrue();
            var arbitration=awaitTaskStatus(run.getId(),"book-2.txt",20_000,"PENDING_ARBITRATION");
            assertThat(arbitration.getAssetId()).isNull();
            assertThat(watchEntered.await(12,TimeUnit.SECONDS)).as("转待裁决退出后第三本应立即补位").isTrue();
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                    .filter(task->task.getFilePath().endsWith("book-1.txt"))
                    .allMatch(task->"RUNNING".equals(task.getStatus()))).isTrue();
        } finally {
            slowGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        assertThat(awaitTaskStatus(run.getId(),"book-3.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getExecutionOwner()).isNull();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"cloud","online"})
    void networkedRunsNoLongerHoldTheWholeWave(String mode) throws Exception {
        // FIX-01 二段反例：联网/云盘输出批次此前走两本整波（13:21 现场慢书空转 10 分钟），
        // 三队列接入后慢书挂起期间第三本必须立即推进——本用例修前为红（整波 join 挡住）。
        installFixtureGate("book-1.txt","book-3.txt","book-2.txt");
        failAllBeforeIo=true; // Stop before any real reader, provider, or network capability.
        var run=parallelBatch(SHORT,SHORT,SHORT);
        var plan=new java.util.LinkedHashMap<>(run.getBookPlan());
        if(mode.equals("cloud")){
            var remote=storageNodeRepository.save(StorageNode.builder().name("FIX-01 受控云盘").providerType("CLOUD115")
                    .isReadonly(false).connectionConfig("{}").build());
            var publication=new LinkedHashMap<>((Map<String,Object>)plan.get("publication"));
            publication.put("outputStorageNode",remote.getId().toString());
            plan.put("publication",publication);
        }else{
            var content=((java.util.List<Map<String,Object>>)plan.get("content")).stream().map(item->{
                var changed=new LinkedHashMap<>(item);
                changed.put("internetEnabled",true);
                return changed;
            }).toList();
            plan.put("content",content);
        }
        run.setBookPlan(plan);
        runRepository.saveAndFlush(run);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try{
            assertThat(slowEntered.await(20,TimeUnit.SECONDS)).isTrue();
            awaitTaskStatus(run.getId(),"book-2.txt",20_000,"FAILED");
            // 新契约：慢书仍挂起时第三本照常推进（不再等整波）。
            assertThat(watchEntered.await(12,TimeUnit.SECONDS)).as(mode+" must not hold the wave barrier").isTrue();
            // 图书派发不再经旧 pipelineTaskExecutor（整波退役的回归锁）。
            org.mockito.Mockito.verify(fileExecutor,org.mockito.Mockito.never()).execute(org.mockito.ArgumentMatchers.any());
        }finally {
            slowGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();
        }
    }

    @Test void parallelBatchCancellationConvergesQueuedAndRunningFiles() throws Exception {
        // FIX-01 二段新契约：并行批次全部文件先行提交三队列；取消时在跑件在
        // 既有检查点收敛 CANCELLED，尚未开工的件开工即以取消控制流退出（无任务行），
        // Run 终态 CANCELLED 且释放执行权。旧的「占位等待时不提交第三本」窗口
        // 语义随整波退役，不再存在。
        installFixtureGate("book-1.txt",null,null);
        holdSecond=true;
        failAllBeforeIo=true;
        var run=parallelBatch(SHORT,SHORT,SHORT);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try{
            assertThat(fullWindow.await(20,TimeUnit.SECONDS)).isTrue();
            cancellationService.cancel(run.getId(),"FIX-01 三队列取消");
        }finally {
            slowGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();
        }
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getExecutionOwner()).isNull();
        // 两本挂起件在取消后经检查点收敛 CANCELLED。
        var hung=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                .filter(task->List.of("book-1.txt","book-2.txt").stream()
                        .anyMatch(name->task.getFilePath().endsWith(name))).toList();
        assertThat(hung).hasSize(2)
                .allSatisfy(task->assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name()));
    }

    @Test void hundredFileBatchSubmitsOnlyWindowAheadWhileSlowBookHoldsALine() throws Exception {
        // FIX-01 复核二轮反例（批次逐步派发）：100 件批次同时提交在飞的件数
        // 必须受窗口上限约束（直接数提交与收口：修前整批 100 件一次全量提交
        // 压入执行队列、在飞峰值≈100 为红）；慢书占住一条执行线期间，窗口持续
        // 滚动派发整批；收口后 100 行 SUCCESS。
        var dispatched=new AtomicLong();
        var outstanding=new java.util.concurrent.atomic.AtomicInteger();
        var outstandingPeak=new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation->{
            dispatched.incrementAndGet();
            int now=outstanding.incrementAndGet();
            outstandingPeak.accumulateAndGet(now,Math::max);
            @SuppressWarnings("unchecked")
            var outcome=(java.util.concurrent.CompletableFuture<Object>)invocation.callRealMethod();
            outcome.whenComplete((result,failure)->outstanding.decrementAndGet());
            return outcome;
        }).when(bookTasks).executeAsync(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        installFixtureGate("book-1.txt",null,null);
        // 100 份互异正文：避免复用捷径跳过完整链条。
        var marks="零一二三四五六七八九十百千万亿甲乙丙丁".toCharArray();
        var contents=new java.util.ArrayList<String>(100);
        for(int i=0;i<100;i++)
            contents.add("第"+marks[i%marks.length]+"册  开始\n独立的短篇正文。\n"
                    +"第"+marks[(i+7)%marks.length]+"册 结束\n保存属于自己的资料。\n");
        var run=parallelBatch(contents.toArray(new String[0]));
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(slowEntered.await(20,TimeUnit.SECONDS)).as("慢书应先占住一条执行线").isTrue();
            // 在飞峰值必须受窗口约束（窗口＝6）：首轮不得把 100 件压入执行队列。
            assertThat(outstandingPeak.get()).as("同时在飞提交必须受窗口上限约束").isLessThanOrEqualTo(6);
            // 慢书占线期间：窗口滚动补位，整批 100 件全部派发完毕。
            long deadline=System.currentTimeMillis()+120_000;
            while(dispatched.get()<100&&System.currentTimeMillis()<deadline)Thread.sleep(100);
            assertThat(dispatched.get()).as("慢书占线期间窗口滚动派发整批").isEqualTo(100L);
            assertThat(outstandingPeak.get()).as("全程在飞提交不越窗口").isLessThanOrEqualTo(6);
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                    .filter(task->task.getFilePath().endsWith("book-1.txt"))
                    .allMatch(task->"RUNNING".equals(task.getStatus()))).as("断言时慢书仍在执行").isTrue();
        } finally {
            slowGate.countDown();
            future.get(180,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var rows=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(rows).hasSize(100).allSatisfy(task->
                assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name()));
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void preTaskFailureBeforeHarvestGetsTraceableFailedRowWhileSiblingSucceeds() throws Exception {
        // FIX-01 复核三轮反例（Codex）：同轮「一件成功＋一件 begin 前失败」——
        // 修前派发侧 whenComplete 只对已有任务行记账，begin 前失败从批次结果里
        // 消失（Run 整体 FAILED 却没有任何一行指明文件）；窗口清理也只按完成
        // 与否 removeIf，不逐件读已完成件的结果。修后：失败件补建 FAILED 行
        // （原因可查）、兄弟件照常 SUCCESS、批次不假报全成；逐件回收沿用
        // 「取消上抛／按组取消静默／首见失败记账」的既有纪律，不中断补位。
        // 确定性注入：book-2 在 executeAsync 即失败（早于 begin，无任务行），
        // book-1 成功先完成——两件都在窗口回收轮之前完成。
        org.mockito.Mockito.doAnswer(invocation->{
            var file=invocation.getArgument(3,com.unifiedmedia.cms.pipeline.core.VfsFile.class);
            if("book-2.txt".equals(file.getFileName()))
                return java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("fixture: begin 之前失败"));
            return invocation.callRealMethod();
        }).when(bookTasks).executeAsync(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        var run=parallelBatch(SHORT,SHORT);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var failed=awaitTaskStatus(run.getId(),"book-2.txt",10_000,"FAILED");
        assertThat(failed.getErrorMessage()).as("begin 前失败的原因必须可查（修前无行即红）")
                .contains("begin 之前失败");
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",10_000,"SUCCESS").getContentVersionId())
                .as("兄弟件照常推进").isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).as("批次不假报全成").isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void synchronousExecuteAsyncThrowStillGivesTraceableFailureAndSiblingsProceed() throws Exception {
        // FIX-01 复核四轮反例：executeAsync 在返回 future 之前同步抛错（如组装
        // 读取/写入资源键的插件或描述符故障）——修前异常从 dispatch.apply 直接
        // 逃出窗口循环：该文件无任何可查结果、同批后续文件不再派发（红）。
        // 修后同步异常与失败 future 走同一收口：补建 FAILED 行（原因可查）、
        // 兄弟件照常派发推进、Run 收敛 FAILED。
        org.mockito.Mockito.doAnswer(invocation->{
            var file=invocation.getArgument(3,com.unifiedmedia.cms.pipeline.core.VfsFile.class);
            if("book-2.txt".equals(file.getFileName()))
                throw new IllegalStateException("fixture: 返回 future 前同步抛错");
            return invocation.callRealMethod();
        }).when(bookTasks).executeAsync(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        var run=parallelBatch(SHORT,SHORT,SHORT);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var failed=awaitTaskStatus(run.getId(),"book-2.txt",10_000,"FAILED");
        assertThat(failed.getErrorMessage()).as("同步抛错也必须有可查的失败结果（修前无行即红）")
                .contains("返回 future 前同步抛错");
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",10_000,"SUCCESS").getContentVersionId())
                .as("同步抛错不得中断兄弟件派发").isNotNull();
        assertThat(awaitTaskStatus(run.getId(),"book-3.txt",10_000,"SUCCESS").getContentVersionId())
                .as("窗口在同步抛错后继续补位（修前 book-3 永不派发为红）").isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
    }
}
