package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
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
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.DefaultUriBuilderFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BOOK☆WALKER 单卷裁决宿主闭环回归（隔离 PostgreSQL + 真实 HTTP 入口 + 受控来源响应）：
 * 自动整理查整部《粉紅理論》/Chaoplanoy，BOOK☆WALKER 仅返回同作者全角卷号单卷《粉紅理論（１）》：
 * 1. 不得自动采用（即使是唯一候选），任务停在 PENDING_ARBITRATION；
 * 2. GET /api/scrape/tasks/{taskId}/arbitration-context 可见原始全角单卷标题、作者、来源条目 ID 和单卷提示；
 * 3. POST /api/scrape/apply 人工确认采用后，任务恢复完成且 GET /api/assets/{assetId}/detail 保留已选来源条目 ID。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.allow-bean-definition-overriding=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = BookwalkerSingleVolumeArbitrationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class BookwalkerSingleVolumeArbitrationIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "bw_sv_arb_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("bw-sv-arb-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建单卷裁决一次性测试数据库", e);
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

    @LocalServerPort int port;
    private RestTemplate rest;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirectories;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @SpyBean Pf4jPluginManager pluginManager;

    @TempDir Path tempDir;

    private UUID localNodeId;
    private Path libRoot;

    @BeforeEach
    void setup() throws Exception {
        Mockito.reset(pluginManager);
        rest = new RestTemplate(new org.springframework.http.client.SimpleClientHttpRequestFactory());
        rest.setUriTemplateHandler(new DefaultUriBuilderFactory("http://127.0.0.1:" + port));
        rest.setErrorHandler(new DefaultResponseErrorHandler() {
            @Override public boolean hasError(org.springframework.http.client.ClientHttpResponse response) { return false; }
        });
        Path canonical = tempDir.toRealPath();
        libRoot = canonical.resolve("lib-" + UUID.randomUUID().toString().substring(0, 6));
        Path metaRoot = canonical.resolve("meta-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(libRoot);
        Files.createDirectories(metaRoot);

        StorageNode node = storageNodes.save(StorageNode.builder()
                .name("BW-Local-" + UUID.randomUUID().toString().substring(0, 6))
                .providerType("LOCAL")
                .autoSwitchThreshold(0L)
                .isReadonly(false)
                .connectionConfig("{}")
                .build());
        localNodeId = node.getId();

        MediaLibrary lib = libraries.save(MediaLibrary.builder()
                .name("BW单卷裁决书库-" + UUID.randomUUID().toString().substring(0, 6))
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
                .displayName("BW书库目录")
                .build());
    }

    @Test
    @SuppressWarnings("unchecked")
    void wholeBookQueryWithBookwalkerSingleVolumeWaitsForManualArbitrationAndRetainsAdoptedSourceId() throws Exception {
        Path inputDir = tempDir.toRealPath().resolve("in-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(inputDir);
        Path bookFile = Files.writeString(inputDir.resolve("粉紅理論_Chaoplanoy.txt"),
                "书名：粉紅理論\n作者：Chaoplanoy\n\n第一章 相遇\n这是测试正文第一段内容。\n", StandardCharsets.UTF_8);

        var realBw = pluginManager.captureBookMetadata().get("bookwalker");
        String bwPluginId = realBw != null ? realBw.pluginId() : "bookwalker-scraper";
        String bwPluginVer = realBw != null ? realBw.version() : "1.0.0";

        BookMetadataPlugin controlledBookwalker = new BookMetadataPlugin() {
            @Override public String sourceId() { return "bookwalker"; }
            @Override public Declaration declaration() {
                return new Declaration("BookwalkerMetadataSource", "BOOK☆WALKER 台灣漫讀", true,
                        new PluginConfigurationSpec(List.of(ConfigFieldDef.secret("cookie", "Cookie"), ConfigFieldDef.sourcePriority()), Set.of()),
                        Set.of());
            }
            @Override public Result lookup(Input input) {
                if ("148360".equals(input.externalId())) {
                    return new Result(Status.FOUND, Map.of(
                            "title", FieldValue.of("粉紅理論（１）", Confidence.HIGH),
                            "author", FieldValue.of("Chaoplanoy", Confidence.HIGH),
                            "summary", FieldValue.of("BOOKWALKER单卷官方简介内容。", Confidence.HIGH),
                            "externalIds", FieldValue.of(List.of(Map.of(
                                    "source", "bookwalker",
                                    "identifier", "148360",
                                    "url", "https://www.bookwalker.com.tw/product/148360")), Confidence.HIGH)
                    ), null, true, List.of(), null);
                }
                var cand = new SourceArbitrationRequest.CandidateSummary(
                        "bookwalker", "148360", "粉紅理論（１）", List.of("Chaoplanoy"), null, "单卷条目");
                return new Result(Status.NEEDS_SELECTION, Map.of(), null, false,
                        List.of("仅找到同作品单卷条目，请人工确认是否采用"),
                        new SourceArbitrationRequest("bookwalker", input.title(), input.author(), 1,
                                List.of("粉紅理論（１）"), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED, List.of(cand)));
            }
        };

        var cap = new Pf4jPluginManager.MetadataCapability(bwPluginId, bwPluginVer, controlledBookwalker);
        Mockito.doReturn(Map.of("bookwalker", cap)).when(pluginManager).captureBookMetadata();
        Mockito.doAnswer(inv -> {
            var settings = new LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) inv.callRealMethod());
            var decl = controlledBookwalker.declaration();
            settings.put(decl.configurationId(), new Pf4jPluginManager.SettingsCapability(
                    cap.pluginId(), cap.version(),
                    new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(decl.configurationId(), decl.globalConfiguration())));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();

        // 1. 启动自动整理 -> 必须停在 PENDING_ARBITRATION，绝不能自动采用单卷候选
        ProductJobRequest startReq = new ProductJobRequest(
                "BOOKWALKER单卷裁决测试",
                new ProductJobRequest.StoragePath(localNodeId, inputDir.toString()),
                Map.of("metadata." + bwPluginId + ".bookwalker", true, "analysis.ai", false, "internetSupplement", false),
                Map.of(),
                List.of(bookFile.toString()),
                null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toString()),
                "COPY", List.of(), null);
        ResponseEntity<Map> startResp = rest.postForEntity("/api/products/novel-organizer/start", startReq, Map.class);
        assertThat(startResp.getStatusCode()).as("start body=%s", startResp.getBody()).isEqualTo(HttpStatus.OK);
        UUID runId = UUID.fromString(String.valueOf(startResp.getBody().get("runId")));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        });
        PipelineTask task = tasks.findByRunIdOrderByCreatedAtAsc(runId).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");

        // 2. 查询裁决上下文 -> 候选可见，保留完整单卷标题、作者、来源条目 ID 和单卷提示
        ResponseEntity<Map> ctxResp = rest.getForEntity("/api/scrape/tasks/" + task.getId() + "/arbitration-context", Map.class);
        assertThat(ctxResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(ctxResp.getBody().get("arbitrationReason"))).contains("单卷");
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) ctxResp.getBody().get("candidates");
        assertThat(candidates).hasSize(1);
        Map<String, Object> cand = candidates.get(0);
        assertThat(cand.get("source")).isEqualTo("bookwalker");
        assertThat(cand.get("externalId")).isEqualTo("148360");
        Map<String, Object> assetDraft = (Map<String, Object>) cand.get("assetDraft");
        assertThat(assetDraft.get("title")).isEqualTo("粉紅理論（１）");
        assertThat(String.valueOf(assetDraft.get("pendingCreators"))).contains("Chaoplanoy");
        Map<String, Object> extraData = (Map<String, Object>) cand.get("extraData");
        assertThat(String.valueOf(extraData.get("edition"))).contains("单卷");

        // 3. 人工采用该单卷候选 -> 任务继续执行并完成
        Map<String, Object> applyPayload = new LinkedHashMap<>();
        applyPayload.put("taskId", task.getId().toString());
        applyPayload.put("assetId", task.getAssetId().toString());
        applyPayload.put("source", "bookwalker");
        if (ctxResp.getBody().get("pendingDecisionId") != null) {
            applyPayload.put("expectedDecisionId", ctxResp.getBody().get("pendingDecisionId").toString());
        }
        applyPayload.put("result", cand);
        ResponseEntity<Map> applyResp = rest.postForEntity("/api/scrape/apply", applyPayload, Map.class);
        assertThat(applyResp.getStatusCode()).as("apply body=%s", applyResp.getBody()).isEqualTo(HttpStatus.OK);

        // 4. 任务恢复完成且资产详情保留已选来源条目 ID（148360）、原始全角单卷标题与作者
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            PipelineTask doneTask = tasks.findById(task.getId()).orElseThrow();
            assertThat(doneTask.getStatus()).isEqualTo("SUCCESS");
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
            ResponseEntity<Map> detail = rest.getForEntity("/api/assets/" + doneTask.getAssetId() + "/detail", Map.class);
            assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
            String bodyText = String.valueOf(detail.getBody());
            assertThat(bodyText).contains("148360");
            assertThat(bodyText).contains("bookwalker");
            assertThat(bodyText).contains("粉紅理論（１）");
            assertThat(bodyText).contains("Chaoplanoy");
        });
    }
}
