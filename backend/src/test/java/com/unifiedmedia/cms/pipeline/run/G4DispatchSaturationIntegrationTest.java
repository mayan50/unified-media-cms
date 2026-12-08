package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G4 异步派发饱和完整入口回归（真实隔离 PostgreSQL + 真实 Spring @Async 代理与可控饱和线程池）：
 * 1. 批量启动（POST /api/products/novel-organizer/start）遇 TaskRejectedException -> 503 + Run/Job FAILED 不悬挂 -> POST /api/pipeline/jobs/{jobId}/continue 正常完成；
 * 2. 单任务重试（POST /api/pipeline/tasks/{taskId}/retry）遇 TaskRejectedException -> 503 + Run/Task FAILED 不悬挂 -> 再次 retry 正常完成；
 * 3. 裁决恢复（POST /api/scrape/tasks/{taskId}/adopt）遇 TaskRejectedException -> 503 + Run/Task FAILED 不悬挂 -> 经既有 retry 入口恢复并保留已采用候选。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.allow-bean-definition-overriding=true")
@Import(G4DispatchSaturationIntegrationTest.ControllableAsyncConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = G4DispatchSaturationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class G4DispatchSaturationIntegrationTest {

    static final AtomicBoolean SATURATED = new AtomicBoolean(false);

    @TestConfiguration
    static class ControllableAsyncConfig {
        private final ThreadPoolTaskExecutor delegate;

        ControllableAsyncConfig() {
            this.delegate = new ThreadPoolTaskExecutor();
            this.delegate.setCorePoolSize(2);
            this.delegate.setMaxPoolSize(4);
            this.delegate.setQueueCapacity(32);
            this.delegate.setThreadNamePrefix("g4-async-");
            this.delegate.initialize();
        }

        @Bean(name = "pipelineTaskExecutor")
        @Primary
        public Executor pipelineTaskExecutor() {
            return command -> {
                if (SATURATED.get()) {
                    throw new TaskRejectedException("G4 simulated executor saturation");
                }
                delegate.execute(command);
            };
        }
    }

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "g4_sat_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("g4-sat-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 G4 一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("spring.main.allow-bean-definition-overriding", () -> "true");
        registry.add("cms.plugin.dir", () -> plugins.toString());
        registry.add("cms.content.root", () -> fixtureRoot.resolve("content").toString());
        registry.add("cms.resources.temporary-root", () -> fixtureRoot.resolve("resources").toString());
        registry.add("cms.organizer.automation-enabled", () -> "false");
        registry.add("cms.conversions.refresh.enabled", () -> "false");
        registry.add("cms.covers.refresh.enabled", () -> "false");
    }

    @org.springframework.boot.test.web.server.LocalServerPort int port;
    private org.springframework.web.client.RestTemplate rest;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirectories;
    @Autowired PipelineJobRepository jobs;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @SpyBean Pf4jPluginManager pluginManager;

    @TempDir Path tempDir;

    private UUID localNodeId;
    private Path libRoot;

    @BeforeEach
    void setup() throws Exception {
        SATURATED.set(false);
        Mockito.reset(pluginManager);
        rest = new org.springframework.web.client.RestTemplate(new org.springframework.http.client.SimpleClientHttpRequestFactory());
        rest.setUriTemplateHandler(new org.springframework.web.util.DefaultUriBuilderFactory("http://127.0.0.1:" + port));
        rest.setErrorHandler(new org.springframework.web.client.DefaultResponseErrorHandler() {
            @Override public boolean hasError(org.springframework.http.client.ClientHttpResponse response) { return false; }
        });
        Path canonical = tempDir.toRealPath();
        libRoot = canonical.resolve("lib-" + UUID.randomUUID().toString().substring(0, 6));
        Path metaRoot = canonical.resolve("meta-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(libRoot);
        Files.createDirectories(metaRoot);

        StorageNode node = storageNodes.save(StorageNode.builder()
                .name("G4-Local-" + UUID.randomUUID().toString().substring(0, 6))
                .providerType("LOCAL")
                .autoSwitchThreshold(0L)
                .isReadonly(false)
                .connectionConfig("{}")
                .build());
        localNodeId = node.getId();

        MediaLibrary lib = libraries.save(MediaLibrary.builder()
                .name("G4书库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK"))
                .displayOrder(1)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId)
                .formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString())
                .build());
        libraryDirectories.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId())
                .storageNodeId(localNodeId)
                .rootPath(libRoot.toString())
                .role("MEDIA_FORMAL")
                .displayName("G4书库目录")
                .build());
    }

    @Test
    void batchStartRetryAndArbitrationResumeRecoverCleanlyAfterExecutorSaturation() throws Exception {
        Path inputDir = tempDir.toRealPath().resolve("in-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(inputDir);
        Path book1 = Files.writeString(inputDir.resolve("饱和测试样书一_作者甲.txt"),
                "书名：饱和测试样书一\n作者：作者甲\n\n第一章 开始\n测试正文内容第一段。\n", StandardCharsets.UTF_8);
        Path book2 = Files.writeString(inputDir.resolve("饱和测试样书二_作者乙.txt"),
                "书名：饱和测试样书二\n作者：作者乙\n\n第一章 开始\n测试正文内容第二段。\n", StandardCharsets.UTF_8);

        var realDouban = pluginManager.captureBookMetadata().get("douban");
        String doubanPluginId = realDouban != null ? realDouban.pluginId() : "douban-scraper";
        String doubanPluginVer = realDouban != null ? realDouban.version() : "1.1.1";
        Mockito.doReturn(Map.of()).when(pluginManager).captureBookMetadata();

        // === 场景 1：批量启动（POST /api/products/novel-organizer/start）遇线程池饱和 ===
        SATURATED.set(true);
        ProductJobRequest startReq = new ProductJobRequest(
                "G4批量饱和测试",
                new ProductJobRequest.StoragePath(localNodeId, inputDir.toString()),
                Map.of("analysis.ai", false, "internetSupplement", false),
                Map.of(),
                List.of(book1.toString(), book2.toString()),
                null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toString()),
                "COPY", List.of(), null);

        ResponseEntity<Map> startResp = rest.postForEntity("/api/products/novel-organizer/start", startReq, Map.class);
        assertThat(startResp.getStatusCode()).as("body=%s", startResp.getBody()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        UUID jobId = UUID.fromString(String.valueOf(startResp.getBody().get("jobId")));
        UUID runId = UUID.fromString(String.valueOf(startResp.getBody().get("runId")));

        PipelineRun failedRun = runs.findById(runId).orElseThrow();
        assertThat(failedRun.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(failedRun.getErrorMessage()).contains("拒绝");
        assertThat(jobs.findById(jobId).orElseThrow().getStatus()).isEqualTo("FAILED");

        // 解除饱和后，通过既有 continue 入口续跑该失败批次 -> 完整成功
        SATURATED.set(false);
        ResponseEntity<Map> continueResp = rest.postForEntity("/api/pipeline/jobs/" + jobId + "/continue", null, Map.class);
        assertThat(continueResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            PipelineRun r = runs.findById(runId).orElseThrow();
            assertThat(r.getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);
            List<PipelineTask> runTasks = tasks.findByRunIdOrderByCreatedAtAsc(runId);
            assertThat(runTasks).hasSize(2);
            assertThat(runTasks).allSatisfy(t -> assertThat(t.getStatus()).isIn("SUCCESS", "WARN"));
        });

        // === 场景 2：单任务重试（POST /api/pipeline/tasks/{taskId}/retry）遇线程池饱和 ===
        PipelineTask sampleTask = tasks.findByRunIdOrderByCreatedAtAsc(runId).get(0);
        sampleTask.setStatus("FAILED");
        sampleTask.setErrorMessage("模拟前置失败");
        tasks.save(sampleTask);
        PipelineRun r2 = runs.findById(runId).orElseThrow();
        r2.setStatus(PipelineRunStatus.FAILED);
        runs.save(r2);

        SATURATED.set(true);
        ResponseEntity<Map> retrySatResp = rest.postForEntity(
                "/api/pipeline/tasks/" + sampleTask.getId() + "/retry", null, Map.class);
        assertThat(retrySatResp.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(retrySatResp.getBody().get("taskStatus")).isEqualTo("FAILED");
        assertThat(tasks.findById(sampleTask.getId()).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);

        // 解除饱和后再次调用同一 retry 入口 -> 正常成功
        SATURATED.set(false);
        ResponseEntity<Map> retryOkResp = rest.postForEntity(
                "/api/pipeline/tasks/" + sampleTask.getId() + "/retry", null, Map.class);
        assertThat(retryOkResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(tasks.findById(sampleTask.getId()).orElseThrow().getStatus()).isIn("SUCCESS", "WARN");
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);
        });

        // === 场景 3：裁决恢复（POST /api/scrape/tasks/{taskId}/adopt）遇线程池饱和 ===
        Path arbBook = Files.writeString(inputDir.resolve("多版本裁决样书_作者丙.txt"),
                "书名：多版本裁决样书\n作者：作者丙\n\n第一章 开始\n多版本测试正文。\n", StandardCharsets.UTF_8);

        BookMetadataPlugin stubSource = new BookMetadataPlugin() {
            @Override public String sourceId() { return "douban"; }
            @Override public Declaration declaration() {
                return new Declaration("douban", "豆瓣", false,
                        new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                                List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.sourcePriority()), Set.of()), Set.of());
            }
            @Override public Result lookup(Input input) {
                if ("db-edition-1".equals(input.externalId())) {
                    return new Result(Status.FOUND, Map.of(
                            "title", FieldValue.of("多版本裁决样书", Confidence.HIGH),
                            "author", FieldValue.of("作者丙", Confidence.HIGH),
                            "summary", FieldValue.of("第一版官方简介", Confidence.HIGH),
                            "externalIds", FieldValue.of(List.of(Map.of("source", "douban", "identifier", "db-edition-1")), Confidence.HIGH)
                    ), null, true, List.of(), null);
                }
                var c1 = new SourceArbitrationRequest.CandidateSummary(
                        "douban", "db-edition-1", "多版本裁决样书", List.of("作者丙"),
                        "第一版官方简介", "人民文学出版社 · 2020", "9787020000001", "人民文学出版社", "2020", "zh", 300, null, List.of(), List.of());
                var c2 = new SourceArbitrationRequest.CandidateSummary(
                        "douban", "db-edition-2", "多版本裁决样书", List.of("作者丙"),
                        "第二版官方简介", "上海译文出版社 · 2023", "9787532700002", "上海译文出版社", "2023", "zh", 320, null, List.of(), List.of());
                return new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                        new SourceArbitrationRequest("douban", input.title(), input.author(), 2,
                                List.of("多版本裁决样书", "多版本裁决样书"),
                                TitleMatchUtil.MatchReason.MULTIPLE_MATCHES, List.of(c1, c2)));
            }
        };
        var cap = new Pf4jPluginManager.MetadataCapability(doubanPluginId, doubanPluginVer, stubSource);
        Mockito.doReturn(Map.of("douban", cap)).when(pluginManager).captureBookMetadata();
        Mockito.doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            var settings = new java.util.LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) inv.callRealMethod());
            var decl = stubSource.declaration();
            settings.put(decl.configurationId(), new Pf4jPluginManager.SettingsCapability(
                    cap.pluginId(), cap.version(),
                    new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(decl.configurationId(), decl.globalConfiguration())));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();

        ProductJobRequest arbReq = new ProductJobRequest(
                "G4裁决饱和测试",
                new ProductJobRequest.StoragePath(localNodeId, inputDir.toString()),
                Map.of("analysis.ai", false, "internetSupplement", false,
                        "metadata." + cap.pluginId() + "." + stubSource.sourceId(), true),
                Map.of(),
                List.of(arbBook.toString()),
                null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toString()),
                "COPY", List.of(), null);
        ResponseEntity<Map> arbStart = rest.postForEntity("/api/products/novel-organizer/start", arbReq, Map.class);
        assertThat(arbStart.getStatusCode()).as("arbStart body=%s", arbStart.getBody()).isEqualTo(HttpStatus.OK);
        UUID arbRunId = UUID.fromString(String.valueOf(arbStart.getBody().get("runId")));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(runs.findById(arbRunId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        });
        PipelineTask arbTask = tasks.findByRunIdOrderByCreatedAtAsc(arbRunId).get(0);
        UUID arbTaskId = arbTask.getId();
        UUID arbAssetId = arbTask.getAssetId();

        // 读取裁决上下文里的已有候选，再注入裁决恢复派发饱和
        ResponseEntity<Map> ctxResp = rest.getForEntity("/api/scrape/tasks/" + arbTaskId + "/arbitration-context", Map.class);
        assertThat(ctxResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> arbCandidates = (List<Map<String, Object>>) ctxResp.getBody().get("candidates");
        assertThat(arbCandidates).isNotEmpty();
        Object pendingDecisionId = ctxResp.getBody().get("pendingDecisionId");

        SATURATED.set(true);
        Map<String, Object> applyPayload = new java.util.LinkedHashMap<>();
        applyPayload.put("taskId", arbTaskId.toString());
        applyPayload.put("assetId", arbAssetId.toString());
        applyPayload.put("source", "douban");
        if (pendingDecisionId != null) applyPayload.put("expectedDecisionId", pendingDecisionId.toString());
        applyPayload.put("result", arbCandidates.get(0));

        ResponseEntity<Map> adoptSatResp = rest.postForEntity("/api/scrape/apply", applyPayload, Map.class);
        assertThat(adoptSatResp.getStatusCode()).as("adoptSat body=%s", adoptSatResp.getBody()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(tasks.findById(arbTaskId).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(runs.findById(arbRunId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);

        // 解除饱和后，通过既有 retry 入口恢复该任务 -> 完成且保留已采用的 db-edition-1 资料
        SATURATED.set(false);
        ResponseEntity<Map> arbRetryResp = rest.postForEntity(
                "/api/pipeline/tasks/" + arbTaskId + "/retry", null, Map.class);
        assertThat(arbRetryResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            PipelineTask doneTask = tasks.findById(arbTaskId).orElseThrow();
            assertThat(doneTask.getStatus()).isIn("SUCCESS", "WARN");
            assertThat(runs.findById(arbRunId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);
            assertThat(doneTask.getAssetId()).isNotNull();
            ResponseEntity<Map> detail = rest.getForEntity("/api/assets/" + doneTask.getAssetId() + "/detail", Map.class);
            assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(String.valueOf(detail.getBody())).contains("第一版官方简介");
            assertThat(String.valueOf(detail.getBody())).contains("db-edition-1");
        });
    }
}
