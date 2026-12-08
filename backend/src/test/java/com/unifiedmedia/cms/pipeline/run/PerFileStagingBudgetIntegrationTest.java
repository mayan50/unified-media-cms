package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FIX-01 复核一轮一段验收：暂存预算按文件粒度（隔离一次性 PG + 受控 LOCAL
 * 存储 + 预算 100 字节 + 关闭联网能力）。
 *
 * <p>反例契约（修前为红）：
 * <ul>
 *   <li>两个各 60 字节文件——旧实现读取段各自归还计数，两件副本可同时占盘
 *       120 超预算；修后第二件在第一件文件级释放前不得开工：挂起期间实测
 *       staging 目录恰一份副本 60 字节、无第二件任务行。</li>
 *   <li>单个 101 字节文件——旧实现永远排队等空位：无任务行、批次永不收口；
 *       修后立即建行 FAILED＋可操作提示，60 字节兄弟件照常 SUCCESS。</li>
 * </ul>
 * 断言对象为实际落盘文件数、实际占用字节与任务终态，非调度器内部计数。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=PerFileStagingBudgetIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class PerFileStagingBudgetIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "staging_budget_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("staging-budget-it-");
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
        registry.add("cms.schedule.staging-budget-bytes",()->"100");
        registry.add("cms.organizer.automation-enabled",()->"false");
        registry.add("cms.conversions.refresh.enabled",()->"false");
        registry.add("cms.covers.refresh.enabled",()->"false");
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired PipelineRunCancellationService cancellationService;
    // 复核五轮组2：spy 挂 executeAsync 与调度器 cancelPending——在「批次最后一
    // 次检查通过后、超预算件入队前」注入取消并等扫队完成（受控时机）。
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.product.BookTaskExecution bookTasks;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.pipeline.schedule.ThreeQueueWorkScheduler queueScheduler;
    @Autowired com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporary;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskInformationStage information;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.pipeline.engine.JobSourceScanner sourceScanner;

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
                    .name("IT-本地存储-暂存预算").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    /** 处理段门闩：指定文件进入资料读取段即挂起，直到测试放行。 */
    final CountDownLatch firstEntered=new CountDownLatch(1);
    final CountDownLatch firstGate=new CountDownLatch(1);
    volatile String holdFileName;

    private void holdFirstBookInsideProcess(String fileName) throws Exception {
        holdFileName=fileName;
        org.mockito.Mockito.doAnswer(invocation->{
            com.unifiedmedia.cms.pipeline.core.VfsFile file=invocation.getArgument(3);
            if(holdFileName.equals(file.getFileName())){
                firstEntered.countDown();
                if(!firstGate.await(180,TimeUnit.SECONDS))throw new AssertionError("处理段门闩未放行");
            }
            return invocation.callRealMethod();
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 60 字节正文生成器：每份内容互异，避免复用捷径跳过完整链条
     * （同内容第二件会走 REUSED 捷径、不进处理段，门闩夹具将永等）。 */
    private static final java.util.concurrent.atomic.AtomicInteger CONTENT_SEQ=new java.util.concurrent.atomic.AtomicInteger();
    private static String sixtyBytes(){
        var marks="一二三四五六七八九十甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥".toCharArray();
        int seq=CONTENT_SEQ.getAndIncrement();
        return "第"+marks[seq%marks.length]+"章  开始\n独立的短篇正文。\n"
                +"第"+marks[(seq+13)%marks.length]+"章 结束\n";
    }
    /** 101 字节正文：60 字节基底＋13 个汉字＋空格换行（39+1+1=41 字节）。 */
    private static String hundredOne(String base){return base+"额外补充一行内容说明如下完 \n";}
    /** 33 字节正文（复核五轮组2 占位件）：三件合计 99 ≤ 预算 100——全部可同时
     *  准入占满 READ 位；marks 轮转保证内容互异（不走 REUSED 捷径）。 */
    private static String thirtyThreeBytes(){
        var marks="子丑寅卯辰巳午未申酉戌亥".toCharArray();
        int seq=CONTENT_SEQ.getAndIncrement();
        return "第"+marks[seq%marks.length]+"章 开始\n短文。\n续读";
    }

    private PipelineRun parallelBatch(String... contents) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var selected=new java.util.ArrayList<String>();
        for(int i=0;i<contents.length;i++){
            Path file=directory.resolve("book-"+(i+1)+".txt");
            Files.writeString(file,contents[i]);selected.add(file.toString());
        }
        // 内容字节数自检：预算断言依赖精确大小。
        assertThat(Files.size(directory.resolve("book-1.txt"))).isEqualTo((long)contents[0].getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        if(contents.length>1)assertThat(Files.size(directory.resolve("book-2.txt")))
                .isEqualTo((long)contents[1].getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),selected));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        return runRepository.saveAndFlush(run);
    }

    /** staging 目录实测快照：实际落盘的输入副本份数与字节。 */
    private record StagingSnapshot(int files,long bytes) {}

    private StagingSnapshot stagingSnapshot() {
        var dir=fixtureRoot.resolve("resources").resolve("staging");
        if(!Files.isDirectory(dir))return new StagingSnapshot(0,0L);
        int files=0;long bytes=0;
        try(var stream=Files.list(dir)){
            for(var path:stream.toList()){
                if(Files.isRegularFile(path)){files++;bytes+=Files.size(path);}
            }
        }catch(java.io.IOException failure){throw new IllegalStateException("无法读取暂存目录",failure);}
        return new StagingSnapshot(files,bytes);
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

    @Test void sixtyBytePairKeepsActualDiskWithinBudgetAndSerializes() throws Exception {
        // 一段反例（预算 100、两个各 60 字节件）：第一本处理段挂起期间，
        // 第二本必须尚未开工——实测 staging 恰一份 60 字节副本、无第二件任务行。
        // 修前读取段各自归还计数：两件同时占盘 120 且第二件已有任务行（红）。
        holdFirstBookInsideProcess("book-1.txt");
        var run=parallelBatch(sixtyBytes(),sixtyBytes());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(firstEntered.await(20,TimeUnit.SECONDS)).as("第一本应进入处理段").isTrue();
            var snapshot=stagingSnapshot();
            assertThat(snapshot.files()).as("挂起期间实际暂存副本份数").isEqualTo(1);
            assertThat(snapshot.bytes()).as("挂起期间实际占盘字节").isEqualTo(60L);
            var rows=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).getFilePath()).endsWith("book-1.txt");
            assertThat(rows.get(0).getStatus()).isEqualTo("RUNNING");
        } finally {
            firstGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        // 第一件文件级释放后第二件获准入：两件先后走完，副本全部释放。
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",10_000,"SUCCESS").getContentVersionId()).isNotNull();
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",10_000,"SUCCESS").getContentVersionId()).isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(stagingSnapshot().files()).as("收口后输入副本应全部释放").isZero();
    }

    @Test void oversizeFileGetsDefiniteFailedRowAndSiblingContinues() throws Exception {
        // 一段反例（预算 100、单 101 字节件）：修前该件永远排队等空位——
        // 无任务行、批次永不收口（join 超时为红）；修后批次自行在期限内收口，
        // 101 字节件建行 FAILED＋可操作提示，60 字节兄弟件照常 SUCCESS。
        var run=parallelBatch(hundredOne(sixtyBytes()),sixtyBytes());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var oversize=awaitTaskStatus(run.getId(),"book-1.txt",5_000,"FAILED");
        assertThat(oversize.getErrorMessage())
                .contains("文件大小 101 字节")
                .contains("超过整理暂存预算上限");
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(stagingSnapshot().files()).as("收口后输入副本应全部释放").isZero();
    }

    @Test void scanModeBatchFreezesCompletePlannedInputsForDisplayAndTracking() throws Exception {
        // 一段配套：目录扫描批次派发前固化完整输入清单（product.plannedInputs，
        // 与显式选择清单同构）——批次按额度逐步派发、任务行陆续建立，
        // 计划清单完整保留供展示与追踪（修前扫描批次无任何计划清单为红）。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        Files.writeString(directory.resolve("book-1.txt"),sixtyBytes());
        Files.writeString(directory.resolve("book-2.txt"),sixtyBytes());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),null));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        runRepository.saveAndFlush(run);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(run.getId(),"book-1.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",5_000,"SUCCESS").getContentVersionId()).isNotNull();
        var planned=runRepository.findById(run.getId()).orElseThrow()
                .getJobConfigsSnapshot().get("product.plannedInputs");
        assertThat(planned).as("扫描批次应固化完整计划输入清单").isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        var entries=(List<Map<String,Object>>)planned;
        assertThat(entries).hasSize(2);
        assertThat(entries).allSatisfy(entry->{
            assertThat(entry.get("name")).isIn("book-1.txt","book-2.txt");
            assertThat(((Number)entry.get("size")).longValue()).isEqualTo(60L);
            assertThat(entry.get("format")).isEqualTo("TXT");
        });
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test void grownAfterScanFileRefusedBeforeCopyWithClearReasonSiblingContinues() throws Exception {
        // FIX-01 复核二轮反例（预算 100、扫描后增长）：选择清单冻结 60 字节后、
        // 执行前文件增长到 101——修前已知大小件从不复验实际字节：副本照写、
        // 任务 SUCCESS（红）；修后准入按 60 计入，副本落盘前按真实 101 补计
        // 核验失败 → 建行 FAILED＋可操作提示，兄弟件照常 SUCCESS，收口后
        // staging 无任何残留副本（副本根本没写）。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var base=sixtyBytes();
        var selected=new java.util.ArrayList<String>();
        for(int i=1;i<=2;i++) {
            Path file=directory.resolve("book-"+i+".txt");
            Files.writeString(file,i==1?base:sixtyBytes());
            selected.add(file.toString());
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
        runRepository.saveAndFlush(run);
        // 选择清单已按 60 字节冻结：执行前把第一本扩到 101 字节。
        Files.writeString(directory.resolve("book-1.txt"),hundredOne(base));
        assertThat(Files.size(directory.resolve("book-1.txt"))).isEqualTo(101L);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var oversize=awaitTaskStatus(run.getId(),"book-1.txt",10_000,"FAILED");
        assertThat(oversize.getErrorMessage())
                .contains("文件实际大小 101 字节")
                .contains("整理暂存计入超出预算上限");
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",10_000,"SUCCESS").getContentVersionId()).isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(stagingSnapshot().files()).as("拒绝发生在副本落盘之前，无残留").isZero();
    }

    @Test void cancelDuringScanWindowPreservesCancellationAndSkipsDispatch() throws Exception {
        // FIX-01 复核二轮反例（扫描结束取消窗口）：目录扫描进行中提交取消——
        // 扫描结束后不得把扫描前领取的陈旧 Run 整行写回（修前 saveAndFlush 把
        // CANCELLING 覆盖回 RUNNING、取消时间被抹，取消守卫读到被覆写的
        // RUNNING 照常派发全部文件为红）；修后固化清单只改快照字段，取消意图
        // 与取消时间保留、无任何后续派发、Run 最终 CANCELLED。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        Files.writeString(directory.resolve("book-1.txt"),sixtyBytes());
        Files.writeString(directory.resolve("book-2.txt"),sixtyBytes());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),null));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        runRepository.saveAndFlush(run);
        var scanEntered=new CountDownLatch(1);
        var scanGate=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation->{
            scanEntered.countDown();
            if(!scanGate.await(180,TimeUnit.SECONDS))throw new AssertionError("扫描门闩未放行");
            return invocation.callRealMethod();
        }).when(sourceScanner).scanFiles(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        java.time.LocalDateTime cancelRequestedAt=null;
        try {
            assertThat(scanEntered.await(20,TimeUnit.SECONDS)).as("扫描应已开始（Run 已领取）").isTrue();
            var result=cancellationService.cancel(run.getId(),"扫描窗口取消");
            assertThat(result.isTransitioned()).isTrue();
            var cancelling=runRepository.findById(run.getId()).orElseThrow();
            assertThat(cancelling.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            cancelRequestedAt=cancelling.getCancelRequestedAt();
            assertThat(cancelRequestedAt).isNotNull();
            scanGate.countDown();
            future.get(60,TimeUnit.SECONDS);
        } finally {
            scanGate.countDown();
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getCancelRequestedAt()).as("取消时间必须原样保留").isEqualTo(cancelRequestedAt);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                .as("取消后不得有任何文件派发（任务行零）").isEmpty();
    }

    // ===== FIX-01 复核三轮：冻结窗口取消（第二次读取与落库之间）的受控挂钩 =====
    // @SpyBean 对 JDK 代理仓储的 callRealMethod 抛「Cannot call abstract real
    // method」，无法透传真实落库（首轮夹具因此假绿，已勘误）；改用 @Primary
    // 动态代理包装真实仓储：除挂钩方法外全部反射透传（事务语义在真实代理内，
    // 不受影响），未布防时行为与原仓储无差别。
    static final java.util.concurrent.atomic.AtomicBoolean freezeHookArmed=new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicReference<java.time.LocalDateTime> freezeCancelAt=new java.util.concurrent.atomic.AtomicReference<>();
    static final java.util.concurrent.atomic.AtomicReference<UUID> freezeRunId=new java.util.concurrent.atomic.AtomicReference<>();

    // ===== FIX-01 复核三轮 4a：输入副本清理失败的确定性挂钩 =====
    // 布防后首个「暂存根内 60 字节普通文件」的 releaseFile 调用被换成
    // 「删除失败」夹具（文件换成含占位的目录，safeRegularFile 不通过、
    // 登记保留可重试）；未布防时全部透传，与原仓储／临时服务无差别。
    static final java.util.concurrent.atomic.AtomicBoolean cleanupSabotageArmed=new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicReference<java.nio.file.Path> sabotagedCopy=new java.util.concurrent.atomic.AtomicReference<>();
    // 「capture 挂起前窗口」夹具（FIX-01 复核四轮 2a）：createStagingFile 落盘后
    // 把来源文件改写成更短内容（after 校验 size≠before 触发「来源在读取时发生
    // 变化」，副本已写盘）；首个 releaseFile 命中即把副本换成目录＋占位（清理
    // 失败可重试）。未布防时全部透传，与原服务无差别。
    static final java.util.concurrent.atomic.AtomicBoolean captureShrinkArmed=new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicBoolean captureSwapArmed=new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicReference<java.nio.file.Path> captureSourceToShrink=new java.util.concurrent.atomic.AtomicReference<>();
    static final java.util.concurrent.atomic.AtomicReference<java.nio.file.Path> captureSabotagedCopy=new java.util.concurrent.atomic.AtomicReference<>();

    // 「READ 占位」夹具（复核五轮组2）：布防后每次 createStagingFile 先登记再在
    // 门闩上挂起——供另一 Run 的三件真实占满全部 READ 位（33×3=99≤预算 100，
    // 准入不受预算阻拦）。未布防时行为与原服务无差别。
    static final java.util.concurrent.atomic.AtomicBoolean stagingHoldArmed=new java.util.concurrent.atomic.AtomicBoolean();
    static final CountDownLatch stagingHoldEntered=new CountDownLatch(3);
    static final CountDownLatch stagingHoldGate=new CountDownLatch(1);

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class CleanupSabotageTemporaryFileConfiguration {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        static com.unifiedmedia.cms.pipeline.spi.TemporaryFileService cleanupSabotageTemporaryFileService(
                @org.springframework.beans.factory.annotation.Qualifier("filesystemTemporaryFileService")
                com.unifiedmedia.cms.pipeline.spi.TemporaryFileService real) {
            var stagingRoot=fixtureRoot.resolve("resources").resolve("staging");
            return (com.unifiedmedia.cms.pipeline.spi.TemporaryFileService)java.lang.reflect.Proxy.newProxyInstance(
                    com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class.getClassLoader(),
                    new Class<?>[]{com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class},
                    (proxy,method,args)->{
                        if(cleanupSabotageArmed.get()&&"releaseFile".equals(method.getName())
                                &&args!=null&&args.length==1&&args[0] instanceof java.nio.file.Path path
                                &&path.getParent()!=null&&path.getParent().equals(stagingRoot.toRealPath())
                                &&java.nio.file.Files.isRegularFile(path)
                                &&java.nio.file.Files.size(path)==60L) {
                            // 首个命中即消费布防：普通文件换成目录＋占位——真实
                            // releaseFile 的 safeRegularFile 不通过、登记保留可重试。
                            java.nio.file.Files.delete(path);
                            java.nio.file.Files.createDirectories(path);
                            java.nio.file.Files.writeString(path.resolve("junk"),"fixture 清理失败占位");
                            sabotagedCopy.set(path);
                            cleanupSabotageArmed.set(false);
                        }
                        if(stagingHoldArmed.get()&&"createStagingFile".equals(method.getName())) {
                            // 复核五轮组2：登记后挂起——挂住的是 capture 内的真实
                            // READ work（此时任务行已建、输入副本尚未落盘）。
                            stagingHoldEntered.countDown();
                            if(!stagingHoldGate.await(180,TimeUnit.SECONDS))throw new AssertionError("READ 占位门闩未放行");
                        }
                        if(captureShrinkArmed.get()&&"createStagingFile".equals(method.getName())
                                &&captureSourceToShrink.get()!=null) {
                            // 副本路径已由真实服务创建：此刻改写来源为更短内容——
                            // capture 的 after 校验（size≠before）将在副本写盘完成后
                            // 抛「来源在读取时发生变化」（失败先于 Captured 返回）。
                            var created=(java.nio.file.Path)method.invoke(real,args);
                            java.nio.file.Files.writeString(captureSourceToShrink.get(),"缩");
                            captureSourceToShrink.set(null);
                            return created;
                        }
                        if(captureSwapArmed.get()&&"releaseFile".equals(method.getName())
                                &&args!=null&&args.length==1&&args[0] instanceof java.nio.file.Path path
                                &&path.getParent()!=null&&path.getParent().equals(stagingRoot.toRealPath())
                                &&java.nio.file.Files.isRegularFile(path)) {
                            // 首个命中即消费布防：任意大小的副本换成目录＋占位。
                            java.nio.file.Files.delete(path);
                            java.nio.file.Files.createDirectories(path);
                            java.nio.file.Files.writeString(path.resolve("junk"),"fixture 清理失败占位");
                            captureSabotagedCopy.set(path);
                            captureSwapArmed.set(false);
                        }
                        try { return method.invoke(real,args); }
                        catch(java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    });
        }
    }

    private static boolean freezeHookMatches(String methodName,Object[] args) {
        if(!freezeHookArmed.get()||freezeRunId.get()==null)return false;
        // 修前入口＝saveAndFlush(整行)；修后入口＝updateJobConfigsSnapshotById(字段级)。
        // 两个名字都挂：修前红、修后绿走同一断言，布防期间只对目标 Run 生效。
        if("saveAndFlush".equals(methodName)) {
            return args!=null&&args.length==1&&args[0] instanceof PipelineRun row
                    &&freezeRunId.get().equals(row.getId())
                    &&row.getJobConfigsSnapshot()!=null
                    &&row.getJobConfigsSnapshot().containsKey(
                    com.unifiedmedia.cms.product.SelectedOrganizerInputs.PLANNED_KEY);
        }
        if("updateJobConfigsSnapshotById".equals(methodName)) {
            // 修后入口＝字段级更新（id＋快照＋时刻）：同一窗口照旧注入取消。
            return args!=null&&args.length==3&&freezeRunId.get().equals(args[0])
                    &&args[1] instanceof Map snapshot
                    &&snapshot.containsKey(
                    com.unifiedmedia.cms.product.SelectedOrganizerInputs.PLANNED_KEY);
        }
        return false;
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class FreezeHookRepositoryConfiguration {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        static PipelineRunRepository freezeHookedPipelineRunRepository(
                @org.springframework.beans.factory.annotation.Qualifier("pipelineRunRepository")
                PipelineRunRepository real,
                org.springframework.beans.factory.ObjectProvider<PipelineRunCancellationService> cancellations) {
            // 真实仓储按名注入（@Primary 包装自身在创建中，按类型解析会有歧义）；
            // 取消服务经 ObjectProvider 延迟到挂钩触发时解析，规避创建期依赖环。
            return (PipelineRunRepository)java.lang.reflect.Proxy.newProxyInstance(
                    PipelineRunRepository.class.getClassLoader(),
                    new Class<?>[]{PipelineRunRepository.class},
                    (proxy,method,args)->{
                        if(freezeHookMatches(method.getName(),args)&&freezeHookArmed.compareAndSet(true,false)) {
                            // 真实落库之前＝冻结块第二次读取与落库之间的精确窗口；
                            // 布防单次消费：终态收敛若再经同方法不得重复取消。
                            var result=cancellations.getObject()
                                    .cancel(freezeRunId.get(),"冻结窗口取消");
                            if(!result.isTransitioned())
                                throw new IllegalStateException("冻结窗口取消未生效");
                            freezeCancelAt.set(result.getCancelRequestedAt());
                        }
                        try { return method.invoke(real,args); }
                        catch(java.lang.reflect.InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
        }
    }

    @Test void cancelBetweenPlanFreezeReadAndWritePreservesCancellationAndSkipsDispatch() throws Exception {
        // FIX-01 复核三轮反例（Codex 实测边界）：取消恰好落在冻结块「第二次读取」
        // 与「落库」之间——此时读到的整行仍是 RUNNING／无取消时间。修前
        // saveAndFlush 整行合并（Hibernate 默认 UPDATE 携带全部列）把已提交的
        // CANCELLING／取消时间以陈旧值覆写回 RUNNING／null：取消被整体抹掉、
        // 取消守卫照常放行派发全部文件为红。修后固化清单改为字段级更新
        // （只写 job_configs_snapshot＋updated_at），取消意图与取消时间原样保留、
        // 无任何后续派发、Run 最终 CANCELLED、执行权释放、暂存无残留。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        Files.writeString(directory.resolve("book-1.txt"),sixtyBytes());
        Files.writeString(directory.resolve("book-2.txt"),sixtyBytes());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),null));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        runRepository.saveAndFlush(run);
        freezeRunId.set(run.getId());
        freezeHookArmed.set(true);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            future.get(60,TimeUnit.SECONDS);
        } finally {
            freezeHookArmed.set(false);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        // 钩子在真实落库前已提交取消（freezeCancelAt 已捕获取消时刻），
        // 断言对象为执行结束后的最终行——修前整行覆写即在此暴露。
        assertThat(freezeCancelAt.get()).as("钩子未触发即夹具失效").isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus())
                .as("Run 必须收敛 CANCELLED（修前覆写回 RUNNING 后照常跑完为红）")
                .isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getCancelRequestedAt())
                .as("冻结写入不得覆写已提交的取消时间（修前抹成 null 为红）")
                .isEqualTo(freezeCancelAt.get());
        assertThat(saved.getExecutionOwner()).as("执行权释放").isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                .as("取消落在冻结窗口内：不得有任何文件派发（任务行零）").isEmpty();
        assertThat(stagingSnapshot().files()).as("已领取文件的工作副本按既有规则清理").isZero();
    }

    @Test void cleanupFailureHoldsStagingQuotaUntilRetryReturnsItExactlyOnce() throws Exception {
        // FIX-01 复核三轮 4a 反例（Codex）：book-1 输入副本清理失败（删除不动）——
        // 修前清理失败只记日志、额度照常归还：book-2 即刻准入，第二份 60 字节
        // 副本落盘，实盘推到 120 超过预算 100 为红。修后：清理失败保留额度、
        // 登记欠账；book-2 留队不开工（零任务行）；副本修复后欠账重试归还
        // 且仅一次，book-2 获准入走完，最终副本全部清理。
        var run=parallelBatch(sixtyBytes(),sixtyBytes());
        cleanupSabotageArmed.set(true);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            assertThat(awaitTaskStatus(run.getId(),"book-1.txt",20_000,"SUCCESS").getContentVersionId())
                    .as("book-1 正常走完（清理失败不回溯任务结果）").isNotNull();
            // book-1 副本清理在链尾失败（夹具已把副本换成不可删目录）：
            // 欠账未清期间 book-2 不得准入——修前额度照常归还、第二件即刻
            // 开工并建任务行（红）。
            long deadline=System.currentTimeMillis()+3_000;
            while(System.currentTimeMillis()<deadline)Thread.sleep(100);
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                    .as("清理失败欠账未清：第二件不得准入（修前即刻开工即红）")
                    .hasSize(1);
            // 副本未修复：重试不得归还。
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("副本未修复时重试不归还额度").isZero();
            // 修复副本（目录换回普通文件）后重试：归还恰一条，重复重试不再归还。
            var path=sabotagedCopy.get();
            assertThat(path).as("夹具必须已命中并替换副本").isNotNull();
            try(var stream=java.nio.file.Files.walk(path)) {
                for(var item:stream.sorted(java.util.Comparator.reverseOrder()).toList())
                    java.nio.file.Files.deleteIfExists(item);
            }
            java.nio.file.Files.writeString(path,sixtyBytes());
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("修复后欠账重试归还恰一条").isEqualTo(1);
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("重复重试不得二次归还").isZero();
        } finally {
            cleanupSabotageArmed.set(false);
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",20_000,"SUCCESS").getContentVersionId())
                .as("额度归还后等待件获准入并走完").isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(stagingSnapshot().files()).as("副本最终全部清理").isZero();
    }

    @Test void overBudgetFileInCancelledScanBatchNeverDispatchesAndConvergesCleanly() throws Exception {
        // FIX-01 复核四轮（超预算×取消组合）：批次含 101 字节超预算件——取消
        // 先于任何文件入队（含超预算件的快支路提交）落地时，超预算件同样走
        // 共同取消检查：不得建 FAILED 行、不得派发任何文件、Run 按既有规则
        // 收敛 CANCELLED 且取消时间原样保留（修前若有任一支路绕过取消检查，
        // 本用例在任务行或终态处红）。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        Files.writeString(directory.resolve("book-1.txt"),hundredOne(sixtyBytes()));
        Files.writeString(directory.resolve("book-2.txt"),sixtyBytes());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),null));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        runRepository.saveAndFlush(run);
        var scanEntered=new CountDownLatch(1);
        var scanGate=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation->{
            scanEntered.countDown();
            if(!scanGate.await(180,TimeUnit.SECONDS))throw new AssertionError("扫描门闩未放行");
            return invocation.callRealMethod();
        }).when(sourceScanner).scanFiles(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        java.time.LocalDateTime cancelRequestedAt=null;
        try {
            assertThat(scanEntered.await(20,TimeUnit.SECONDS)).as("扫描应已开始").isTrue();
            var result=cancellationService.cancel(run.getId(),"超预算批次扫描窗口取消");
            assertThat(result.isTransitioned()).isTrue();
            cancelRequestedAt=runRepository.findById(run.getId()).orElseThrow().getCancelRequestedAt();
            assertThat(cancelRequestedAt).isNotNull();
            scanGate.countDown();
            future.get(60,TimeUnit.SECONDS);
        } finally {
            scanGate.countDown();
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getCancelRequestedAt()).as("取消时间原样保留").isEqualTo(cancelRequestedAt);
        assertThat(saved.getExecutionOwner()).isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                .as("取消先于入队：超预算件不得建 FAILED 行、任何文件不得派发").isEmpty();
        assertThat(stagingSnapshot().files()).as("无任何输入副本落盘").isZero();
    }

    @Test void cancelWhileProcessHoldsWorkFilesCleansUpWithoutWaitingForRemoteQuota() throws Exception {
        // FIX-01 复核四轮（PROCESS 产工作文件、WRITE 提交前取消）：book-1 在
        // 处理段挂起且已登记工作文件（含输入副本与真实 workspace 文件）时提交
        // 取消——修后按既有规则收口：任务行 CANCELLED、正文未登记发布
        // （contentVersionId null）、输入副本与工作文件全部清理、Run CANCELLED
        // 释放执行权；收口不等任何远端额度（本夹具为 LOCAL 零远端额度，
        // 「不等其他 Run 放行」由 TwoRunCancelConvergence 独立锁定）。
        // 待裁决／可重试件保留成果的原规则不因取消清理改动：PENDING_ARBITRATION
        // 不在释放集合内（sliding-window 裁决用例已锁定）。
        holdFirstBookInsideProcess("book-1.txt");
        var run=parallelBatch(sixtyBytes());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        Path workFile=null;
        java.time.LocalDateTime cancelRequestedAt=null;
        try {
            assertThat(firstEntered.await(20,TimeUnit.SECONDS)).as("book-1 应进入处理段").isTrue();
            var task=awaitTaskStatus(run.getId(),"book-1.txt",20_000,"RUNNING");
            // 受管工作文件在挂起期间真实存在（真实临时服务登记）。
            workFile=temporary.createWorkspaceFile(task.getId(),"fixture-work-file.txt");
            Files.writeString(workFile,"处理段期间产生的工作文件");
            assertThat(Files.exists(workFile)).isTrue();
            assertThat(stagingSnapshot().files()).as("挂起期间输入副本占盘").isEqualTo(1);
            var result=cancellationService.cancel(run.getId(),"处理段取消");
            assertThat(result.isTransitioned()).isTrue();
            cancelRequestedAt=runRepository.findById(run.getId()).orElseThrow().getCancelRequestedAt();
        } finally {
            firstGate.countDown();
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var cancelled=awaitTaskStatus(run.getId(),"book-1.txt",10_000,"CANCELLED");
        assertThat(cancelled.getContentVersionId())
                .as("WRITE 未提交：取消后不得登记发布内容").isNull();
        assertThat(Files.exists(workFile)).as("已取消任务的工作文件必须清理").isFalse();
        assertThat(stagingSnapshot().files()).as("已取消任务的输入副本必须释放").isZero();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getCancelRequestedAt()).as("取消时间原样保留").isEqualTo(cancelRequestedAt);
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void captureFailureCleanupDebtHoldsQuotaUntilRetryReturnsItExactlyOnce() throws Exception {
        // FIX-01 复核四轮 2a 反例：capture 在 Captured 返回前失败（夹具在副本
        // 落盘后改写来源触发「来源在读取时发生变化」），且该失败副本的清理也
        // 失败（夹具把副本换成不可删目录）——修前 capture 的失败收口忽略
        // release 结果、额度照常随收口归还：副本仍实占盘，book-2 即刻准入，
        // 实盘推过预算为红。修后：清理失败即向调用方上报欠账（与链尾清理失败
        // 同规则），额度保留待清理重试成功后归还且仅一次；book-2 留队不开工
        // （零任务行），副本修复后重试归还，book-2 获准入走完。
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var source=directory.resolve("book-1.txt");
        Files.writeString(source,sixtyBytes());
        Files.writeString(directory.resolve("book-2.txt"),sixtyBytes());
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),List.of(source.toString(),directory.resolve("book-2.txt").toString())));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        runRepository.saveAndFlush(run);
        captureShrinkArmed.set(true);
        captureSwapArmed.set(true);
        captureSourceToShrink.set(source);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        try {
            var failed=awaitTaskStatus(run.getId(),"book-1.txt",20_000,"FAILED");
            assertThat(failed.getErrorMessage())
                    .as("失败先于 Captured 返回：来源变化收口为 FAILED")
                    .contains("来源在读取时发生变化");
            // 欠账未清期间 book-2 不得准入——修前额度照常归还、book-2 即刻
            // 开工并建任务行（红）。
            long deadline=System.currentTimeMillis()+3_000;
            while(System.currentTimeMillis()<deadline)Thread.sleep(100);
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                    .as("capture 清理欠账未清：第二件不得准入（修前即刻开工即红）")
                    .hasSize(1);
            // 副本未修复：重试不得归还。
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("副本未修复时重试不归还额度").isZero();
            // 修复副本（目录换回普通文件）后重试：归还恰一条，重复重试不再归还。
            var path=captureSabotagedCopy.get();
            assertThat(path).as("夹具必须已命中并替换副本").isNotNull();
            try(var stream=java.nio.file.Files.walk(path)) {
                for(var item:stream.sorted(java.util.Comparator.reverseOrder()).toList())
                    java.nio.file.Files.deleteIfExists(item);
            }
            java.nio.file.Files.writeString(path,sixtyBytes());
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("修复后欠账重试归还恰一条").isEqualTo(1);
            assertThat(bookTasks.retryStagingCleanupDebt())
                    .as("重复重试不得二次归还").isZero();
        } finally {
            captureShrinkArmed.set(false);
            captureSwapArmed.set(false);
            captureSourceToShrink.set(null);
            future.get(60,TimeUnit.SECONDS);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(run.getId(),"book-2.txt",20_000,"SUCCESS").getContentVersionId())
                .as("额度归还后等待件获准入并走完").isNotNull();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getExecutionOwner()).as("执行权释放").isNull();
        assertThat(stagingSnapshot().files()).as("副本最终全部清理").isZero();
    }

    @Test void cancelSweepBetweenLastCheckAndOverBudgetEnqueueConvergesWhileAnotherRunHoldsAllReadSlots() throws Exception {
        // 复核五轮组2反例（取消交接）：批次最后一次取消检查通过后、超预算件入队
        // 前，取消已提交并完成扫队。修前 executeAsync 的超预算快路径提交前后
        // <b>零取消检查</b>（submitStage 有「提交前直查＋提交后复验扫除」，快路径
        // 一概没有）：该件在扫队之后才入队——此后本 Run 无任何新提交、无人手动
        // 调用准入，再没有任何一次 cancelPending 能扫到它；READ 位又被另一 Run
        // 的三件占满 → 该 work 永久排队，finally 的 awaitBookFiles 挂死，原 Run
        // 无法收敛。修后快路径与 submitStage 同规则：提交前直查（取消已生效即
        // 以取消异常失败）、提交后复验（已入队即按组扫除幂等收口）。
        stagingHoldArmed.set(true);
        // Run B 先行：三本 33 字节件在输入固化（createStagingFile）处挂起，
        // 占满全部三个 READ 位（99 ≤ 预算 100，准入不受预算阻拦）。
        var runB=parallelBatch(thirtyThreeBytes(),thirtyThreeBytes(),thirtyThreeBytes());
        var executorB=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureB=executorB.submit(()->jobService.executeRun(runB.getId()));
        // 先等 Run B 三件真实占满全部 READ 位，再启动 Run A——否则 Run A 的
        // 正常件可能抢先占走一个位，占位交错即失真。
        assertThat(stagingHoldEntered.await(20,TimeUnit.SECONDS))
                .as("Run B 三件应先占满全部 READ 位").isTrue();
        // Run A 后行：book-1 正常 33 字节（入队即被 READ 位与预算挡住），
        // book-2 为 101 字节超预算件（走 executeAsync 快路径）。
        var runA=parallelBatch(thirtyThreeBytes(),hundredOne(sixtyBytes()));
        var holdA=new java.util.concurrent.atomic.AtomicBoolean(true);
        var sweepDone=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation->{
            var file=invocation.getArgument(3,com.unifiedmedia.cms.pipeline.core.VfsFile.class);
            if(file.getSize()!=null&&file.getSize()>100
                    &&holdA.compareAndSet(true,false)){
                // 「批次最后一次检查已通过（本夹具在检查之后的 executeAsync 入口
                // 注入取消）：先确认另一 Run 三件全部占位，再提交取消并等按组
                // 扫队真正完成——此刻才返回真实方法，超预算件随即入队。」
                if(!stagingHoldEntered.await(60,TimeUnit.SECONDS))
                    throw new AssertionError("另一 Run 应先占满全部 READ 位");
                var result=cancellationService.cancel(runA.getId(),"超预算件入队前取消");
                assertThat(result.isTransitioned()).as("取消应完成状态迁移").isTrue();
                if(!sweepDone.await(60,TimeUnit.SECONDS))
                    throw new AssertionError("按组扫队必须完成后才放行超预算件入队");
            }
            return invocation.callRealMethod();
        }).when(bookTasks).executeAsync(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doAnswer(invocation->{
            Object outcome=invocation.callRealMethod();
            if(runA.getId().equals(invocation.getArgument(0)))sweepDone.countDown();
            return outcome;
        }).when(queueScheduler).cancelPending(org.mockito.ArgumentMatchers.any());
        var executorA=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureA=executorA.submit(()->jobService.executeRun(runA.getId()));
        try {
            // 修前红：超预算件入队后无人再扫（无新提交、无手动准入）而 READ 位
            // 全被 Run B 占住 → work 永久排队、awaitBookFiles 挂死，原 Run
            // 无法收敛（future 超时未完成为红）。
            futureA.get(20,TimeUnit.SECONDS);
            // Run B 仍占位：三件此刻全部 RUNNING（占位门闩未放行）。
            var rowsB=taskRepository.findByRunIdOrderByCreatedAtAsc(runB.getId());
            long deadline=System.currentTimeMillis()+10_000;
            while(rowsB.size()<3&&System.currentTimeMillis()<deadline){
                Thread.sleep(100);
                rowsB=taskRepository.findByRunIdOrderByCreatedAtAsc(runB.getId());
            }
            assertThat(rowsB).as("占位 Run 三件任务行").hasSize(3);
            assertThat(rowsB).as("原 Run 收敛时占位 Run 仍全部 RUNNING（占位未被任何清理误放）")
                    .allMatch(row->"RUNNING".equals(row.getStatus()));
            // 原 Run 收敛：book-1 排队件已被扫队清除（取消优先不建行），
            // 超预算件不建 FAILED 行——任务行零。
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runA.getId()))
                    .as("取消先于建行：超预算件不得建 FAILED 行").isEmpty();
            var savedA=runRepository.findById(runA.getId()).orElseThrow();
            assertThat(savedA.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            assertThat(savedA.getCancelRequestedAt()).isNotNull();
        } finally {
            stagingHoldArmed.set(false);
            stagingHoldGate.countDown();
            futureA.get(60,TimeUnit.SECONDS);
            futureB.get(60,TimeUnit.SECONDS);
            executorA.shutdownNow();executorA.awaitTermination(20,TimeUnit.SECONDS);
            executorB.shutdownNow();executorB.awaitTermination(20,TimeUnit.SECONDS);
        }
        // 放行后占位 Run 照常走完：占位只是夹具挂起，不是任何泄漏。
        var savedB=runRepository.findById(runB.getId()).orElseThrow();
        assertThat(savedB.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(stagingSnapshot().files()).as("收口后输入副本应全部释放").isZero();
    }

    @Test void cancelAfterProcessReturnsBeforeWriteSubmittedCleansWorkFiles() throws Exception {
        // FIX-01 复核六轮组3反例：门闩放在 PROCESS 阶段成功返回以后、WRITE 阶段提交前。
        // 先确认工作文件真实存在，再提交取消。第五轮 whenComplete 先调 releaseStaged
        // （此时 staged.terminal 仍为 null，跳过 releaseWorkspace），后调 convergeChainFailure
        // 写 CANCELLED 且不清理工作文件 → 遗留工作文件（红）。
        // 修后先确定终态再执行清理：任务 CANCELLED、WRITE 闭包零执行、工作文件清除、执行权释放。
        var run=parallelBatch(sixtyBytes());
        var processReturned=new CountDownLatch(1);
        var allowWriteHandoff=new CountDownLatch(1);
        var writeSubmissions=new java.util.concurrent.atomic.AtomicInteger();
        var writeClosures=new java.util.concurrent.atomic.AtomicInteger();
        var wrappedRequests=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<com.unifiedmedia.cms.pipeline.schedule.WorkRequest<?>,Boolean>());
        org.mockito.Mockito.doAnswer(invocation->{
            @SuppressWarnings("unchecked")
            var req=(com.unifiedmedia.cms.pipeline.schedule.WorkRequest<Object>)invocation.getArgument(0);
            if(wrappedRequests.contains(req))return invocation.callRealMethod();
            if(run.getId().equals(req.group())
                    &&req.category()==com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category.PROCESS) {
                var wrapped=new com.unifiedmedia.cms.pipeline.schedule.WorkRequest<Object>(
                        req.group(),req.taskId(),req.category(),req.resources(),req.stagedBytes(),()->{
                    // 先完整跑完真实 runProcess 并拿到返回结果（Saved），再卡住交接门闩。
                    Object outcome=req.execution().call();
                    processReturned.countDown();
                    if(!allowWriteHandoff.await(60,TimeUnit.SECONDS))
                        throw new AssertionError("PROCESS 返回后交接门闩未放行");
                    return outcome;
                });
                wrappedRequests.add(wrapped);
                return queueScheduler.submit(wrapped);
            }
            if(run.getId().equals(req.group())
                    &&req.category()==com.unifiedmedia.cms.pipeline.schedule.WorkScheduler.Category.WRITE) {
                writeSubmissions.incrementAndGet();
                var wrapped=new com.unifiedmedia.cms.pipeline.schedule.WorkRequest<Object>(
                        req.group(),req.taskId(),req.category(),req.resources(),req.stagedBytes(),()->{
                    writeClosures.incrementAndGet();
                    return req.execution().call();
                });
                wrappedRequests.add(wrapped);
                return queueScheduler.submit(wrapped);
            }
            return invocation.callRealMethod();
        }).when(queueScheduler).submit(org.mockito.ArgumentMatchers.any());
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var future=executor.submit(()->jobService.executeRun(run.getId()));
        Path workFile=null;
        java.time.LocalDateTime cancelRequestedAt=null;
        try {
            assertThat(processReturned.await(30,TimeUnit.SECONDS))
                    .as("PROCESS 阶段必须已成功返回并停在 WRITE 提交前").isTrue();
            var task=awaitTaskStatus(run.getId(),"book-1.txt",10_000,"RUNNING");
            assertThat(writeSubmissions.get()).as("此时 WRITE 尚未提交").isZero();
            // 确认工作文件真实存在（通过正式临时服务登记）。
            workFile=temporary.createWorkspaceFile(task.getId(),"after-process-work.txt");
            Files.writeString(workFile,"处理阶段已返回的工作文件");
            assertThat(Files.exists(workFile)).as("取消前工作文件真实存在").isTrue();
            var result=cancellationService.cancel(run.getId(),"PROCESS返回后WRITE提交前取消");
            assertThat(result.isTransitioned()).isTrue();
            cancelRequestedAt=runRepository.findById(run.getId()).orElseThrow().getCancelRequestedAt();
            allowWriteHandoff.countDown();
            future.get(60,TimeUnit.SECONDS);
        } finally {
            allowWriteHandoff.countDown();
            org.mockito.Mockito.reset(queueScheduler);
            executor.shutdownNow();executor.awaitTermination(20,TimeUnit.SECONDS);
        }
        var cancelled=awaitTaskStatus(run.getId(),"book-1.txt",10_000,"CANCELLED");
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        assertThat(writeSubmissions.get()).as("取消在 WRITE 提交前生效：WRITE 不得提交").isZero();
        assertThat(writeClosures.get()).as("WRITE 闭包必须零执行").isZero();
        assertThat(Files.exists(workFile))
                .as("PROCESS 返回后、WRITE 提交前取消必须清理工作文件（第五轮先清理后写 CANCELLED 导致遗留为红）")
                .isFalse();
        assertThat(stagingSnapshot().files()).as("输入副本必须释放").isZero();
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getCancelRequestedAt()).isEqualTo(cancelRequestedAt);
        assertThat(saved.getExecutionOwner()).as("执行权必须释放").isNull();
    }
}
