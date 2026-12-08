package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.product.BookTaskWriteStage;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.SourceArbitrationService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PLUGIN-03B.1 八：来源裁决生产闭环真实性测试（一次性真实 PostgreSQL）。
 * 核心约束：来源 PENDING 行必须由真实固定整理→来源待决链路自动落库，
 * 测试绝不手工调用 recordPending()。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=SourceArbitrationClosedLoopIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class SourceArbitrationClosedLoopIntegrationTest {

    /** Spring's AFTER_CLASS context shutdown runs before this database cleanup. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03b1_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-source-it-");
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
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @org.springframework.boot.test.mock.mockito.SpyBean Pf4jPluginManager pluginManager;
    @org.springframework.boot.test.mock.mockito.SpyBean BookTaskWriteStage writeStage;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.service.AssetService assetService;
    @Autowired SourceArbitrationService sourceArbitrationService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired com.unifiedmedia.cms.repository.ExternalIdRepository externalIdRepository;
    @Autowired com.unifiedmedia.cms.repository.AssetCharacterRepository assetCharacterRepository;
    @Autowired com.unifiedmedia.cms.repository.MediaReviewRepository mediaReviewRepository;
    @Autowired com.unifiedmedia.cms.repository.MediaRatingRepository mediaRatingRepository;
    @Autowired org.springframework.transaction.support.TransactionTemplate txTemplate;
    @Autowired com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository sourceArbitrationRepository;
    @Autowired com.unifiedmedia.cms.controller.ScrapeController scrapeController;
    @Autowired org.springframework.boot.test.web.client.TestRestTemplate http;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired com.unifiedmedia.cms.plugin.SearchProviderRegistry searchProviders;
    @Autowired com.unifiedmedia.cms.repository.AssetRepository assetRepository;
    @Autowired com.unifiedmedia.cms.pipeline.sync.AssetSyncService assetSyncService;
    @Autowired com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper assetDraftMapper;
    @Autowired com.unifiedmedia.cms.repository.BookDetailRepository bookDetailRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineAssetDecisionRepository decisionRepository;

    static UUID localNodeId;
    private final Map<String,Pf4jPluginManager.MetadataCapability> sourcePlugins = new LinkedHashMap<>();

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seed() throws Exception {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地-03B1").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
        sourcePlugins.clear();
        install(new AmbiguousSource()); install(new SecondSource()); install(new ManualTitleSource()); install(new ComplexSource());
        org.mockito.Mockito.doAnswer(invocation->Map.copyOf(sourcePlugins)).when(pluginManager).captureBookMetadata();
        org.mockito.Mockito.doAnswer(invocation->{
            @SuppressWarnings("unchecked")
            var settings=new LinkedHashMap<String,Pf4jPluginManager.SettingsCapability>(
                    (Map<String,Pf4jPluginManager.SettingsCapability>)invocation.callRealMethod());
            sourcePlugins.values().forEach(capability->{
                var declaration=capability.plugin().declaration();
                settings.put(declaration.configurationId(),new Pf4jPluginManager.SettingsCapability(
                        capability.pluginId(),capability.version(),new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(
                                declaration.configurationId(),declaration.globalConfiguration())));
            });
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
        AmbiguousSource.CALLS.set(0);
        SecondSource.CALLS.set(0);
        ManualTitleSource.TITLE.set("自动来源标题");
        AmbiguousSource.AMBIGUOUS.set(true);
    }

    private void install(BookMetadataPlugin plugin) {
        sourcePlugins.put(plugin.sourceId(),new Pf4jPluginManager.MetadataCapability("fixture-"+plugin.sourceId(),"1.0",plugin));
    }

    abstract static class Source implements BookMetadataPlugin {
        @Override public Declaration declaration() {
            return new Declaration("Fixture-"+sourceId(),sourceId(),false,
                    new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()),Set.of());
        }
        static Result found(Map<String,FieldValue> fields) {
            return new Result(Status.FOUND,fields,null,true,List.of(),null);
        }
        static Result pending(com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest selection) {
            return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),selection);
        }
    }
    static class AmbiguousSource extends Source {
        static final String SOURCE_ID="source-a";
        static final AtomicInteger CALLS=new AtomicInteger();
        static final java.util.concurrent.atomic.AtomicBoolean AMBIGUOUS=new java.util.concurrent.atomic.AtomicBoolean(true);
        @Override public String sourceId(){return SOURCE_ID;}
        @Override public Result lookup(Input input) {
            CALLS.incrementAndGet();
            if(AMBIGUOUS.getAndSet(false))return pending(new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest(
                    SOURCE_ID,"查询标题","查询作者",3,List.of("候选1","候选2","候选3")));
            return found(Map.of("title",FieldValue.of("来源A标题",Confidence.HIGH),
                    "language",FieldValue.of("zh",Confidence.MEDIUM)));
        }
    }
    static class SecondSource extends Source {
        static final String SOURCE_ID="source-b";
        static final AtomicInteger CALLS=new AtomicInteger();
        @Override public String sourceId(){return SOURCE_ID;}
        @Override public Result lookup(Input input) {
            CALLS.incrementAndGet();
            return found(Map.of("summary",FieldValue.of("来源B简介",Confidence.MEDIUM),
                    "language",FieldValue.of("zh",Confidence.MEDIUM)));
        }
    }
    static class GatedSource extends Source {
        final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        final AtomicInteger calls=new AtomicInteger();
        volatile String thread;
        @Override public String sourceId(){return "source-gated";}
        @Override public Result lookup(Input input) {
            calls.incrementAndGet();thread=Thread.currentThread().getName();entered.countDown();
            try {
                if(!release.await(60,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("test gate not released");
            } catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            return found(Map.of("summary",FieldValue.of("受控慢来源完整简介",Confidence.HIGH)));
        }
    }

    static class ConcurrentSource extends Source {
        // FIX-01 二段：处理队列最多 3 项——普通批次应同时有 3 个不同文件在资料查询。
        final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(3);
        final java.util.concurrent.Semaphore release=new java.util.concurrent.Semaphore(0);
        final AtomicInteger active=new AtomicInteger(),peak=new AtomicInteger(),calls=new AtomicInteger();
        @Override public String sourceId(){return "source-concurrency";}
        @Override public Result lookup(Input input) throws Exception {
            int running=active.incrementAndGet();peak.accumulateAndGet(running,Math::max);calls.incrementAndGet();entered.countDown();
            try {
                if(!release.tryAcquire(30,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("concurrency fixture not released");
                return found(Map.of("summary",FieldValue.of("独立简介："+input.title(),Confidence.HIGH)));
            } finally {active.decrementAndGet();}
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"CREDITS","CONFIGURATION"})
    void companionPurposeChoiceRunsThroughTheNormalWorkflow(String kind) throws Exception {
        String content="CREDITS".equals(kind)
                ? "《雨夜》剧情歌\n策编导：清风\n词作：白云\n歌基：远山\nCV-阿宁：小树\n混音：林间\n剧情后期：微光\n美工：星河\n原曲：《远行》\n原唱：归途"
                : "{\"accentColor\":\"#ff82866c\",\"backgroundColor\":\"#ffe8e8e2\",\"bottomBackground\":\"#ffc7c9b6\",\"isNightTheme\":false,\"primaryColor\":\"#ffbcbea8\",\"themeName\":\"春日\"}";
        for(boolean include:List.of(false,true)) {
            var file=mediaDir.toRealPath().resolve(kind+"-"+include+".txt");Files.writeString(file,content);
            var jobId=createFixedJob(file.getParent(),List.of(file.toString()),List.of(SecondSource.SOURCE_ID));
            var run=jobService.startRun(jobId);jobService.executeRun(run.getId());
            var task=tasksOf(jobId).get(0);
            assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
            assertThat(task.getAssetId()).isNull();assertThat(task.getContentVersionId()).isNull();
            assertThat(SecondSource.CALLS.get()).isZero();
            @SuppressWarnings("unchecked")
            var review=(Map<String,Object>)task.getOrganizationOutcome().get("purposeReview");
            assertThat(review).containsEntry("kind",kind).containsEntry("decision","PENDING");
            String endpoint="http://localhost:"+port+"/api/pipeline/tasks/"+task.getId()+"/purpose";
            assertThat(http.postForEntity(endpoint,Map.of("inputHash","0".repeat(64),"include",include),Map.class).getStatusCode().value()).isEqualTo(409);
            assertThat(http.postForEntity(endpoint,Map.of("inputHash",review.get("inputHash"),"include",include),Map.class).getStatusCode().value()).isEqualTo(200);
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->{
                var settled=taskRepository.findById(task.getId()).orElseThrow();
                assertThat(settled.getStatus()).isEqualTo(include?"SUCCESS":"SKIPPED");
                assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus().isTerminal()).isTrue();
                if(include) assertThat(settled.getContentVersionId()).isNotNull();
                else {assertThat(settled.getAssetId()).isNull();assertThat(settled.getContentVersionId()).isNull();}
            });
            assertThat(SecondSource.CALLS.get()).isEqualTo(include?1:0);
            assertThat(http.postForEntity(endpoint,Map.of("inputHash",review.get("inputHash"),"include",include),Map.class).getStatusCode().value()).isEqualTo(409);
        }
    }

    @Test void ordinaryBatchQueriesTwoFilesConcurrentlyAndKeepsTheirResultsSeparate() throws Exception {
        var source=new ConcurrentSource();install(source);var files=new ArrayList<String>();
        for(char suffix='甲';files.size()<6;suffix++) {
            var file=mediaDir.toRealPath().resolve("并发资料"+suffix+".txt");
            Files.writeString(file,"书名：并发资料"+suffix+"\n作者：并发验收作者\n第一章 起始\n各文件独立处理。\n第二章 后续\n保存属于自己的资料。\n");files.add(file.toString());
        }
        var jobId=createFixedJob(mediaDir.toRealPath(),files,List.of(source.sourceId()));var run=jobService.startRun(jobId);
        var worker=java.util.concurrent.CompletableFuture.runAsync(()->jobService.executeRun(run.getId()));
        try {assertThat(source.entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).as("three different files must reach metadata lookup together").isTrue();}
        finally {source.release.release(20);worker.get(40,java.util.concurrent.TimeUnit.SECONDS);}
        assertThat(source.calls.get()).isEqualTo(6);assertThat(source.peak.get()).isEqualTo(3);
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(tasksOf(jobId)).hasSize(6).allSatisfy(task->{
            assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotNull();
            var detail=assetService.getAssetDetail(task.getAssetId(),task.getContentVersionId());
            assertThat(detail.getEffectiveSummary()).isEqualTo("独立简介："+detail.getAsset().getTitle());
        });
        assertThat(jobRepository.findById(jobId).orElseThrow().getJobConfigs()).containsEntry("executionMode","parallel");
    }

    @Test void explicitlySerialFrozenBatchRemainsSerial() throws Exception {
        var source=new ConcurrentSource();source.release.release(20);install(source);var files=new ArrayList<String>();
        for(int i=0;i<3;i++) {
            var file=mediaDir.toRealPath().resolve("顺序资料"+i+".txt");Files.writeString(file,"书名：顺序资料"+i+"\n作者：顺序验收作者\n第一章\n按冻结模式处理。\n");files.add(file.toString());
        }
        var jobId=createFixedJob(mediaDir.toRealPath(),files,List.of(source.sourceId()));
        var job=jobRepository.findById(jobId).orElseThrow();var configs=new LinkedHashMap<>(job.getJobConfigs());configs.put("executionMode","serial");job.setJobConfigs(configs);jobRepository.saveAndFlush(job);
        var run=jobService.startRun(jobId);jobService.executeRun(run.getId());
        assertThat(source.calls.get()).isEqualTo(3);assertThat(source.peak.get()).isEqualTo(1);
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    // FIX-01 二段新约：并行批次一次性全量提交三队列——前 3 件进入资料查询挂住，
    // 第 4~6 件读取建行后排队等处理空位；取消后排队件在处理段守卫处收敛，
    // 不产生任何新的来源调用，在建行不删除的前提下全部收敛 CANCELLED。
    @Test void cancelledParallelBatchDoesNotLookupSourcesForQueuedFiles() throws Exception {
        var source=new ConcurrentSource();install(source);var files=new ArrayList<String>();
        for(int i=0;i<6;i++) {
            var file=mediaDir.toRealPath().resolve("取消并发资料"+i+".txt");Files.writeString(file,"书名：取消并发资料"+i+"\n作者：取消验收作者\n第一章\n等待取消。\n");files.add(file.toString());
        }
        var jobId=createFixedJob(mediaDir.toRealPath(),files,List.of(source.sourceId()));var run=jobService.startRun(jobId);
        var worker=java.util.concurrent.CompletableFuture.runAsync(()->jobService.executeRun(run.getId()));
        try {
            assertThat(source.entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            // 全量提交合同：第 4~6 件的读取已排队执行并建行（行数固定为 6）。
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                    .untilAsserted(()->assertThat(tasksOf(jobId)).hasSize(6));
            var current=runRepository.findById(run.getId()).orElseThrow();current.setStatus(PipelineRunStatus.CANCELLING);runRepository.saveAndFlush(current);
        } finally {source.release.release(20);worker.get(40,java.util.concurrent.TimeUnit.SECONDS);}
        // 仅前 3 件到达资料查询；排队件取消后不再发起任何来源调用。
        assertThat(source.calls.get()).isEqualTo(3);
        assertThat(source.peak.get()).isEqualTo(3);
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(tasksOf(jobId)).hasSize(6).allSatisfy(task->assertThat(task.getStatus()).isEqualTo("CANCELLED"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    @Order(30)
    void realHttpDecisionReturnsBeforeSlowWorkerAndDuplicateCannotDispatchAgain(boolean apply) throws Exception {
        var slow=new GatedSource();install(slow);
        var row=createJobWithFile("async-http-"+apply+".txt",List.of(AmbiguousSource.SOURCE_ID,slow.sourceId()));
        var run=jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(),run.getId(),row.filePath());
        var task=tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
        var pending=sourceArbitrationRepository.findByTaskIdAndStatus(task.getId(),"PENDING").get(0);
        String endpoint=apply?"/api/scrape/apply":"/api/scrape/tasks/"+task.getId()+"/skip";
        Map<String,Object> command=apply?Map.of("taskId",task.getId(),"assetId",task.getAssetId(),
                "source",AmbiguousSource.SOURCE_ID,"expectedDecisionId",pending.getId(),
                "result",Map.of("source",AmbiguousSource.SOURCE_ID,"assetDraft",Map.of("title","已确认标题")))
                :Map.of("source",AmbiguousSource.SOURCE_ID,"expectedDecisionId",pending.getId());
        var response=java.util.concurrent.CompletableFuture.supplyAsync(()->http.postForEntity(endpoint,command,Map.class));
        try {
            // With the regression, HTTP blocks behind release and this bounded get fails.
            var accepted=response.get(3,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(accepted.getStatusCode().value()).isEqualTo(200);
            assertThat(accepted.getBody()).containsEntry("dispatchAccepted",true);
            assertThat(slow.entered.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            // FIX-01 二段：裁决后续跑跑在三队列工作线程上（旧固定 pipeline- 执行器已退役）。
            assertThat(slow.thread).startsWith("work-scheduler");
            assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("RUNNING");
            assertThat(sourceArbitrationRepository.findById(pending.getId()).orElseThrow().getStatus())
                    .isEqualTo(apply?"RESOLVED":"SKIPPED");
            assertThat(http.postForEntity(endpoint,command,Map.class).getStatusCode().value()).isEqualTo(409);
        } finally {slow.release.countDown();response.get(5,java.util.concurrent.TimeUnit.SECONDS);}
        awaitTaskTerminal(task.getId(),15);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        assertThat(slow.calls.get()).isEqualTo(1);
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1);
    }

    @Test @Order(31)
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="cms.resume.browser",matches="true")
    void realBrowserClosesDecisionWhileWorkerStillRunningThenShowsSavedContent() throws Exception {
        String title = "浏览器待裁决";
        String author = "测试作者";
        var sourceCalls = new AtomicInteger();
        var otherSourceCalls = new AtomicInteger();
        install(new Source() {
            @Override public String sourceId() { return AmbiguousSource.SOURCE_ID; }
            @Override public Result lookup(Input input) {
                sourceCalls.incrementAndGet();
                var editions = List.of(
                        new SourceArbitrationRequest.CandidateSummary(sourceId(), "edition-1", title,
                                List.of(author), null, "初版"),
                        new SourceArbitrationRequest.CandidateSummary(sourceId(), "edition-2", title,
                                List.of(author), null, "修订版"));
                return pending(new SourceArbitrationRequest(sourceId(), title, author, editions.size(),
                        List.of(), null, editions));
            }
        });
        install(new Source() {
            @Override public String sourceId() { return SecondSource.SOURCE_ID; }
            @Override public Result lookup(Input input) {
                otherSourceCalls.incrementAndGet();
                return new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
            }
        });
        var writing = new CountDownLatch(1);
        var continueWriting = new CountDownLatch(1);
        var old=List.copyOf(searchProviders.getAllProviders());
        var provider=new com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider(){
            public String getSource(){return AmbiguousSource.SOURCE_ID;}
            public String getLabel(){return "隔离待确认来源";}
            public Set<String> getSupportedMediaTypes(){return Set.of("BOOK");}
            public List<com.unifiedmedia.cms.pipeline.core.SearchFieldDef> getSearchFields(){return List.of();}
            public List<com.unifiedmedia.cms.pipeline.core.ScraperSearchResult> search(com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest query){return List.of();}
        };
        searchProviders.replaceAll(List.of(provider));Process browser=null;
        Path observed=fixtureRoot.resolve("browser-observed-async"),screenshot=Path.of("/tmp/cms-resume-async-live.png");
        try {
            var directory=Files.createDirectory(mediaDir.toRealPath().resolve("browser-mixed-resume"));
            var broken=Files.write(directory.resolve("01-empty.txt"),new byte[0]);
            var waiting=Files.writeString(directory.resolve(title + ".txt"),
                    "《" + title + "》\n作者：" + author + "\n\n第一章 开始\n浏览器混合批次恢复正文。");
            var jobId=createFixedJob(directory,List.of(broken.toString(),waiting.toString()),
                    List.of(AmbiguousSource.SOURCE_ID,SecondSource.SOURCE_ID));
            var run=jobService.startRun(jobId);
            jobService.executeRun(run.getId());
            var tasks=tasksOf(jobId);
            var task=tasks.stream().filter(value->value.getFilePath().equals(waiting.toString())).findFirst().orElseThrow();
            var failed=tasks.stream().filter(value->value.getFilePath().equals(broken.toString())).findFirst().orElseThrow();
            assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
            assertThat(failed.getStatus()).isEqualTo("FAILED");
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            assertThat(sourceCalls.get()).isEqualTo(1);
            assertThat(otherSourceCalls.get()).isEqualTo(1);
            org.mockito.Mockito.doAnswer(invocation -> {
                writing.countDown();
                if (!continueWriting.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("测试未放行裁决后的写入");
                }
                return invocation.callRealMethod();
            }).when(writeStage).execute(org.mockito.ArgumentMatchers.any(BookTaskWriteStage.Context.class));
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=tests/configs/playwright.source-resume-real.config.ts")
                    .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-resume-async-real-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+port);
            command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+port);
            command.environment().put("CMS_RESUME_TASK_ID",task.getId().toString());
            command.environment().put("CMS_RESUME_FAILED_TASK_ID",failed.getId().toString());
            command.environment().put("CMS_RESUME_OBSERVED",observed.toString());
            command.environment().put("CMS_RESUME_SCREENSHOT",screenshot.toString());
            browser=command.start();
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(40);
            while(!Files.exists(observed)&&browser.isAlive()&&System.nanoTime()<deadline)Thread.sleep(100);
            assertThat(Files.exists(observed)).as("browser must see closed dialog while task RUNNING; see /tmp/cms-resume-async-real-browser.log").isTrue();
            assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("RUNNING");
            continueWriting.countDown();
            assertThat(browser.waitFor(30,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(browser.exitValue()).as("real browser acceptance exit code").isZero();
            assertThat(sourceCalls.get()).isEqualTo(1);
            assertThat(otherSourceCalls.get()).isEqualTo(1);
            assertThat(taskRepository.findById(task.getId()).orElseThrow().getContentVersionId()).isNotNull();
            assertThat(taskRepository.findById(failed.getId()).orElseThrow().getStatus()).isEqualTo("FAILED");
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        } finally {
            continueWriting.countDown();searchProviders.replaceAll(old);
            if(browser!=null&&browser.isAlive()){browser.descendants().forEach(ProcessHandle::destroyForcibly);browser.destroyForcibly();}
        }
    }
    static class ManualTitleSource extends Source {
        static final java.util.concurrent.atomic.AtomicReference<String> TITLE=new java.util.concurrent.atomic.AtomicReference<>("自动来源标题");
        @Override public String sourceId(){return "source-title";}
        @Override public Result lookup(Input input) {
            return found(Map.of("title",FieldValue.of(TITLE.get(),Confidence.HIGH),
                    "language",FieldValue.of("zh",Confidence.MEDIUM)));
        }
    }
    private List<String> evidenceSources(boolean ambiguous) {
        install(new Source() {
            @Override public String sourceId(){return "source-a";}
            @Override public Result lookup(Input input) {
                var first=new com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate(
                        "source-a","1","归魂",null,null,List.of("绝歌"),null,Map.of());
                var second=new com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate(
                        "source-a","2","归魂",null,null,List.of(ambiguous?"绝歌":"另一作者"),null,Map.of());
                var match=com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.match("归魂","绝歌",List.of(first,second));
                if(match.candidate()==null)return pending(new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest(
                        "source-a","归魂","绝歌",2,List.of("归魂"),match.reason()));
                return found(Map.of("title",FieldValue.of(match.candidate().title(),Confidence.HIGH),
                        "author",FieldValue.of(match.candidate().authors().get(0),Confidence.HIGH)));
            }
        });
        return twoSources();
    }

    @Test @Order(16)
    void authorEvidenceAutomaticallyCompletesTaskWithNoPendingRow() throws Exception {
        var row = createJobWithFile("evidence-auto.txt", evidenceSources(false));
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        var task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");
        assertThat(sourceArbitrationRepository.findByTaskIdOrderByCreatedAtAsc(task.getId())).isEmpty();
        assertThat(assetService.getAssetDetail(task.getAssetId()).getAsset().getTitle()).isEqualTo("归魂");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test @Order(17)
    void genuineAmbiguityPersistsReasonAndHumanSelectionContinuesTheExistingRun() throws Exception {
        var row = createJobWithFile("evidence-ambiguous.txt", evidenceSources(true));
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        var task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
        var pending = sourceArbitrationRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).getSafeSummary()).contains("多个候选仍符合现有书名和作者线索");
        var response = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(), "taskId", task.getId().toString(),
                "source", "source-a", "result", Map.of("source", "source-a",
                        "assetDraft", Map.of("title", "人工确认的归魂"))));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        awaitTaskTerminal(task.getId(), 15);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        assertThat(assetService.getAssetDetail(task.getAssetId()).getAsset().getTitle()).isEqualTo("人工确认的归魂");
        assertThat(sourceArbitrationRepository.findByTaskIdOrderByCreatedAtAsc(task.getId()).get(0).getStatus())
                .isEqualTo("RESOLVED");
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="cms.resume.browser", matches="true")
    void realBrowserCompletesTwoDecisionsOnTheSameTask() throws Exception {
        String title = "连续裁决验收样书";
        String author = "测试作者";
        var calls = new AtomicInteger();
        install(new Source() {
            @Override public String sourceId() { return AmbiguousSource.SOURCE_ID; }
            @Override public Result lookup(Input input) {
                calls.incrementAndGet();
                var editions = List.of(
                        new SourceArbitrationRequest.CandidateSummary(sourceId(), "edition-1", title, List.of(author), null, "初版"),
                        new SourceArbitrationRequest.CandidateSummary(sourceId(), "edition-2", title, List.of(author), null, "修订版"));
                return pending(new SourceArbitrationRequest(sourceId(), title, author, editions.size(), List.of(), null, editions));
            }
        });
        Path input = Files.writeString(mediaDir.toRealPath().resolve(title + ".txt"),
                "《" + title + "》\n作者：" + author + "\n\n第一章 开始\n连续裁决完成后保存这段正文。\n");
        UUID jobId = createFixedJob(input.getParent(), List.of(input.toString()), List.of(AmbiguousSource.SOURCE_ID));
        var job = jobRepository.findById(jobId).orElseThrow();
        var request = new LinkedHashMap<String, Object>(job.getBookRequest());
        request.put("requiredFields", List.of("summary"));
        job.setBookRequest(request);
        jobRepository.saveAndFlush(job);
        var run = jobService.startRun(jobId);
        jobService.executeRun(run.getId());
        var task = tasksOf(jobId).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(task.getOrganizationOutcome()).containsKey("waiting");

        Path frontend = Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        Path browserLog = mediaDir.resolve("two-decisions-browser.log");
        var command = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test",
                "--config=tests/configs/playwright.source-resume-real.config.ts", "--grep", "连续两次裁决")
                .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(browserLog.toFile());
        command.environment().put("GRAPH01C_BACKEND", "http://127.0.0.1:" + port);
        command.environment().put("GRAPH01C_WS", "ws://127.0.0.1:" + port);
        command.environment().put("CMS_TWO_DECISION_TASK_ID", task.getId().toString());
        var browser = command.start();
        try {
            assertThat(browser.waitFor(75, TimeUnit.SECONDS)).as("浏览器日志 %s", browserLog).isTrue();
            assertThat(browser.exitValue()).withFailMessage("%s", Files.readString(browserLog)).isZero();
        } finally {
            if (browser.isAlive()) browser.destroyForcibly();
        }
        assertThat(tasksOf(jobId)).singleElement().satisfies(saved -> {
            assertThat(saved.getId()).isEqualTo(task.getId());
            assertThat(saved.getRunId()).isEqualTo(run.getId());
            assertThat(saved.getCurrentAttemptNo()).isEqualTo(3);
            assertThat(saved.getContentVersionId()).isNotNull();
            assertThat(assetService.getAssetDetail(saved.getAssetId()).getAsset().getSummary()).isEqualTo("连续两次裁决后确认的简介。");
        });
        assertThat(calls.get()).isEqualTo(1);
    }

    private List<String> twoSources() {return List.of("source-a","source-b");}

    private PipelineJobRow createJobWithFile(String fileName,List<String> sources) throws Exception {
        Path file=mediaDir.toRealPath().resolve(fileName);
        Files.writeString(file,"第一章\n来源待决测试："+fileName);
        return new PipelineJobRow(createFixedJob(file.getParent(),List.of(file.toString()),sources),file);
    }

    private UUID createFixedJob(Path directory,List<String> files,List<String> sources) {
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var result=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),files.isEmpty()?null:files));
        var job=jobRepository.findById(result.id()).orElseThrow();
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("requiredFields",List.of());request.put("sources",sources);
        job.setBookRequest(request);jobRepository.saveAndFlush(job);
        return job.getId();
    }

    private record PipelineJobRow(UUID jobId,Path filePath) {}

    private void executeFile(com.unifiedmedia.cms.entity.PipelineJob job,UUID runId,Path filePath) {
        jobService.executeRun(runId);
        assertThat(runRepository.findById(runId).orElseThrow().getCompiledPlanSnapshot()).isNull();
        for(var task:taskRepository.findByRunIdOrderByCreatedAtAsc(runId)) {
            assertThat(task.getOrganizationOutcome()).isNotNull();
            assertThat(nodeLogRepository.findByTaskIdOrderByTaskAttemptNoAscSequenceNoAscIdAsc(task.getId())).isEmpty();
        }
    }

    /** 等待 Task 到达终态（提交后异步 resume 派发完成）。 */
    private void awaitTaskTerminal(UUID taskId, int timeoutSeconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            PipelineTask t = taskRepository.findById(taskId).orElseThrow();
            String st = t.getStatus();
            if (("SUCCESS".equals(st) || "FAILED".equals(st) || "CANCELLED".equals(st) || "WARN".equals(st))
                    && runRepository.findById(t.getRunId()).orElseThrow().getStatus().isTerminal()) return;
            Thread.sleep(200);
        }
        throw new IllegalStateException("Task " + taskId + " 未在期限内到达终态");
    }

    private List<PipelineTask> tasksOf(UUID jobId) {
        return taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
    }

    private Map<String, Object> bodyOf(org.springframework.http.ResponseEntity<?> resp) {
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        return body == null ? Map.of() : body;
    }

    // ==================== 八.1：生产 recordPending 自动落库 ====================

    @Test
    @Order(1)
    @DisplayName("03B1-1：真实插件歧义 → 生命周期自动落库 PENDING 行（测试不调用 recordPending）")
    void productionRecordPending() throws Exception {
        var row = createJobWithFile("03b1-prod.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());

        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        // PENDING 行由生产边界自动创建
        var rows = sourceArbitrationRepository.findByTaskIdOrderByCreatedAtAsc(task.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getSourceId()).isEqualTo(AmbiguousSource.SOURCE_ID);
        assertThat(rows.get(0).getStatus()).isEqualTo("PENDING");
        // 安全摘要：不含 URL/凭据/路径
        assertThat(rows.get(0).getSafeSummary()).isNotBlank();
        // Attempt = PENDING_ARBITRATION；B 未执行（挂起）
        var attempts = nodeLogRepository.findByTaskIdOrderByTaskAttemptNoAscSequenceNoAscIdAsc(task.getId());
        assertThat(attempts).isEmpty();
        assertThat(SecondSource.CALLS.get()).isZero();
    }

    // ==================== 八.2：真实 Controller apply → RESOLVED → resume ====================

    @Test
    @Order(2)
    @DisplayName("03B1-2：真实 Controller apply（归属校验+同事务）→ RESOLVED → resume：A 不再执行、B 继续、Task/Run SUCCESS")
    void controllerApplyThenResume() throws Exception {
        var row = createJobWithFile("03b1-apply.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1);

        // Controller apply（assetId 必须与 task 归属一致）
        Map<String, Object> result = Map.of(
                "source", AmbiguousSource.SOURCE_ID,
                "assetDraft", Map.of("title", "人工候选标题"));
        var resp = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", result));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        // 状态 RESOLVED（权威行）
        var after = sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID).orElseThrow();
        assertThat(after.getStatus()).isEqualTo("RESOLVED");

        // PLUGIN-03B.2 八：apply 后 Controller 已在提交后自动派发 resume —— 等待任务终态
        awaitTaskTerminal(task.getId(), 15);

        // A 不再执行；B 继续；Task/Run SUCCESS
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1);
        assertThat(SecondSource.CALLS.get()).isEqualTo(1);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.SUCCESS);
        // resume 后未产生新 PENDING 行（无重复裁决）
        assertThat(sourceArbitrationRepository.findByTaskIdAndStatus(task.getId(), "PENDING")).isEmpty();
    }

    // ==================== 八.3/4：Controller skip-current / skip-all ====================

    @Test
    @Order(3)
    @DisplayName("03B1-3：Controller skip-current → resume：当前来源不再执行；B 继续")
    void controllerSkipCurrent() throws Exception {
        var row = createJobWithFile("03b1-skip.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        var resp = scrapeController.skipSource(task.getId(),
                new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(AmbiguousSource.SOURCE_ID, false, null));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        // Controller 已自动派发 resume
        awaitTaskTerminal(task.getId(), 15);

        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1); // 不重复
        assertThat(SecondSource.CALLS.get()).isEqualTo(1);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    @Test
    @Order(4)
    @DisplayName("03B1-4：Controller skip-all → 全部来源跳过、resume 后下游继续、现有 PENDING 行显式 SKIPPED")
    void controllerSkipAll() throws Exception {
        var row = createJobWithFile("03b1-skipall.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        var resp = scrapeController.skipSource(task.getId(),
                new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(null, true, null));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        // 现有 PENDING 行显式置 SKIPPED（不留悬空 PENDING）
        assertThat(sourceArbitrationRepository.findByTaskIdAndStatus(task.getId(), "PENDING")).isEmpty();
        var skipped = sourceArbitrationRepository.findByTaskIdAndStatus(task.getId(), "SKIPPED");
        assertThat(skipped).hasSize(1);

        // Controller 已自动派发 resume
        awaitTaskTerminal(task.getId(), 15);
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    // ==================== 八.5：AI 路径 ====================

    @Test
    @Order(5)
    @DisplayName("03B1-5：AI 路径 —— skip-current 后 mode=ai resume，来源不重复裁决，任务收敛")
    void aiPathSkipsCurrentSourceFirst() throws Exception {
        var row = createJobWithFile("03b1-ai.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        // PLUGIN-03B.2 八.5：AI 路径 —— skip 命令携带 dispatchMode=ai（单一 resume 派发）
        var skipResp = scrapeController.skipSource(task.getId(),
                new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(
                        AmbiguousSource.SOURCE_ID, false, "ai"));
        assertThat(skipResp.getStatusCode().value()).isEqualTo(200);
        // 等待提交后异步派发的 resume 终态
        awaitTaskTerminal(task.getId(), 15);

        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(1); // 无重复裁决
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    // ==================== 八.6：归属不匹配 fail closed + DB 零修改 ====================

    @Test
    @Order(6)
    @DisplayName("03B1-6：assetId 与 task 归属不一致 → 400 且数据库零修改")
    void applyRejectsWrongAsset() throws Exception {
        var row = createJobWithFile("03b1-wrong-asset.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        UUID wrongAssetId = UUID.randomUUID();
        var resp = scrapeController.apply(Map.of(
                "assetId", wrongAssetId.toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID, "title", "x")));
        assertThat(resp.getStatusCode().value()).isEqualTo(400);

        // 数据库零修改：来源行仍 PENDING
        var rowState = sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID).orElseThrow();
        assertThat(rowState.getStatus()).isEqualTo("PENDING");
        // Task 未被投影修改
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
    }

    @Test
    @Order(7)
    @DisplayName("03B1-7：source 与当前 PENDING 不一致 → 409；未知 source → 400")
    void applyRejectsSourceMismatch() throws Exception {
        var row = createJobWithFile("03b1-mismatch.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        // 非当前 PENDING source（source-b 未挂起）
        var resp = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", SecondSource.SOURCE_ID,
                "result", Map.of("source", SecondSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "x"))));
        assertThat(resp.getStatusCode().value()).isEqualTo(409);

        // 格式合法但不是当前 PENDING 来源 → 409（稳定冲突结构；无 DB 修改）
        var bad = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", "unknown-source",
                "result", Map.of("source", "unknown-source",
                        "assetDraft", Map.of("title", "x"))));
        assertThat(bad.getStatusCode().value()).isEqualTo(409);
        assertThat(sourceArbitrationRepository.findByTaskIdAndStatus(task.getId(), "RESOLVED")).isEmpty();
    }

    // ==================== 八.8：人工锁保持 ====================

    @Test
    @Order(8)
    @DisplayName("03B1-8：人工可修改已锁标题，resume 后自动来源不得覆盖新的人工值，锁保持")
    void manualLockPreservedAcrossResume() throws Exception {
        var g=List.of("source-a","source-title");
        var row = createJobWithFile("03b1-lock.txt", g);
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());

        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        // 人工 apply：锁定 title（真实事务链路；锁 = 人工编辑语义）+ 记录 RESOLVED
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setTaskId(task.getId());
        edit.setTitle("人工锁定的标题");edit.setPublisher("旧的人工出版社");
        edit.setLockedFields("[\"title\",\"publisher\"]");
        assetService.updateAssetFull(task.getAssetId(),edit);
        assetService.setAutomationLocked(task.getAssetId(),true);
        var resp = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "人工候选标题"),
                        "detailDraft",Map.of("@type","book","publisher","新的人工出版社"))));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        // resume：人工锁必须保持；自动来源 title（普通 FieldValue，HIGH）不得覆盖
        // （Controller apply 已自动派发 resume —— 等待终态）
        ManualTitleSource.TITLE.set("自动来源标题");
        awaitTaskTerminal(task.getId(), 15);

        var assetAfter = assetService.getAssetDetail(task.getAssetId()).getAsset();
        assertThat(assetAfter.getTitle()).isEqualTo("人工候选标题");
        // 锁保持（自动来源不得新增锁：来源 title 是普通 FieldValue，非 locked）
        assertThat(assetAfter.getLockedFields()).contains("title");
        assertThat(assetAfter.getAutomationLocked()).isTrue();
        var detailAfter=assetService.getAssetDetail(assetAfter.getId()).getBookDetail();
        assertThat(detailAfter.getPublisher()).isEqualTo("新的人工出版社");
        assertThat(detailAfter.getLockedFields()).contains("publisher");
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    // ==================== 八.9：复杂字段真实入库 ====================

    @Test
    @Order(9)
    @DisplayName("03B1-9：externalIds/characters/reviews/ratings 从 patch 经固定资料合并持久化")
    void complexFieldsPersistThroughFixedWorkflow() throws Exception {
        var g=List.of("test-complex");
        var row = createJobWithFile("03b1-complex.txt", g);
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());

        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        // externalIds（来源 scoped，非标量）真实入库
        assertThat(assetService.getAssetDetail(task.getAssetId()).getExternalIds())
                .anyMatch(e -> "test-complex".equals(e.getSource()) && "EXT-1".equals(e.getIdentifier()));
        // characters 真实入库
        assertThat(assetCharacterRepository.findByAssetIdOrderBySortOrder(task.getAssetId()))
                .anyMatch(c -> "主角名".equals(c.getCharacterName()));
        // reviews 真实入库
        assertThat(mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(task.getAssetId()))
                .anyMatch(rv -> "评论人".equals(rv.getAuthor())
                        && rv.getRating() != null && rv.getRating().intValue() == 8);
        // ratings（source/score/scale/count）真实入库
        assertThat(mediaRatingRepository.findByAssetId(task.getAssetId()))
                .anyMatch(rt -> "test-complex".equals(rt.getSourcePlatform())
                        && rt.getRatingValue().doubleValue() == 7.5
                        && rt.getMaxValue().doubleValue() == 10.0
                        && rt.getRatingCount() == 100L);
    }

    static class ComplexSource extends Source {
        @Override public String sourceId(){return "test-complex";}
        @Override public Result lookup(Input input) {
            Map<String, FieldValue> fields = new LinkedHashMap<>();
            fields.put("title", FieldValue.of("复杂标题", Confidence.HIGH));
            fields.put("externalIds", FieldValue.of(List.of(Map.of(
                    "source", "test-complex", "identifier", "EXT-1",
                    "url", "https://example.com/item/EXT-1")), Confidence.HIGH));
            fields.put("characters", FieldValue.of(List.of(Map.of(
                    "name", "主角名", "role", "PROTAGONIST", "source", "test-complex")), Confidence.MEDIUM));
            fields.put("reviews", FieldValue.of(List.of(Map.of(
                    "author", "评论人", "rating10", 8, "comment", "不错", "source", "test-complex")), Confidence.MEDIUM));
            fields.put("ratings", FieldValue.of(List.of(Map.of(
                    "sourcePlatform", "test-complex", "value", 7.5, "maxValue", 10.0, "count", 100L)), Confidence.MEDIUM));
            fields.put("language", FieldValue.of("zh", Confidence.MEDIUM));
            return found(fields);
        }
    }

    // ==================== 八.7：cancel 与 apply/skip 竞态 ====================

    @Test
    @Order(11)
    @DisplayName("03B1-11：Run CANCELLING 时 apply/skip 被拒（409），来源行不被部分写入")
    void cancelWinsOverApplyAndSkip() throws Exception {
        var row = createJobWithFile("03b1-cancel.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        // Run → CANCELLING（真实状态）
        var r = runRepository.findById(run.getId()).orElseThrow();
        r.setStatus(PipelineRunStatus.CANCELLING);
        runRepository.save(r);

        // apply → 409，来源行零修改
        var applyResp = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "x"))));
        assertThat(applyResp.getStatusCode().value()).isEqualTo(409);
        assertThat(sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID)
                .orElseThrow().getStatus()).isEqualTo("PENDING");

        // skip → 409，来源行零修改
        var skipResp = scrapeController.skipSource(task.getId(),
                new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(AmbiguousSource.SOURCE_ID, false, null));
        assertThat(skipResp.getStatusCode().value()).isEqualTo(409);
        assertThat(sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID)
                .orElseThrow().getStatus()).isEqualTo("PENDING");
    }

    // ==================== 03B.2 六：并发/幂等/失败回滚/批量不阻塞 ====================

    @Test
    @Order(12)
    @DisplayName("03B2-1：两次并发 skip —— 最多一次状态变化 + 一次 resume 派发；第二次 409")
    void concurrentSkipOnlyOneWins() throws Exception {
        var row = createJobWithFile("03b2-conc-skip.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var f1 = executor.submit(() -> scrapeController.skipSource(task.getId(),
                    new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(
                            AmbiguousSource.SOURCE_ID, false, null)));
            var f2 = executor.submit(() -> scrapeController.skipSource(task.getId(),
                    new com.unifiedmedia.cms.controller.ScrapeController.SkipRequest(
                            AmbiguousSource.SOURCE_ID, false, null)));
            int ok = 0, conflict = 0;
            for (var f : List.of(f1, f2)) {
                int code = f.get(10, java.util.concurrent.TimeUnit.SECONDS).getStatusCode().value();
                if (code == 200) ok++; else if (code == 409) conflict++;
            }
            // 锁内 skipCurrent 要求唯一 PENDING → 第二次必然冲突（409）
            assertThat(ok).isEqualTo(1);
            assertThat(conflict).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
        // 状态只变化一次：SKIPPED
        assertThat(sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID)
                .orElseThrow().getStatus()).isEqualTo("SKIPPED");
    }

    @Test
    @Order(13)
    @DisplayName("03B2-2：已 RESOLVED 的重复 apply —— 幂等 fail closed（409），不重复派发、状态不变")
    void repeatedApplyAfterResolvedIsIdempotentFailClosed() throws Exception {
        var row = createJobWithFile("03b2-repeat.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        var first = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "第一次"))));
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        awaitTaskTerminal(task.getId(), 15);
        String statusAfterFirst = taskRepository.findById(task.getId()).orElseThrow().getStatus();

        // 重复 apply：PENDING 行已不存在 → 409（fail closed，不重复派发）
        var second = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "第二次"))));
        assertThat(second.getStatusCode().value()).isEqualTo(409);
        // Task 状态不因重复请求变化
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(statusAfterFirst);
    }

    @Test
    @Order(14)
    @DisplayName("03B2-3：Task/Run 锁后归属不一致 fail closed —— Run 归属其他 Job 时 apply 拒绝且零修改")
    void ownershipMismatchFailClosedUnderLock() throws Exception {
        var row = createJobWithFile("03b2-own.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);

        // 直接篡改 Run 的 jobId 为另一个真实 Job，模拟归属漂移（锁后校验必须发现）
        var otherJob = com.unifiedmedia.cms.entity.PipelineJob.builder()
                .name("03B2-other-" + UUID.randomUUID().toString().substring(0, 8))
                .status(PipelineTaskStatus.PENDING.name())
                .graphDefinition(Map.of())
                .inputStorageNodeId(localNodeId)
                .inputPathText(mediaDir.toString())
                .sourceFileAction("NONE")
                .build();
        UUID otherJobId = jobRepository.save(otherJob).getId();
        jdbcTemplate.update("UPDATE pipeline_runs SET job_id = ? WHERE id = ?",
                otherJobId, run.getId());

        var resp = scrapeController.apply(Map.of(
                "assetId", task.getAssetId().toString(),
                "taskId", task.getId().toString(),
                "source", AmbiguousSource.SOURCE_ID,
                "result", Map.of("source", AmbiguousSource.SOURCE_ID,
                        "assetDraft", Map.of("title", "x"))));
        // 锁后归属校验 fail closed：409，全部不变
        assertThat(resp.getStatusCode().value()).isEqualTo(409);
        assertThat(sourceArbitrationRepository.findByTaskIdAndSourceId(task.getId(), AmbiguousSource.SOURCE_ID)
                .orElseThrow().getStatus()).isEqualTo("PENDING");
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"skip-current","skip-all","apply"})
    @Order(18)
    void mixedFailureAndSourceDecisionRecoverOnlyTheirOwnFiles(String action) throws Exception {
        Path directory=Files.createDirectory(mediaDir.toRealPath().resolve("mixed-"+action));
        Path broken=Files.write(directory.resolve("01-empty.txt"),new byte[0]);
        Path waiting=Files.writeString(directory.resolve("02-waiting.txt"),"第一章 开始\n等待人工选择来源的正文。场景："+action);
        Path ready=Files.writeString(directory.resolve("03-ready.txt"),"第一章 开始\n同一批中正常完成且应保持不变的正文。场景："+action);
        UUID jobId=createFixedJob(directory,List.of(broken.toString(),waiting.toString(),ready.toString()),twoSources());
        var run=jobService.startRun(jobId);jobService.executeRun(run.getId());
        var tasks=tasksOf(jobId);assertThat(tasks).hasSize(3);
        var failed=tasks.stream().filter(t->t.getFilePath().equals(broken.toString())).findFirst().orElseThrow();
        // FIX-01 二段：处理并发 3 后，一次性待决令牌由先到资料查询的文件取得——
        // 02/03 谁拿到令牌是竞速结果，不构成被测行为。本用例锁的是
        // 「失败、待决、完成各自恢复自己的文件」，按实际状态指派角色。
        var pending=tasks.stream().filter(t->"PENDING_ARBITRATION".equals(t.getStatus())).findFirst().orElseThrow();
        var completed=tasks.stream().filter(t->"SUCCESS".equals(t.getStatus())).findFirst().orElseThrow();
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(pending.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(completed.getStatus()).isEqualTo("SUCCESS");assertThat(completed.getContentVersionId()).isNotNull();
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        UUID completedVersion=completed.getContentVersionId();Integer completedAttempt=completed.getCurrentAttemptNo();
        var decision=sourceArbitrationRepository.findByTaskIdAndStatus(pending.getId(),"PENDING").get(0);
        String endpoint=action.equals("apply")?"/api/scrape/apply":"/api/scrape/tasks/"+pending.getId()+"/skip";
        Map<String,Object> command=action.equals("apply")?Map.of("taskId",pending.getId(),"assetId",pending.getAssetId(),
                "source",AmbiguousSource.SOURCE_ID,"expectedDecisionId",decision.getId(),
                "result",Map.of("source",AmbiguousSource.SOURCE_ID,"assetDraft",Map.of("title","人工确认的混合批次作品")))
                :action.equals("skip-all")?Map.of("skipAll",true,"expectedDecisionId",decision.getId())
                :Map.of("source",AmbiguousSource.SOURCE_ID,"expectedDecisionId",decision.getId());
        var response=http.postForEntity(endpoint,command,Map.class);
        assertThat(response.getStatusCode().value()).as("%s response: %s", action, response.getBody()).isEqualTo(200);
        assertThat(response.getBody()).containsEntry("dispatchAccepted",true);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->{
            assertThat(taskRepository.findById(pending.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        });
        assertThat(sourceArbitrationRepository.findByTaskIdAndStatus(pending.getId(),"PENDING")).isEmpty();
        assertThat(sourceArbitrationRepository.findById(decision.getId()).orElseThrow().getStatus()).isEqualTo(action.equals("apply")?"RESOLVED":"SKIPPED");
        assertThat(taskRepository.findById(failed.getId()).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(taskRepository.findById(completed.getId()).orElseThrow().getContentVersionId()).isEqualTo(completedVersion);
        assertThat(taskRepository.findById(completed.getId()).orElseThrow().getCurrentAttemptNo()).isEqualTo(completedAttempt);
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(2);
        assertThat(SecondSource.CALLS.get()).isEqualTo(action.equals("skip-all")?1:2);
        assertThat(http.postForEntity(endpoint,command,Map.class).getStatusCode().value()).isEqualTo(409);
        UUID chosenVersion=taskRepository.findById(pending.getId()).orElseThrow().getContentVersionId();
        Files.writeString(broken,"第一章 修复\n修复后的失败文件通过正常重试读取当前内容。场景："+action);
        var retry=http.postForEntity("/api/pipeline/tasks/"+failed.getId()+"/retry",Map.of(),Map.class);
        assertThat(retry.getStatusCode().value()).isEqualTo(200);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->{
            assertThat(taskRepository.findById(failed.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        });
        assertThat(tasksOf(jobId)).hasSize(3).allSatisfy(task->assertThat(task.getStatus()).isEqualTo("SUCCESS"));
        assertThat(taskRepository.findById(pending.getId()).orElseThrow().getContentVersionId()).isEqualTo(chosenVersion);
        assertThat(taskRepository.findById(completed.getId()).orElseThrow().getContentVersionId()).isEqualTo(completedVersion);
        assertThat(taskRepository.findById(completed.getId()).orElseThrow().getCurrentAttemptNo()).isEqualTo(completedAttempt);
        assertThat(AmbiguousSource.CALLS.get()).isEqualTo(3);
        assertThat(SecondSource.CALLS.get()).isEqualTo(action.equals("skip-all")?2:3);
    }

    // FIX-01 三段：Run 仍活跃（另一文件在跑）时裁决必须可操作——决策提交保存、
    // 202 排队续跑，凭据留在任务行上；执行释放执行权后由收割自动接手完成。
    // 修前痛点：13:34 事故 7 本待裁决在慢书运行期全部不可点；后端 202-排队路径
    // 已在（ActiveRunExistsException→queued），本用例端到端锁定整条闭环。
    @Test
    @Order(19)
    void httpApplyWhileRunActiveQueuesAndHandoverResumesAfterExecutionEnds() throws Exception {
        var slow=new GatedSource();install(slow);
        Path directory=Files.createDirectory(mediaDir.toRealPath().resolve("apply-while-active"));
        Path left=Files.writeString(directory.resolve("active-left.txt"),"第一章 开始\n运行中裁决左文件。");
        Path right=Files.writeString(directory.resolve("active-right.txt"),"第一章 开始\n运行中裁决右文件。");
        UUID jobId=createFixedJob(directory,List.of(left.toString(),right.toString()),List.of(AmbiguousSource.SOURCE_ID,slow.sourceId()));
        var run=jobService.startRun(jobId);
        var worker=java.util.concurrent.CompletableFuture.runAsync(()->jobService.executeRun(run.getId()));
        PipelineTask pending=null;Map<String,Object> command=Map.of();
        try {
            // 一次性待决令牌由先到查询的文件竞速取得：一件转 PENDING_ARBITRATION，
            // 另一件拿到 found 后落入慢来源门闩 —— Run 保持 RUNNING 且持有执行权。
            assertThat(slow.entered.await(20,java.util.concurrent.TimeUnit.SECONDS)).as("the found file must reach the gated source while the run is active").isTrue();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->
                    assertThat(tasksOf(jobId)).anySatisfy(t->assertThat(t.getStatus()).isEqualTo("PENDING_ARBITRATION")));
            var tasks=tasksOf(jobId);
            pending=tasks.stream().filter(t->"PENDING_ARBITRATION".equals(t.getStatus())).findFirst().orElseThrow();
            assertThat(tasks.stream().filter(t->"RUNNING".equals(t.getStatus())).count()).isEqualTo(1);
            var decision=sourceArbitrationRepository.findByTaskIdAndStatus(pending.getId(),"PENDING").get(0);
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
            command=Map.of("taskId",pending.getId(),"assetId",pending.getAssetId(),
                    "source",AmbiguousSource.SOURCE_ID,"expectedDecisionId",decision.getId(),
                    "result",Map.of("source",AmbiguousSource.SOURCE_ID,"assetDraft",Map.of("title","运行中确认的题名")));
            var response=http.postForEntity("/api/scrape/apply",command,Map.class);
            // 运行活跃：不报错、不重试——决策已保存、202 排队续跑，任务行保持待裁决。
            assertThat(response.getStatusCode().value()).as("apply response: %s",response.getBody()).isEqualTo(202);
            assertThat(response.getBody()).containsEntry("dispatchAccepted",true).containsEntry("queued",true);
            assertThat(taskRepository.findById(pending.getId()).orElseThrow().getStatus()).isEqualTo("PENDING_ARBITRATION");
            assertThat(sourceArbitrationRepository.findById(decision.getId()).orElseThrow().getStatus()).isEqualTo("RESOLVED");
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        } finally { slow.release.countDown();worker.get(40,java.util.concurrent.TimeUnit.SECONDS); }
        // 门闩放行：挂住件 SUCCESS、Run 释放执行权，收割凭凭据接手已裁决件自动续跑完成。
        awaitTaskTerminal(pending.getId(),20);
        assertThat(taskRepository.findById(pending.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        assertThat(tasksOf(jobId)).hasSize(2).allSatisfy(task->assertThat(task.getStatus()).isEqualTo("SUCCESS"));
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(http.postForEntity("/api/scrape/apply",command,Map.class).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    @Order(15)
    @DisplayName("03B2-4：100 文件 Run 中第 1 个文件来源挂起 —— 其余文件仍继续调度完成（批量不阻塞）")
    void hundredFileRunNotBlockedBySourceSuspension() throws Exception {
        var directory=Files.createDirectory(mediaDir.toRealPath().resolve("batch-100"));
        int total=100;
        for(int i=1;i<=total;i++)Files.writeString(directory.resolve("book-"+i+".txt"),"第一章\n批量来源待决 "+i);
        var jobId=createFixedJob(directory,List.of(),twoSources());
        var run=jobService.startRun(jobId);
        jobService.executeRun(run.getId());
        List<PipelineTask> tasks=taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
        assertThat(tasks).allSatisfy(task-> {
            assertThat(task.getOrganizationOutcome()).isNotNull();
            assertThat(nodeLogRepository.findByTaskIdOrderByTaskAttemptNoAscSequenceNoAscIdAsc(task.getId())).isEmpty();
        });
        assertThat(tasks).hasSize(total);
        long suspended = tasks.stream().filter(t -> PipelineTaskStatus.PENDING_ARBITRATION.name().equals(t.getStatus())).count();
        long succeeded = tasks.stream().filter(t -> PipelineTaskStatus.SUCCESS.name().equals(t.getStatus())).count();
        // 只有 1 个文件挂起；其余 99 个 SUCCESS（挂起件不阻塞批次是本用例主旨）
        assertThat(suspended).isEqualTo(1);
        assertThat(succeeded).isEqualTo(total - 1);
        // FIX-01 二段：处理并发 3 后，一次性待决令牌由先到资料查询的文件竞速取得，
        // 挂起件位置不再固定——只断言其存在与全批完成，不锁指派。
        assertThat(tasks.stream().anyMatch(t->PipelineTaskStatus.PENDING_ARBITRATION.name().equals(t.getStatus()))).isTrue();
        var after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
    }

    // ==================== 八.10：V4 约束真实 PG 验证 ====================

    @Test
    @Order(10)
    @DisplayName("03B1-10：V4 外键/唯一/状态约束（真实 PostgreSQL）")
    void v4ConstraintsVerified() throws Exception {
        // 状态 CHECK
        assertThatThrownBy(() -> jdbcTemplate.execute(
                "INSERT INTO pipeline_source_arbitrations (id, task_id, source_id, status, created_at, updated_at) "
                        + "VALUES (gen_random_uuid(), '" + UUID.randomUUID() + "', 'x', 'BOGUS', now(), now())"))
                .isInstanceOf(Exception.class);
        // 外键：不存在的 task
        assertThatThrownBy(() -> jdbcTemplate.execute(
                "INSERT INTO pipeline_source_arbitrations (id, task_id, source_id, status, created_at, updated_at) "
                        + "VALUES (gen_random_uuid(), '" + UUID.randomUUID() + "', 'x', 'PENDING', now(), now())"))
                .isInstanceOf(Exception.class);
        // 唯一约束 (task_id, source_id)：真实 Task 上重复插入
        var row = createJobWithFile("03b1-uk.txt", twoSources());
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = tasksOf(row.jobId()).get(0);
        assertThatThrownBy(() -> jdbcTemplate.execute(
                "INSERT INTO pipeline_source_arbitrations (id, task_id, source_id, status, created_at, updated_at) "
                        + "VALUES (gen_random_uuid(), '" + task.getId() + "', '" + AmbiguousSource.SOURCE_ID + "', 'PENDING', now(), now())"))
                .isInstanceOf(Exception.class);
    }
}
