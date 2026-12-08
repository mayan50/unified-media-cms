package com.unifiedmedia.cms.pipeline.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.InternetEvidenceExtractor;
import com.unifiedmedia.cms.plugin.InternetMetadataExtractionService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.product.OrganizerInternetService;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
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
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G3 互联网裁决补查并采用正式来源宿主闭环回归（隔离 PostgreSQL + 真实 HTTP 入口）：
 * 1. 任务进入 internet-metadata 待裁决；
 * 2. 通过正式混合搜索接口 POST /api/scrape/hybrid-search 查到豆瓣候选（4143051）；
 * 3. 通过 POST /api/scrape/apply 在同一任务、同一裁决 ID 上提交采用豆瓣候选；
 * 4. 重复提交同一裁决 ID 被 409 拒绝；
 * 5. 同一任务恢复完成（SUCCESS/WARN），资产保留豆瓣来源与条目 ID，全局设置不变且付费互联网搜索调用次数不增加。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.allow-bean-definition-overriding=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = G3InternetArbitrationHybridSearchAdoptIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class G3InternetArbitrationHybridSearchAdoptIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "g3_inet_arb_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("g3-inet-arb-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 G3 一次性测试数据库", e);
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
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired ProductService productService;
    @SpyBean Pf4jPluginManager pluginManager;
    @SpyBean OrganizerInternetService internetService;
    @SpyBean SearchProviderRegistry searchProviderRegistry;
    @SpyBean com.unifiedmedia.cms.plugin.SourceSearchService sourceSearch;

    @TempDir Path tempDir;

    private UUID localNodeId;
    private Path libRoot;

    @BeforeEach
    void setup() throws Exception {
        Mockito.reset(pluginManager, internetService, searchProviderRegistry, sourceSearch);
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
                .name("G3-Local-" + UUID.randomUUID().toString().substring(0, 6))
                .providerType("LOCAL")
                .autoSwitchThreshold(0L)
                .isReadonly(false)
                .connectionConfig("{}")
                .build());
        localNodeId = node.getId();

        MediaLibrary lib = libraries.save(MediaLibrary.builder()
                .name("G3书库-" + UUID.randomUUID().toString().substring(0, 6))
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
                .displayName("G3书库目录")
                .build());
    }

    @Test
    @SuppressWarnings("unchecked")
    void internetArbitrationAllowsHybridSearchAndAdoptingDoubanCandidateWithoutExtraPaidCalls() throws Exception {
        Path inputDir = tempDir.toRealPath().resolve("in-" + UUID.randomUUID().toString().substring(0, 6));
        Files.createDirectories(inputDir);
        Path bookFile = Files.writeString(inputDir.resolve("荆棘之城_萨拉·沃特斯.txt"),
                "书名：荆棘之城\n作者：萨拉·沃特斯\n\n第一章 开始\n测试正文内容。\n", StandardCharsets.UTF_8);

        // 1. 受控豆瓣自动查源首次返回 NOT_FOUND（模拟超时/未命中进入互联网补充）
        var realDouban = pluginManager.captureBookMetadata().get("douban");
        String doubanPluginId = realDouban != null ? realDouban.pluginId() : "douban-scraper";
        String doubanPluginVer = realDouban != null ? realDouban.version() : "1.1.1";
        BookMetadataPlugin notFoundDouban = new BookMetadataPlugin() {
            @Override public String sourceId() { return "douban"; }
            @Override public Declaration declaration() {
                return new Declaration("douban", "豆瓣图书", false,
                        new PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()), Set.of()), Set.of());
            }
            @Override public Result lookup(Input input) {
                return new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
            }
        };
        var cap = new Pf4jPluginManager.MetadataCapability(doubanPluginId, doubanPluginVer, notFoundDouban);
        Mockito.doReturn(Map.of("douban", cap)).when(pluginManager).captureBookMetadata();
        Mockito.doAnswer(inv -> {
            var settings = new LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) inv.callRealMethod());
            var decl = notFoundDouban.declaration();
            settings.put(decl.configurationId(), new Pf4jPluginManager.SettingsCapability(
                    cap.pluginId(), cap.version(),
                    new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(decl.configurationId(), decl.globalConfiguration())));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();

        Map<String, Object> globalSettingsBefore = productService.organizerSettings();

        // 2. 受控互联网补充：首次调用返回 NEEDS_REVIEW 并在 DB 写入 COMPLETED 补充记录；续跑若再次命中已关闭记录不得计费
        AtomicInteger paidInternetCalls = new AtomicInteger();
        var candA = new InternetEvidenceExtractor.Candidate(Map.of(
                "title", new InternetEvidenceExtractor.Finding("荆棘之城", List.of(new InternetEvidenceExtractor.Evidence("s1", "https://example.org/a", "荆棘之城"))),
                "author", new InternetEvidenceExtractor.Finding("萨拉·沃特斯", List.of(new InternetEvidenceExtractor.Evidence("s1", "https://example.org/a", "萨拉·沃特斯"))),
                "publisher", new InternetEvidenceExtractor.Finding("上海人民出版社", List.of(new InternetEvidenceExtractor.Evidence("s1", "https://example.org/a", "上海人民出版社")))));
        var candB = new InternetEvidenceExtractor.Candidate(Map.of(
                "title", new InternetEvidenceExtractor.Finding("荆棘之城", List.of(new InternetEvidenceExtractor.Evidence("s2", "https://example.org/b", "荆棘之城"))),
                "author", new InternetEvidenceExtractor.Finding("萨拉·沃特斯", List.of(new InternetEvidenceExtractor.Evidence("s2", "https://example.org/b", "萨拉·沃特斯"))),
                "publisher", new InternetEvidenceExtractor.Finding("世纪文景", List.of(new InternetEvidenceExtractor.Evidence("s2", "https://example.org/b", "世纪文景")))));
        var conflictReport = new InternetEvidenceExtractor.Report(
                InternetEvidenceExtractor.Status.NEEDS_REVIEW, List.of(candA, candB), null, "FIELD_CONFLICT",
                Set.of("publisher"), List.of(candA, candB), 2, 0, 0, null);
        var conflictSupplement = new InternetMetadataExtractionService.Supplement(
                new InternetMetadataExtractionService.Result(conflictReport, List.of(), List.of(), null),
                new EnrichmentResult("internet-metadata", Map.of(), -1000), false);

        Mockito.doReturn(null).when(internetService).freeze();
        Mockito.doReturn(null).when(internetService).freeze(Mockito.any());
        Mockito.doAnswer(inv -> {
            Map<String, Object> cfg = inv.getArgument(0);
            return cfg;
        }).when(internetService).freezeRun(Mockito.any());
        Mockito.doAnswer(inv -> {
            UUID runId = inv.getArgument(0);
            UUID taskId = inv.getArgument(1);
            InternetEvidenceExtractor.Identity identity = inv.getArgument(2);
            var existing = jdbc.queryForList(
                    "SELECT review_patch, review_pending FROM pipeline_internet_supplements WHERE task_id=?", taskId);
            if (!existing.isEmpty() && existing.get(0).get("review_patch") != null) {
                return new InternetMetadataExtractionService.Supplement(
                        conflictSupplement.result(),
                        new EnrichmentResult("internet-metadata", Map.of(), -1000), true);
            }
            paidInternetCalls.incrementAndGet();
            String inputHash = jdbc.queryForObject("SELECT input_content_hash FROM pipeline_tasks WHERE id=?", String.class, taskId);
            String fp = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeBytesHash(
                    (inputHash + "\n" + objectMapper.writeValueAsString(identity)).getBytes(StandardCharsets.UTF_8));
            jdbc.update("""
                    INSERT INTO pipeline_internet_supplements(task_id, input_fingerprint, state, input_hash, result)
                    VALUES (?, ?, 'COMPLETED', ?, CAST(? AS jsonb))
                    ON CONFLICT (task_id, input_fingerprint) DO UPDATE SET state='COMPLETED', result=EXCLUDED.result
                    """, taskId, fp, inputHash, objectMapper.writeValueAsString(conflictSupplement));
            return conflictSupplement;
        }).when(internetService).supplement(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        // 3. 受控混合搜索提供方（豆瓣 4143051）
        ScraperSearchProvider controlledDoubanSearch = new ScraperSearchProvider() {
            @Override public String getSource() { return "douban"; }
            @Override public String getLabel() { return "豆瓣图书"; }
            @Override public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }
            @Override public List<com.unifiedmedia.cms.pipeline.core.SearchFieldDef> getSearchFields() { return List.of(); }
            @Override public List<ScraperSearchResult> search(ScraperSearchRequest request) {
                AssetDraft draft = new AssetDraft();
                draft.setTitle("荆棘之城");
                draft.setMediaType("BOOK");
                draft.setSummary("维多利亚时代悬疑经典，来自豆瓣正式来源 4143051。");
                draft.addCreator(CreatorRole.AUTHOR, "萨拉·沃特斯");
                draft.addExternalId("douban", "4143051", "https://book.douban.com/subject/4143051/");
                BookDetailDraft detail = new BookDetailDraft();
                detail.setPublisher("上海人民出版社");
                return List.of(new ScraperSearchResult(
                        "douban", "4143051", "https://book.douban.com/subject/4143051/",
                        draft, detail, Map.of("publisher", "上海人民出版社")));
            }
        };
        Mockito.doReturn(List.of(controlledDoubanSearch)).when(searchProviderRegistry).getProvidersByMediaType("Book");
        Mockito.doAnswer(inv -> controlledDoubanSearch.search(inv.getArgument(1)))
                .when(sourceSearch).search(Mockito.any(), Mockito.any());

        // 4. 启动自动整理 -> 进入 internet-metadata PENDING_ARBITRATION
        ProductJobRequest startReq = new ProductJobRequest(
                "G3互联网裁决转正式来源测试",
                new ProductJobRequest.StoragePath(localNodeId, inputDir.toString()),
                Map.of("analysis.ai", false, "internetSupplement", true),
                Map.of(),
                List.of(bookFile.toString()),
                null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toString()),
                "COPY", List.of(), null);
        ResponseEntity<Map> startResp = rest.postForEntity("/api/products/novel-organizer/start", startReq, Map.class);
        assertThat(startResp.getStatusCode()).as("start=%s", startResp.getBody()).isEqualTo(HttpStatus.OK);
        UUID runId = UUID.fromString(String.valueOf(startResp.getBody().get("runId")));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        });
        PipelineTask task = tasks.findByRunIdOrderByCreatedAtAsc(runId).get(0);
        assertThat(paidInternetCalls.get()).isEqualTo(1);

        // 5. 读取互联网待裁决上下文（保留已取得互联网证据）
        ResponseEntity<Map> reviewResp = rest.getForEntity("/api/scrape/tasks/" + task.getId() + "/internet-review", Map.class);
        assertThat(reviewResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String decisionId = String.valueOf(reviewResp.getBody().get("decisionId"));
        assertThat((List<?>) reviewResp.getBody().get("candidates")).hasSize(2);

        // 6. 在互联网待裁决期间通过正式混合搜索查豆瓣候选
        ResponseEntity<Map> searchResp = rest.postForEntity("/api/scrape/hybrid-search",
                Map.of("mediaType", "Book", "sources", List.of("douban"), "title", "荆棘之城", "author", "萨拉·沃特斯"),
                Map.class);
        assertThat(searchResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> results = (List<Map<String, Object>>) searchResp.getBody().get("results");
        assertThat(results).hasSize(1);
        Map<String, Object> doubanCandidate = results.get(0);
        assertThat(doubanCandidate.get("source")).isEqualTo("douban");
        assertThat(doubanCandidate.get("externalId")).isEqualTo("4143051");

        // 7. 提交采用豆瓣候选（携带原任务的 expectedDecisionId）
        Map<String, Object> applyPayload = new LinkedHashMap<>();
        applyPayload.put("taskId", task.getId().toString());
        applyPayload.put("assetId", task.getAssetId().toString());
        applyPayload.put("source", "douban");
        applyPayload.put("expectedDecisionId", decisionId);
        applyPayload.put("result", doubanCandidate);
        ResponseEntity<Map> applyResp = rest.postForEntity("/api/scrape/apply", applyPayload, Map.class);
        assertThat(applyResp.getStatusCode()).as("apply=%s", applyResp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(applyResp.getBody().get("resolvedSource")).isEqualTo("douban");

        // 重复提交同一裁决 ID 必须被 409 拒绝
        ResponseEntity<Map> dupResp = rest.postForEntity("/api/scrape/apply", applyPayload, Map.class);
        assertThat(dupResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 8. 同一任务恢复并完成，资产保留豆瓣 4143051 资料，付费搜索调用数不增加，全局设置不变
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            PipelineTask doneTask = tasks.findById(task.getId()).orElseThrow();
            assertThat(doneTask.getStatus()).isIn("SUCCESS", "WARN");
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);
            ResponseEntity<Map> detail = rest.getForEntity("/api/assets/" + doneTask.getAssetId() + "/detail", Map.class);
            assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
            String detailText = String.valueOf(detail.getBody());
            assertThat(detailText).contains("douban");
            assertThat(detailText).contains("4143051");
            assertThat(detailText).contains("维多利亚时代悬疑经典，来自豆瓣正式来源 4143051");
        });
        assertThat(paidInternetCalls.get()).as("续跑不得再次发起付费互联网搜索").isEqualTo(1);
        assertThat(productService.organizerSettings()).as("全局配置不得被本次临时选择修改").isEqualTo(globalSettingsBefore);
    }
}
