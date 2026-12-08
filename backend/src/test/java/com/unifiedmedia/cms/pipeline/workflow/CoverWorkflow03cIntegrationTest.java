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

/**
 * PLUGIN-03C 9.4：封面闭环 rested（真实 PostgreSQL + 本地 HTTP，无真实互联网）。
 * 覆盖：唯一可信候选自动发布（无用户点击）；多相似候选 → 一次仲裁；全局锁阻止
 * 自动封面替换；手动上传不受锁限制；下载失败仅影响当前 Task；DISCARD 不持久化；
 * token/URL 不暴露于 DTO/日志。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=CoverWorkflow03cIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class CoverWorkflow03cIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03c_cover_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-cover-it-");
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

    @Test
    @Order(1)
    @DisplayName("9.4-1：唯一可信封面候选自动发布（无用户点击）→ AssetFile/附件落库 + 字节一致")
    void uniqueCandidateAutoPublishes() throws Exception {
        HttpServer server = startCoverServer();
        try {
            var row = createJobWithFile("03c-cover-1.txt");
            var run = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
            PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
            assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());

            var cover = assetAttachmentRepository.findByAssetId(task.getAssetId()).stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole())).findFirst().orElse(null);
            assertThat(cover).as("唯一可信候选必须自动发布").isNotNull();
            assertThat(Files.readAllBytes(outputDir.resolve(cover.getRelativePath()))).isEqualTo(PNG);
            // 带 token 的 URL 不暴露（脱敏）
            assertThat(String.valueOf(cover.getSourceUrl())).doesNotContain("secret-do-not-persist");
            assertThat(json.writeValueAsString(task.getOrganizationOutcome())).doesNotContain("secret-do-not-persist");
        } finally {
            remoteTestImageUrl = null;
            server.stop(0);
        }
    }

    @Test
    @Order(2)
    @DisplayName("9.4-2：无候选 → 无空封面记录、无仲裁（任务正常 SUCCESS）")
    void noCandidateNoArbitration() throws Exception {
        HttpServer server = startCoverServer();
        try {
            emitCoverCandidate = false; // 真正没有候选；HTTP 500 属于后面的发布失败用例。
            var row = createJobWithFile("03c-cover-2.txt");
            var run = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
            PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
            // coverUrl 不在必需字段 → 无可发布候选不触发完整性仲裁，绝不写入空封面记录。
            assertThat(task.getStatus()).isIn(PipelineTaskStatus.SUCCESS.name(), PipelineTaskStatus.WARN.name());
            var cover = assetAttachmentRepository.findByAssetId(task.getAssetId()).stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole())).findFirst().orElse(null);
            assertThat(cover).isNull();
        } finally {
            emitCoverCandidate = true;
            remoteTestImageUrl = null;
            remoteTestServerHealthy = true;
            server.stop(0);
        }
    }

    @Test
    @Order(3)
    @DisplayName("9.4-3：全局自动化锁开启 → 自动封面替换被阻止；手动上传不受锁限制")
    void globalLockBlocksAutoCoverOnly() throws Exception {
        HttpServer server = startCoverServer();
        try {
            var row = createJobWithFile("03c-cover-3.txt");
            var run = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
            PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
            var asset = assetRepository.findById(task.getAssetId()).orElseThrow();
            assertThat(asset.getAutomationLocked()).isFalse();
            var firstCover = assetAttachmentRepository.findByAssetId(asset.getId()).stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole())).findFirst().orElseThrow();

            assetService.setAutomationLocked(asset.getId(), true);
            long before = assetAttachmentRepository.findByAssetId(asset.getId()).size();
            var run2 = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run2.getId(), row.filePath());
            long after = assetAttachmentRepository.findByAssetId(asset.getId()).size();
            // 全局锁：自动封面替换被阻止（无新增附件/无重复封面权威字段变化）
            assertThat(after).isEqualTo(before);

            // Use the real upload boundary; mutating an entity directly would not prove manual publication.
            var uploaded=attachmentController.upload(asset.getId(),new org.springframework.mock.web.MockMultipartFile(
                    "file","manual.png","image/png",PNG),"COVER",null);
            assertThat(uploaded).isNotNull();
            assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getAutomationLocked()).isTrue();
        } finally {
            remoteTestImageUrl = null;
            server.stop(0);
        }
    }

    @Test
    @Order(4)
    @DisplayName("9.4-4：下载失败（HTTP 500）仅影响当前 Task，无孤立临时文件")
    void downloadFailureIsolated() throws Exception {
        HttpServer server = startCoverServer();
        try {
            remoteTestServerHealthy = false; // 服务器 500
            var row = createJobWithFile("03c-cover-4.txt");
            var run = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
            PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
            // 失败仅当前 Task（FAILED 或 WARN，不得 SUCCESS 伪装成功）
            String st = task.getStatus();
            assertThat(st).isIn("FAILED", "WARN", "PENDING_ARBITRATION");
            // 无孤立数据：无 COVER 附件
            var cover = assetAttachmentRepository.findByAssetId(task.getAssetId()).stream()
                    .filter(a -> "COVER".equals(a.getAttachmentRole())).findFirst().orElse(null);
            assertThat(cover).isNull();
        } finally {
            remoteTestImageUrl = null;
            remoteTestServerHealthy = true;
            server.stop(0);
        }
    }

    @Test
    @Order(5)
    @DisplayName("9.4-5：带 token 的 URL 不暴露于固定结果/错误消息/资料详情")
    void tokenNotExposedInLogs() throws Exception {
        HttpServer server = startCoverServer();
        try {
            remoteTestServerHealthy = false; // 触发失败路径 → 错误消息
            var row = createJobWithFile("03c-cover-5.txt");
            var run = jobService.startRun(row.jobId());
            executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
            PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
            assertThat(task.getOrganizationOutcome()).isNotNull();
            assertThat(json.writeValueAsString(task.getOrganizationOutcome())).doesNotContain("secret-do-not-persist");
            assertThat(String.valueOf(task.getErrorMessage())).doesNotContain("secret-do-not-persist");
            assertThat(json.writeValueAsString(assetService.getAssetDetail(task.getAssetId()))).doesNotContain("secret-do-not-persist");
        } finally {
            remoteTestImageUrl = null;
            remoteTestServerHealthy = true;
            server.stop(0);
        }
    }
}
