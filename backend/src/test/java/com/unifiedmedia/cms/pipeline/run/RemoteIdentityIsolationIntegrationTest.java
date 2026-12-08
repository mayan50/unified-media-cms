package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ListingSample;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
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
import java.util.Objects;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;

/**
 * FIX-01 三段验收：用实际注册表与适配器按真实资源身份隔离远端阻塞
 * （隔离一次性 PG＋真实 115 插件适配器＋受控 MINIO 提供方＋关闭联网能力）。
 *
 * <p>反例契约（修前为红）：
 * <ul>
 *   <li>写入侧——同 115 账号挂两个节点：修前闸门按节点键各记一份额度，
 *       同账号两件并行双倍占写入线程；修后经适配器归并同键串行。受阻 115
 *       期间，同 WRITE 队列的 MINIO 目标先发布。</li>
 *   <li>读取侧——读段修前无来源额度声明：同来源第二件慢下载占读取空位，
 *       本地来源的读取被挡在队外；修后同来源第二件留队列不占线程，
 *       本地读取照常完成。</li>
 * </ul>
 * 调度器全程零厂商认知：身份键由存储适配器出具，闸门只做归并与计数。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=RemoteIdentityIsolationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class RemoteIdentityIsolationIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "identity_isolation_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("identity-isolation-it-");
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

    /** 受控 MINIO 提供方：零网络——列举来自测试注入的清单，读取零拷贝直通本地夹具。 */
    @org.springframework.boot.test.context.TestConfiguration
    static class ControlledMinioConfig {
        @org.springframework.context.annotation.Bean
        StorageAdapter controlledMinioAdapter() { return new ControlledMinioAdapter(); }
    }
    static final AtomicReference<List<VfsFile>> MINIO_SOURCE_FILES=new AtomicReference<>(List.of());
    static final class ControlledMinioAdapter implements StorageAdapter {
        @Override public String supports(){return "MINIO";}
        @Override public ListingSample listFiles(StorageConnection node,String path,long maxEntries){
            return ListingSample.complete(MINIO_SOURCE_FILES.get());
        }
        @Override public Path downloadToSandbox(StorageConnection node,VfsFile file,String taskId){
            // 执行期清单恢复不含 localPath（生产行为：执行必须重新取数）——按远端路径查受控清单。
            return MINIO_SOURCE_FILES.get().stream()
                    .filter(f->Objects.equals(f.getRemotePath(),file.getRemotePath())).findFirst()
                    .map(f->Path.of(f.getLocalPath()))
                    .orElseThrow(()->new IllegalStateException("受控 MINIO 清单缺少 "+file.getRemotePath()));
        }
        @Override public void uploadFromSandbox(StorageConnection node,Path file,String targetPath){}
        @Override public String publishFromSandbox(StorageConnection node,Path file,String targetPath){return targetPath;}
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
    com.unifiedmedia.cms.pipeline.schedule.RemoteTargetWriteGate writeGate;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookTaskPublicationWorkflow publication;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.product.BookSourceSnapshot sources;
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.plugin.Pf4jPluginManager pluginManager;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository sourceArbitrationRepository;

    static UUID localNodeId;
    static UUID n115a;
    static UUID n115b;
    static UUID nMinio;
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
            StorageNode local = StorageNode.builder()
                    .name("IT-本地存储-身份隔离").providerType("LOCAL")
                    .isReadonly(false).connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(local).getId();
            // 同 115 账号两个节点：真实插件适配器从连接配置读取账号身份（零网络）。
            StorageNode first = StorageNode.builder()
                    .name("IT-115-节点A").providerType("CLOUD115")
                    .isReadonly(false).connectionConfig("{\"accountId\":\"1001\"}").build();
            StorageNode second = StorageNode.builder()
                    .name("IT-115-节点B").providerType("CLOUD115")
                    .isReadonly(false).connectionConfig("{\"accountId\":\"1001\"}").build();
            StorageNode minio = StorageNode.builder()
                    .name("IT-MinIO目标").providerType("MINIO")
                    .isReadonly(false).connectionConfig("{}").build();
            n115a = storageNodeRepository.save(first).getId();
            n115b = storageNodeRepository.save(second).getId();
            nMinio = storageNodeRepository.save(minio).getId();
        }
    }

    // 写入闭包夹具：按目标节点计量并发与峰值；首个远端身份闭包挂起占住额度。
    final Map<UUID,AtomicInteger> writeConcurrent=new ConcurrentHashMap<>();
    final Map<UUID,Integer> writePeak=new ConcurrentHashMap<>();
    final AtomicReference<UUID> holdingNode=new AtomicReference<>();
    final CountDownLatch writeEntered=new CountDownLatch(1);
    final CountDownLatch writeRelease=new CountDownLatch(1);
    final AtomicBoolean remoteWriteViolation=new AtomicBoolean();

    private void interceptPublicationWrites(UUID... remoteIds) throws Exception {
        var remote=java.util.Set.of(remoteIds);
        org.mockito.Mockito.doAnswer(invocation->{
            UUID node=null;
            if(invocation.getArgument(1) instanceof com.unifiedmedia.cms.product.BookTaskPublicationWorkflow.Plan output)
                node=output.outputStorageNode();
            var counter=node==null?null:writeConcurrent.computeIfAbsent(node,key->new AtomicInteger());
            if(counter!=null){
                int now=counter.incrementAndGet();
                writePeak.merge(node,now,Math::max);
                if(remote.contains(node)&&now>1)remoteWriteViolation.set(true);
            }
            try {
                if(node!=null&&remote.contains(node)&&holdingNode.compareAndSet(null,node)){
                    writeEntered.countDown();
                    if(!writeRelease.await(180,TimeUnit.SECONDS))throw new AssertionError("写入门闩未放行");
                }
                return org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookPublicationStage.Executed.class,
                        org.mockito.Mockito.RETURNS_DEEP_STUBS);
            } finally { if(counter!=null)counter.decrementAndGet(); }
        }).when(publication).execute(any(),any(),any(),any(),any(),any(),any(),any(),anyBoolean(),any());
    }

    // 读取闭包夹具：MINIO 来源的 capture 挂起（读取额度被第一件占住）。
    final CountDownLatch remoteReadEntered=new CountDownLatch(1);
    final CountDownLatch remoteReadRelease=new CountDownLatch(1);
    final AtomicInteger remoteReadClosures=new AtomicInteger();

    private void interceptRemoteReads() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->{
            if(invocation.getArgument(0) instanceof VfsFile file&&nMinio.equals(file.getStorageNodeId())){
                int seen=remoteReadClosures.incrementAndGet();
                if(seen==1){
                    remoteReadEntered.countDown();
                    if(!remoteReadRelease.await(180,TimeUnit.SECONDS))throw new AssertionError("读取门闩未放行");
                }
            }
            return invocation.callRealMethod();
        // 复核五轮组4起 runRead 走五参受限重载（exclusiveMaxBytes），读取
        // 门闩挂钩同步改挂五参——四参桩静默失配即本测试读取闩永不计数（红）。
        }).when(sources).capture(any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyLong());
    }

    // 混合批次夹具：受控刮削来源——按组织识别的题名路由（慢书挂起／裁决书一次待决／其余即回）。
    static final class RoutingSource implements com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin {
        static final String SOURCE_ID="source-mixed";
        final CountDownLatch slowEntered=new CountDownLatch(1);
        final CountDownLatch slowRelease=new CountDownLatch(1);
        final AtomicInteger calls=new AtomicInteger(),slowCalls=new AtomicInteger(),
                pendingCalls=new AtomicInteger(),foundCalls=new AtomicInteger(),
                active=new AtomicInteger(),peak=new AtomicInteger();
        final AtomicBoolean pendingOnce=new AtomicBoolean(true);
        @Override public String sourceId(){return SOURCE_ID;}
        @Override public Declaration declaration(){return new Declaration("Fixture-mixed",SOURCE_ID,false,
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()),Set.of());}
        @Override public Result lookup(Input input) throws Exception {
            int running=active.incrementAndGet();peak.accumulateAndGet(running,Math::max);calls.incrementAndGet();
            try {
                var title=input.title()==null?"":input.title();
                if(title.contains("慢书")) {
                    slowCalls.incrementAndGet();slowEntered.countDown();
                    if(!slowRelease.await(120,TimeUnit.SECONDS))throw new IllegalStateException("慢书来源未放行");
                    return found();
                }
                if(title.contains("裁决书")) {
                    pendingCalls.incrementAndGet();
                    if(pendingOnce.getAndSet(false))return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                            new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest(SOURCE_ID,title,"验收作者",3,List.of("候选1","候选2")));
                    return found();
                }
                foundCalls.incrementAndGet();return found();
            } finally {active.decrementAndGet();}
        }
        private static Result found(){
            return new Result(Status.FOUND,Map.of(
                    "summary",com.unifiedmedia.cms.pipeline.core.FieldValue.of("受控来源简介",com.unifiedmedia.cms.pipeline.core.Confidence.HIGH),
                    "language",com.unifiedmedia.cms.pipeline.core.FieldValue.of("zh",com.unifiedmedia.cms.pipeline.core.Confidence.MEDIUM)),
                    null,true,List.of(),null);
        }
    }

    private final Map<String,com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability> sourcePlugins=new LinkedHashMap<>();

    private void install(RoutingSource plugin) throws Exception {
        sourcePlugins.put(plugin.sourceId(),new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability(
                "fixture-"+plugin.sourceId(),"1.0",plugin));
        org.mockito.Mockito.doAnswer(invocation->Map.copyOf(sourcePlugins)).when(pluginManager).captureBookMetadata();
        org.mockito.Mockito.doAnswer(invocation->{
            @SuppressWarnings("unchecked")
            var settings=new LinkedHashMap<String,com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability>(
                    (Map<String,com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability>)invocation.callRealMethod());
            sourcePlugins.values().forEach(capability->{
                var declaration=capability.plugin().declaration();
                settings.put(declaration.configurationId(),new com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability(
                        capability.pluginId(),capability.version(),new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(
                        declaration.configurationId(),declaration.globalConfiguration())));
            });
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
    }

    // 读取段峰值计量（与处理段来源峰值、写段节点峰值一并构成“每队列峰值”断言）。
    final AtomicInteger readActive=new AtomicInteger(),readPeak=new AtomicInteger();
    private void interceptReadCounting() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->{
            int running=readActive.incrementAndGet();readPeak.accumulateAndGet(running,Math::max);
            try {return invocation.callRealMethod();}
            finally {readActive.decrementAndGet();}
        }).when(sources).capture(any(),any(),any(),any());
    }

    /** 60 字节正文生成器：逐件互异，避免复用捷径跳过完整链条。 */
    private static final AtomicInteger CONTENT_SEQ=new AtomicInteger();
    private static String sixtyBytes(){
        var marks="一二三四五六七八九十甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥".toCharArray();
        int seq=CONTENT_SEQ.getAndIncrement();
        return "第"+marks[seq%marks.length]+"章  开始\n独立的短篇正文。\n"
                +"第"+marks[(seq+13)%marks.length]+"章 结束\n";
    }

    private PipelineRun parallelBatch(UUID outputNodeId,String... contents) throws Exception {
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
        return configuredRun(submitted.runId(),outputNodeId);
    }

    private PipelineRun configuredRun(UUID runId,UUID outputNodeId) {
        var run=runRepository.findById(runId).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode","parallel");run.setJobConfigsSnapshot(config);
        if(outputNodeId!=null){
            var plan=new LinkedHashMap<>(run.getBookPlan());
            var publication=new LinkedHashMap<>((Map<String,Object>)plan.get("publication"));
            publication.put("outputStorageNode",outputNodeId.toString());
            plan.put("publication",publication);
            run.setBookPlan(plan);
        }
        return runRepository.saveAndFlush(run);
    }

    private com.unifiedmedia.cms.entity.PipelineTask awaitTaskStatus(UUID runId,String suffix,long timeoutMillis,String... statuses) throws Exception {
        long deadline=System.currentTimeMillis()+timeoutMillis;
        StringBuilder observed=new StringBuilder("<none>");
        while(System.currentTimeMillis()<deadline){
            var rows=taskRepository.findByRunIdOrderByCreatedAtAsc(runId);
            observed=new StringBuilder();
            for(var task:rows){
                var name=task.getFilePath();
                int slash=name.lastIndexOf('/');
                observed.append(slash>=0?name.substring(slash):name).append('=').append(task.getStatus())
                        .append("[").append(task.getErrorMessage()).append("]").append(' ');
                if(task.getFilePath().endsWith(suffix)&&java.util.Arrays.asList(statuses).contains(task.getStatus()))
                    return task;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("Task "+suffix+" 未在期限内到达状态 "+java.util.Arrays.toString(statuses)+"（观测到 "+observed+"）");
    }

    @Test void sameAccountNodesShareWriteQuotaWhileMinioPublishesFirst() throws Exception {
        // 三段反例（写入侧）：节点A 占住同账号写额度上传中，节点B（同 115 账号）
        // 处理完排队等同一身份额度——修前按节点键各占一份、B 双倍占写入线程（红）；
        // 修后 B 留队列，同 WRITE 队列的 MINIO 目标先发布，放行后 B 补位完成。
        interceptPublicationWrites(n115a,n115b);
        var runA=parallelBatch(n115a,sixtyBytes());
        var runB=parallelBatch(n115b,sixtyBytes());
        var runM=parallelBatch(nMinio,sixtyBytes());
        var executorA=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureA=executorA.submit(()->jobService.executeRun(runA.getId()));
        assertThat(writeEntered.await(20,TimeUnit.SECONDS)).as("节点A应先占住同账号写额度").isTrue();
        var executorB=java.util.concurrent.Executors.newSingleThreadExecutor();
        var executorM=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureB=executorB.submit(()->jobService.executeRun(runB.getId()));
        var futureM=executorM.submit(()->jobService.executeRun(runM.getId()));
        try {
            // MINIO 先发布：115 身份受阻期间即完成（同 WRITE 队列不受牵连）。
            assertThat(awaitTaskStatus(runM.getId(),"book-1.txt",20_000,"SUCCESS","WARN")).isNotNull();
            // 同账号第二件：写入留队列——任务行 RUNNING、无终态（修前 B 已完成即红）。
            assertThat(awaitTaskStatus(runB.getId(),"book-1.txt",10_000,"RUNNING")).isNotNull();
            assertThat(remoteWriteViolation).as("同账号写入闭包并发峰值不得超 1").isFalse();
            assertThat(writePeak.get(n115a)).isEqualTo(1);
            assertThat(runRepository.findById(runA.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        } finally {
            writeRelease.countDown();
            futureA.get(60,TimeUnit.SECONDS);
            futureB.get(60,TimeUnit.SECONDS);
            futureM.get(60,TimeUnit.SECONDS);
            executorA.shutdownNow();executorB.shutdownNow();executorM.shutdownNow();
        }
        assertThat(awaitTaskStatus(runA.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        assertThat(awaitTaskStatus(runB.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        var savedA=runRepository.findById(runA.getId()).orElseThrow();
        var savedB=runRepository.findById(runB.getId()).orElseThrow();
        var savedM=runRepository.findById(runM.getId()).orElseThrow();
        assertThat(savedA.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedB.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedM.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedA.getExecutionOwner()).isNull();
        assertThat(savedB.getExecutionOwner()).isNull();
        assertThat(savedM.getExecutionOwner()).isNull();
    }

    @Test void stalledRemoteReadKeepsSameSourceQueuedAndLocalReadsProceed() throws Exception {
        // 三段反例（读侧对照）：受控 MINIO 来源第一件读取挂起——同来源第二件
        // 修前占读取空位（读段无来源声明），本地来源两件被挡在队外（红）；
        // 修后同来源第二件留队列不占线程，本地两件照常完成。
        interceptRemoteReads();
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var first=directory.resolve("book-1.txt");
        var second=directory.resolve("book-2.txt");
        Files.writeString(first,sixtyBytes());
        Files.writeString(second,sixtyBytes());
        MINIO_SOURCE_FILES.set(List.of(
                VfsFile.builder().storageNodeId(nMinio).providerType("MINIO")
                        .remotePath("book-1.txt").localPath(first.toString()).fileName("book-1.txt")
                        .format(MediaFormat.TXT).size(60L).build(),
                VfsFile.builder().storageNodeId(nMinio).providerType("MINIO")
                        .remotePath("book-2.txt").localPath(second.toString()).fileName("book-2.txt")
                        .format(MediaFormat.TXT).size(60L).build()));
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var remoteSubmitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(nMinio,"/"),
                Map.of(),Map.of(),List.of("book-1.txt","book-2.txt")));
        var runRemote=configuredRun(remoteSubmitted.runId(),null);
        var runLocal=parallelBatch(null,sixtyBytes(),sixtyBytes());
        var executorRemote=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureRemote=executorRemote.submit(()->jobService.executeRun(runRemote.getId()));
        assertThat(remoteReadEntered.await(20,TimeUnit.SECONDS)).as("远端来源第一件应先占住读取额度").isTrue();
        var executorLocal=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureLocal=executorLocal.submit(()->jobService.executeRun(runLocal.getId()));
        try {
            // 本地两件照常完成（读取／处理／发布全程不被远端挂起牵连）。
            assertThat(awaitTaskStatus(runLocal.getId(),"book-1.txt",20_000,"SUCCESS","WARN")).isNotNull();
            assertThat(awaitTaskStatus(runLocal.getId(),"book-2.txt",20_000,"SUCCESS","WARN")).isNotNull();
            // 远端第二件：留队列——任务行只有第一件（修前第二件已建行占位为红）。
            assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runRemote.getId())).hasSize(1);
            assertThat(remoteReadClosures.get()).as("远端来源读取闭包此刻只允许 1 件").isEqualTo(1);
        } finally {
            remoteReadRelease.countDown();
            futureRemote.get(60,TimeUnit.SECONDS);
            futureLocal.get(60,TimeUnit.SECONDS);
            executorRemote.shutdownNow();executorLocal.shutdownNow();
        }
        assertThat(awaitTaskStatus(runRemote.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        assertThat(awaitTaskStatus(runRemote.getId(),"book-2.txt",10_000,"SUCCESS","WARN")).isNotNull();
        var savedRemote=runRepository.findById(runRemote.getId()).orElseThrow();
        var savedLocal=runRepository.findById(runLocal.getId()).orElseThrow();
        assertThat(savedRemote.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedLocal.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(savedRemote.getExecutionOwner()).isNull();
        assertThat(savedLocal.getExecutionOwner()).isNull();
    }

    @Test void mixedBatchWithControlledScrapeAnd115OutputKeepsFourthBookMovingAndCancelsCleanly() throws Exception {
        // 三段混合批次：≥4 件「本地输入＋受控刮削＋受控 115 输出」——A 慢、B 待裁决，
        // 第三／四件在 A 退出前照常完成；三队列峰值不越限；取消走真实提交路径并留痕，
        // 收口后 A／B 收敛 CANCELLED、既有终态不被误改、Run 零残留（202 运行活跃自动续跑
        // 与发布失败安全补登记的既有闭环分别由 SourceArbitrationClosedLoopIntegrationTest
        // #httpApplyWhileRunActiveQueuesAndHandoverResumesAfterExecutionEnds 与
        // VerifiedFilePublicationResumeTest 锁定，本用例不重复造轮、只守混合负载下的推进与收口）。
        var routing=new RoutingSource();
        install(routing);
        interceptPublicationWrites();      // 仅计数（无挂起节点），写段峰值按 115 身份断言
        interceptReadCounting();
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        String[] titles={"慢书甲","裁决书乙","快书丙","快书丁"};
        var files=new java.util.ArrayList<String>();
        for(int i=0;i<4;i++) {
            var file=directory.resolve("book-"+(i+1)+".txt");
            Files.writeString(file,"书名："+titles[i]+"\n作者：验收作者\n第一章 开始\n独立的短篇正文"+titles[i]+"。\n第二章 结束\n");
            files.add(file.toString());
        }
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var created=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),files));
        var job=jobRepository.findById(created.id()).orElseThrow();
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("requiredFields",List.of());
        request.put("sources",List.of(RoutingSource.SOURCE_ID));
        job.setBookRequest(request);jobRepository.saveAndFlush(job);
        var run=configuredRun(jobService.startRun(job.getId()).getId(),n115a);
        var worker=java.util.concurrent.CompletableFuture.runAsync(()->jobService.executeRun(run.getId()));
        try {
            assertThat(routing.slowEntered.await(20,TimeUnit.SECONDS)).as("慢书 A 应先占住处理段").isTrue();
            var pendingRow=awaitTaskStatus(run.getId(),"book-2.txt",20_000,"PENDING_ARBITRATION");
            assertThat(sourceArbitrationRepository.findByTaskIdAndStatus(pendingRow.getId(),"PENDING")).hasSize(1);
            // 第三／四件在 A 退出前照常完成（强于“启动”）：批次推进不受慢件牵连。
            assertThat(awaitTaskStatus(run.getId(),"book-3.txt",20_000,"SUCCESS","WARN")).isNotNull();
            assertThat(awaitTaskStatus(run.getId(),"book-4.txt",20_000,"SUCCESS","WARN")).isNotNull();
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            // 取消提交数：真实服务提交——transitioned＋CANCELLING＋时刻留痕；此刻无 QUEUED 件直接取消。
            int callsBeforeCancel=routing.calls.get();
            var result=cancellationService.cancel(run.getId(),"验收取消");
            assertThat(result.isTransitioned()).isTrue();
            assertThat(result.getCancelRequestedAt()).isNotNull();
            assertThat(result.getCancelledTaskCount()).isZero();
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            assertThat(routing.calls.get()).as("取消后不得发起任何新的来源调用").isEqualTo(callsBeforeCancel);
        } finally {
            routing.slowRelease.countDown();
            worker.get(60,TimeUnit.SECONDS);
        }
        var rows=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(rows).hasSize(4);
        assertThat(rows.stream().filter(t->t.getFilePath().endsWith("book-1.txt")).findFirst().orElseThrow().getStatus()).isEqualTo("CANCELLED");
        assertThat(rows.stream().filter(t->t.getFilePath().endsWith("book-2.txt")).findFirst().orElseThrow().getStatus()).isEqualTo("CANCELLED");
        assertThat(rows.stream().filter(t->t.getFilePath().endsWith("book-3.txt")).findFirst().orElseThrow().getStatus()).isIn("SUCCESS","WARN");
        assertThat(rows.stream().filter(t->t.getFilePath().endsWith("book-4.txt")).findFirst().orElseThrow().getStatus()).isIn("SUCCESS","WARN");
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(saved.getExecutionOwner()).isNull();
        // 每队列峰值：处理段（来源并发）≤3、读取段 ≤3、写段 115 身份 ≤1。
        assertThat(routing.peak.get()).isLessThanOrEqualTo(3);
        assertThat(readPeak.get()).isLessThanOrEqualTo(3);
        assertThat(writePeak.getOrDefault(n115a,0)).isLessThanOrEqualTo(1);
        assertThat(routing.slowCalls.get()).isEqualTo(1);
        assertThat(routing.pendingCalls.get()).isEqualTo(1);
        assertThat(routing.foundCalls.get()).isEqualTo(2);
    }

    @Test void cancelDuringWriteStageHandoffConvergesWithoutSiblingQuotaRelease() throws Exception {
        // FIX-01 复核二轮反例（阶段交接取消窗口）：A 占住同账号写额度上传中，
        // B 卡在写闸门解析（资源身份解析／阶段交接窗口）时提交取消——B 必须立即
        // 收口（任务 CANCELLED、执行权释放、写闭包零执行），不得等 A 归还额度
        // （修前 B 的写段入队后只能凭闭包开工后的检查点发现取消，额度被 A 占住
        // 则 B 悬挂到 A 放行为红）。
        interceptPublicationWrites(n115a,n115b);
        var resolveEntered=new CountDownLatch(1);
        var resolveGate=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation->{
            String key=invocation.getArgument(0,String.class);
            if(key.endsWith(":"+n115b)) {
                resolveEntered.countDown();
                if(!resolveGate.await(180,TimeUnit.SECONDS))throw new AssertionError("解析门闩未放行");
            }
            return invocation.callRealMethod();
        }).when(writeGate).normalize(org.mockito.ArgumentMatchers.anyString());
        var runA=parallelBatch(n115a,sixtyBytes());
        var runB=parallelBatch(n115b,sixtyBytes());
        var executorA=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureA=executorA.submit(()->jobService.executeRun(runA.getId()));
        assertThat(writeEntered.await(20,TimeUnit.SECONDS)).as("A 应先占住同账号写额度").isTrue();
        var executorB=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureB=executorB.submit(()->jobService.executeRun(runB.getId()));
        assertThat(resolveEntered.await(20,TimeUnit.SECONDS)).as("B 应卡在写闸门解析").isTrue();
        // B 尚无写闭包执行：此刻取消 B（真实提交路径）。
        var result=cancellationService.cancel(runB.getId(),"阶段交接窗口取消");
        assertThat(result.isTransitioned()).isTrue();
        assertThat(runRepository.findById(runB.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.CANCELLING);
        // 放行解析：B 的写段入队后即被提交后复验扫除——不等 A 归还额度。
        resolveGate.countDown();
        futureB.get(30,TimeUnit.SECONDS);
        executorB.shutdownNow();executorB.awaitTermination(20,TimeUnit.SECONDS);
        // A 仍持有额度执行中：B 已完整收口——Run CANCELLED、执行权释放、
        // 写闭包零执行（B 节点写入峰值 0）。
        assertThat(runRepository.findById(runB.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(runRepository.findById(runB.getId()).orElseThrow().getExecutionOwner()).isNull();
        assertThat(awaitTaskStatus(runB.getId(),"book-1.txt",10_000,"CANCELLED")).isNotNull();
        assertThat(writePeak.getOrDefault(n115b,0)).as("B 的写入闭包零执行").isZero();
        assertThat(runRepository.findById(runA.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.RUNNING);
        try {
            writeRelease.countDown();
            futureA.get(60,TimeUnit.SECONDS);
        } finally {
            executorA.shutdownNow();executorA.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(runA.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        assertThat(runRepository.findById(runA.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test void rolledBackCancelLeavesValidQueuedWorkExecuting() throws Exception {
        // FIX-01 复核二轮反例（取消事务回滚窗口）：A 占额度、B 的写段排队等同一
        // 身份——取消事务回滚（CANCELLING 未提交）时，B 的排队件必须保持有效、
        // A 放行后照常执行收口（修前按组扫除排队件是不可回滚的进程内副作用，
        // 回滚后 B 仍被误杀为红）。
        interceptPublicationWrites(n115a,n115b);
        var runA=parallelBatch(n115a,sixtyBytes());
        var runB=parallelBatch(n115b,sixtyBytes());
        var executorA=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureA=executorA.submit(()->jobService.executeRun(runA.getId()));
        assertThat(writeEntered.await(20,TimeUnit.SECONDS)).as("A 应先占住同账号写额度").isTrue();
        var executorB=java.util.concurrent.Executors.newSingleThreadExecutor();
        var futureB=executorB.submit(()->jobService.executeRun(runB.getId()));
        // B 读处理完成、写段排队等 A 归还（任务行 RUNNING）。
        assertThat(awaitTaskStatus(runB.getId(),"book-1.txt",20_000,"RUNNING")).isNotNull();
        // 确定性同步：写段提交线程已解析过 B 节点的写入键——B 的写段确已入队等额度，
        // 而不是仍停在读取／处理（否则取消窗口的排队件断言测不到目标竞态；
        // 准入收到的是归并后的同账号身份键，节点粒度只能看 normalize）。
        org.mockito.Mockito.verify(writeGate,org.mockito.Mockito.timeout(20_000))
                .normalize(org.mockito.ArgumentMatchers.endsWith(":"+n115b));
        // 取消事务标记回滚：CANCELLING 写入随之作废。
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status->{
            try { cancellationService.cancel(runB.getId(),"回滚取消"); }
            finally { status.setRollbackOnly(); }
        });
        assertThat(runRepository.findById(runB.getId()).orElseThrow().getStatus())
                .as("回滚后 Run 必须回到 RUNNING——排队件保持有效").isEqualTo(PipelineRunStatus.RUNNING);
        // A 放行：B 的写段照常执行收口（修前排队件已在取消事务内被误杀）。
        writeRelease.countDown();
        try {
            futureA.get(60,TimeUnit.SECONDS);
            futureB.get(60,TimeUnit.SECONDS);
        } finally {
            executorA.shutdownNow();executorB.shutdownNow();
            executorA.awaitTermination(20,TimeUnit.SECONDS);executorB.awaitTermination(20,TimeUnit.SECONDS);
        }
        assertThat(awaitTaskStatus(runB.getId(),"book-1.txt",10_000,"SUCCESS","WARN")).isNotNull();
        assertThat(runRepository.findById(runB.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(runRepository.findById(runA.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.transaction.PlatformTransactionManager transactionManager;
}
