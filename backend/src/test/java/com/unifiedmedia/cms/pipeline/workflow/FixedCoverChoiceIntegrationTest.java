package com.unifiedmedia.cms.pipeline.workflow;

import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.service.AssetService;
import com.unifiedmedia.cms.service.PipelineJobService;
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

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Fixed cover decisions: actual HTTP bytes, persisted choices and resume through the fixed worker. */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=FixedCoverChoiceIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class FixedCoverChoiceIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "fixed_choice_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-choice-it-");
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
        registry.add("cms.remote-fetch.trusted-hosts", () -> "127.0.0.1");
    }

    @TempDir
    static Path mediaDir;
    @TempDir
    static Path outputDir;

    @Autowired com.unifiedmedia.cms.service.AssetDecisionService decisionService;
    @Autowired com.unifiedmedia.cms.controller.AssetDecisionController decisionController;
    @Autowired com.unifiedmedia.cms.controller.AssetDecisionResumeDispatcher dispatcher;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellation;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunService runService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @org.springframework.boot.test.mock.mockito.SpyBean Pf4jPluginManager pluginManager;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.unifiedmedia.cms.controller.AssetAttachmentController attachmentController;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired AssetRepository assetRepository;
    @Autowired AssetService assetService;
    @Autowired AssetAttachmentRepository assetAttachmentRepository;
    @Autowired com.unifiedmedia.cms.repository.StorageRoutingRepository routingRepository;
    @Autowired com.unifiedmedia.cms.service.StorageRoutingService routingService;

    static UUID localNodeId;
    static volatile String remoteTestImageUrl;
    static volatile boolean remoteTestServerHealthy = true;
    static volatile boolean emitCoverCandidate = true;

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    /** 本地 HTTP 候选；候选是否存在与下载响应是否成功分别控制。 */
    static class CoverSource implements BookMetadataPlugin {
        @Override public String sourceId(){return "cover-fixture";}
        @Override public Declaration declaration() {
            return new Declaration("FixtureCover","测试封面来源",true,
                    new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()),Set.of());
        }
        @Override public Result lookup(Input input) {
            return new Result(Status.FOUND,Map.of("title",FieldValue.of(input.title(),Confidence.HIGH)),
                    emitCoverCandidate?remoteTestImageUrl:null,true,List.of(),null);
        }
    }

    private record JobRow(UUID jobId,Path filePath) {}
    private JobRow createJobWithFile(String name) throws Exception {
        var file=mediaDir.toRealPath().resolve(name);
        Files.writeString(file,"第一章\n封面测试 "+name);
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var result=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,file.getParent().toString()),
                Map.of(),Map.of(),List.of(file.toString())));
        var job=jobRepository.findById(result.id()).orElseThrow();
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("sources",List.of("cover-fixture"));request.put("requiredFields",List.of("title"));
        request.put("selectionPolicies",Map.of("cover",Map.of("autoSelectThreshold",0.9,"minimumLeadMargin",0.2,
                "missingPolicy","WARN","invalidCandidatePolicy","DISCARD","sourceReliability",Map.of("cover-fixture",0.5))));
        job.setBookRequest(request);jobRepository.saveAndFlush(job);
        return new JobRow(job.getId(),file);
    }
    private void executeFile(com.unifiedmedia.cms.entity.PipelineJob job,UUID runId,Path file) {
        jobService.executeRun(runId);
        assertThat(runRepository.findById(runId).orElseThrow().getCompiledPlanSnapshot()).isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runId)).singleElement().satisfies(task-> {
            assertThat(task.getOrganizationOutcome()).isNotNull();
            assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
        });
    }

    @BeforeEach
    void seed() throws Exception {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地-03C-COVER").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
            StorageNode outNode = StorageNode.builder()
                    .name("IT-输出-03C-COVER").providerType("LOCAL")
                    .autoSwitchThreshold(0L)
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            StorageNode savedOut = storageNodeRepository.save(outNode);
            routingRepository.save(routing("IMAGE", "COVER", savedOut));
            routingRepository.save(routing("IMAGE", "ALL", savedOut));
            routingService.refreshCache();
        }
        var source=new CoverSource();
        org.mockito.Mockito.doReturn(Map.of(source.sourceId(),new Pf4jPluginManager.MetadataCapability("fixture-cover","1",source)))
                .when(pluginManager).captureBookMetadata();
        org.mockito.Mockito.doAnswer(invocation->{
            @SuppressWarnings("unchecked")
            var settings=new LinkedHashMap<String,Pf4jPluginManager.SettingsCapability>(
                    (Map<String,Pf4jPluginManager.SettingsCapability>)invocation.callRealMethod());
            settings.put("FixtureCover",new Pf4jPluginManager.SettingsCapability("fixture-cover","1",
                    new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("FixtureCover",source.declaration().globalConfiguration())));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
        remoteTestServerHealthy = true;
    }

    private static com.unifiedmedia.cms.entity.StorageRouting routing(String category, String role, StorageNode node) {
        var r = new com.unifiedmedia.cms.entity.StorageRouting();
        r.setMediaCategory(category);
        r.setAttachmentRole(role);
        r.setPrimaryNode(node);
        r.setOutputDirectory(outputDir.toString());
        r.setPathTemplate("{{category}}/{{role}}/{{material.fileName}}");
        r.setPriority(10);
        return r;
    }

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScL2aQAAAABJRU5ErkJggg==");

    /** 启动本地 HTTP 封面服务器（带 token query；不触网）。 */
    private HttpServer startCoverServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cover.png", exchange -> {
            if (!remoteTestServerHealthy) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, PNG.length);
            try (var body = exchange.getResponseBody()) { body.write(PNG); }
        });
        server.start();
        String token = "token=secret-do-not-persist";
        remoteTestImageUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/cover.png?" + token;
        return server;
    }

    private PipelineTask pending() throws Exception {
        var row=createJobWithFile(UUID.randomUUID()+".txt");
        var run=jobService.startRun(row.jobId());executeFile(jobRepository.findById(row.jobId()).orElseThrow(),run.getId(),row.filePath());
        var task=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        assertThat(task.getContentVersionId()).isNotNull(); // Body is saved before attachment choice; no fake EPUB publication.
        assertThat(assetAttachmentRepository.findByAssetId(task.getAssetId())).isEmpty();
        assertThat(decisionService.listByTask(task.getId())).hasSize(1);
        return task;
    }
    private com.unifiedmedia.cms.service.AssetDecisionService.ResolveRequest choice(PipelineTask task,boolean dismiss) {
        var decision=decisionService.listByTask(task.getId()).get(0);
        var candidate=decisionService.readSummaries(decision.getSafeSummariesJson()).get(0).candidateId();
        return new com.unifiedmedia.cms.service.AssetDecisionService.ResolveRequest(decision.getDecisionId(),
                dismiss?List.of():List.of(candidate),dismiss);
    }
    private void awaitSuccess(PipelineTask task) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline) {
            if(runRepository.findById(task.getRunId()).orElseThrow().getStatus()==PipelineRunStatus.SUCCESS)break;
            Thread.sleep(100);
        }
        var after=taskRepository.findById(task.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo("SUCCESS");
        assertThat(after.getContentVersionId()).isEqualTo(task.getContentVersionId());
        assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
    }

    @Test void choiceIsPersistedAndHttpResolvePublishesOnlySelectedCover() throws Exception {
        var server=startCoverServer();
        try {
            var task=pending();var pick=choice(task,false);
            var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(decisionController).build();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                            "/api/pipeline/tasks/"+task.getId()+"/asset-decisions/resolve")
                    .contentType("application/json").content(json.writeValueAsString(
                            new com.unifiedmedia.cms.controller.AssetDecisionController.ResolveBatchRequest(List.of(pick)))))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            awaitSuccess(task);
            assertThat(assetAttachmentRepository.findByAssetId(task.getAssetId())).singleElement().satisfies(attachment-> {
                assertThat(attachment.getAttachmentRole()).isEqualTo("COVER");
                assertThat(String.valueOf(attachment.getSourceUrl())).doesNotContain("secret-do-not-persist");
            });
            var attachment=assetAttachmentRepository.findByAssetId(task.getAssetId()).get(0);
            assertThat(Files.readAllBytes(outputDir.resolve(attachment.getRelativePath()))).isEqualTo(PNG);
            assertThat(decisionService.listByTask(task.getId()).get(0).getStatus().name()).isEqualTo("RESOLVED");
        } finally {server.stop(0);}
    }
    @Test void dismissalFinishesWithoutAnEmptyCover() throws Exception {
        var server=startCoverServer();
        try {
            var task=pending();
            var response=decisionController.resolve(task.getId(),
                    new com.unifiedmedia.cms.controller.AssetDecisionController.ResolveBatchRequest(List.of(choice(task,true))));
            assertThat(response.getStatusCode().value()).isEqualTo(200);awaitSuccess(task);
            assertThat(assetAttachmentRepository.findByAssetId(task.getAssetId())).isEmpty();
        } finally {server.stop(0);}
    }
    @Test void concurrentSelectionActivatesOnceAndPublishesOnce() throws Exception {
        var server=startCoverServer();var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var task=pending();var pick=choice(task,false);
            var barrier=new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<Boolean> submit=()-> {
                barrier.await(10,java.util.concurrent.TimeUnit.SECONDS);
                return decisionService.resolveBatch(task.getId(),List.of(pick)).activated();
            };
            var one=pool.submit(submit);var two=pool.submit(submit);
            assertThat(List.of(one.get(15,java.util.concurrent.TimeUnit.SECONDS),two.get(15,java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true,false);
            assertThat(dispatcher.dispatchResume(task.getId())).isTrue();awaitSuccess(task);
            assertThat(assetAttachmentRepository.findByAssetId(task.getAssetId())).hasSize(1);
        } finally {pool.shutdownNow();server.stop(0);}
    }
    @Test void cancelBeforeSelectionRejectsResolveWithoutPublishing() throws Exception {
        var server=startCoverServer();
        try {
            var task=pending();var pick=choice(task,false);
            cancellation.cancel(task.getRunId(),"取消封面选择");
            assertThat(decisionController.resolve(task.getId(),
                    new com.unifiedmedia.cms.controller.AssetDecisionController.ResolveBatchRequest(List.of(pick)))
                    .getStatusCode().value()).isEqualTo(409);
            assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("CANCELLED");
            assertThat(assetAttachmentRepository.findByAssetId(task.getAssetId())).isEmpty();
        } finally {server.stop(0);}
    }
    @Test
    void fileCacheSettingsPersistWithoutDeletingRecoveryWorkspaces() throws Exception {
        var settings = applicationContext.getBean(com.unifiedmedia.cms.resources.FileCacheSettingsService.class);
        var management = applicationContext.getBean(com.unifiedmedia.cms.resources.FileResourceManagement.class);
        var cache = applicationContext.getBean(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class);
        var temporary = applicationContext.getBean(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class);
        var previous = settings.get();
        Path workspaceRoot = fixtureRoot.resolve("resources").resolve("workspaces");
        Files.createDirectories(workspaceRoot);
        long before;
        try (var paths = Files.walk(workspaceRoot)) { before = paths.filter(Files::isRegularFile).count(); }
        Path borrowed = cache.acquire(new com.unifiedmedia.cms.pipeline.spi.FileContentCache.ContentIdentity(
                "e".repeat(64), "settings-fixture.txt"), path -> Files.writeString(path, "cache fixture"));
        temporary.releaseFile(borrowed);
        assertThat(management.cacheRecords()).hasSize(1);
        try {
            var changed = new com.unifiedmedia.cms.resources.FileCachePolicy(false, 128, false);
            settings.save(changed);
            assertThat(settings.get()).isEqualTo(changed);
            assertThat(management.policy()).isEqualTo(changed);
            assertThat(management.cacheRecords()).isEmpty();
            try (var connection = applicationContext.getBean(javax.sql.DataSource.class).getConnection();
                 var statement = connection.prepareStatement("SELECT setting_value::text FROM app_settings WHERE setting_key = ?")) {
                statement.setString(1, "file_cache");
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(rows.getString(1));
                    assertThat(json.path("enabled").asBoolean()).isFalse();
                    assertThat(json.path("maxBytes").asLong()).isEqualTo(128);
                    assertThat(rows.next()).isFalse();
                }
            }
            try (var paths = Files.walk(workspaceRoot)) { assertThat(paths.filter(Files::isRegularFile).count()).isEqualTo(before); }
        } finally { settings.save(previous); }
    }
}
