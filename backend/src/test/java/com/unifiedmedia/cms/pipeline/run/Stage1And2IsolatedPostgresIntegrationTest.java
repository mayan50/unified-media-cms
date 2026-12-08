package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.content.ContentResourceException;
import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import com.unifiedmedia.cms.document.pdf.PdfBookPackage;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.CollectionEntry;
import com.unifiedmedia.cms.entity.CollectionFile;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryDirectoryScanner;
import com.unifiedmedia.cms.library.service.LibraryPublicationIndexer;
import com.unifiedmedia.cms.organizer.spi.BookExtension;
import com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.organizer.spi.BookPluginSettings;
import com.unifiedmedia.cms.organizer.spi.BookReaderCatalog;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.SearchFieldDef;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.BookPackageReference;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.product.BookArchivePreviewService;
import com.unifiedmedia.cms.product.BookInternetStage;
import com.unifiedmedia.cms.product.BookOriginalPublication;
import com.unifiedmedia.cms.product.ConfirmedFragments;
import com.unifiedmedia.cms.product.OrganizerInternetService;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionEntryRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.repository.TrashFileRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.StorageRoutingService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实隔离 PostgreSQL + HTTP 联调验收（两条完整链路）：
 * 链路 1：整理入口提交《余生为期GL》→ 全源查询（长佩多候选 + 晋江变体命中）→ 统一裁决暂停 →
 *        arbitration-context 直接返回可采用候选（零自动补搜）→ 混合搜索零来源零查询 →
 *        跨来源采用晋江并续跑同一任务至 SUCCESS/WARN；
 * 链路 2：MOVE 归档遇 libraryIndex.sync() 返回 false → 来源保留且 STAGED 记录不被后台消费 →
 *        修复后重试复用目标、仅登记一次、仅清理一次 → COPY 扫描 PDF 保留 .pdfbook 可读 →
 *        作品目录零 .umc 残留 → 人工编辑后新建空库重扫恢复 → 删除归档原书后打开如实报 UNAVAILABLE。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = Stage1And2IsolatedPostgresIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Stage1And2IsolatedPostgresIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "stage12_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("stage12-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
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
        registry.add("cms.plugin.dir", () -> plugins.toString());
        registry.add("cms.content.root", () -> fixtureRoot.resolve("content").toString());
        registry.add("cms.resources.temporary-root", () -> fixtureRoot.resolve("resources").toString());
        registry.add("cms.organizer.automation-enabled", () -> "false");
        registry.add("cms.conversions.refresh.enabled", () -> "false");
        registry.add("cms.covers.refresh.enabled", () -> "false");
    }

    @TempDir static Path mediaDir;

    @Autowired ProductService products;
    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunService runService;
    @Autowired com.unifiedmedia.cms.product.BookOldOriginalCleanupReview oldOriginalCleanupReview;
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.service.SettingsService systemSettingsService;
    @Autowired StorageRoutingRepository storageRoutingRepository;
    @Autowired StorageRoutingService storageRoutingService;
    @Autowired AssetRepository assetRepository;
    @Autowired AssetFileRepository assetFileRepository;
    @Autowired MediaLibraryRepository libraryRepository;
    @Autowired MediaLibraryDirectoryRepository libraryDirectoryRepository;
    @Autowired AssetContentVersionRepository contentVersionRepository;
    @Autowired CollectionGroupRepository groupRepository;
    @Autowired CollectionEntryRepository collectionEntryRepository;
    @Autowired CollectionFileRepository collectionFileRepository;
    @Autowired TrashFileRepository trashFileRepository;
    @Autowired CollectionMetadataService collectionMetadataService;
    @Autowired LibraryDirectoryScanner libraryDirectoryScanner;
    @Autowired BookContentService bookContentService;
    @Autowired ManagedResourceCleanup managedResourceCleanup;
    @Autowired TestRestTemplate http;

    @SpyBean Pf4jPluginManager pluginManager;
    @SpyBean SearchProviderRegistry searchProviderRegistry;
    @SpyBean LibraryPublicationIndexer libraryPublicationIndexer;
    @SpyBean BookOriginalPublication bookOriginalPublication;
    @SpyBean BookInternetStage bookInternetStage;
    @SpyBean OrganizerInternetService organizerInternetService;
    @SpyBean AiCapabilityService aiCapabilityService;
    @SpyBean NodeDefaultSettingsService nodeDefaultSettingsService;

    private static UUID localNodeId;
    private final Map<String, Pf4jPluginManager.MetadataCapability> sourcePlugins = new LinkedHashMap<>();
    private final List<ScraperSearchProvider> searchProviders = new ArrayList<>();
    private volatile BookReaderPlugin pdfReaderOverride;

    @BeforeEach
    void setUp() {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-Stage12-Local").providerType("LOCAL")
                    .autoSwitchThreshold(0L)
                    .isReadonly(false).connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
        sourcePlugins.clear();
        searchProviders.clear();
        pdfReaderOverride = null;
        Mockito.reset(libraryPublicationIndexer, bookOriginalPublication, bookInternetStage,
                organizerInternetService, aiCapabilityService, nodeDefaultSettingsService);

        Mockito.doAnswer(inv -> Map.copyOf(sourcePlugins)).when(pluginManager).captureBookMetadata();
        Mockito.doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            var settings = new LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) inv.callRealMethod());
            sourcePlugins.values().forEach(cap -> {
                var decl = cap.plugin().declaration();
                settings.put(decl.configurationId(), new Pf4jPluginManager.SettingsCapability(
                        cap.pluginId(), cap.version(),
                        new BookPluginSettings(decl.configurationId(), decl.globalConfiguration())));
            });
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
        Mockito.doAnswer(inv -> {
            BookReaderCatalog real = (BookReaderCatalog) inv.callRealMethod();
            BookReaderPlugin override = pdfReaderOverride;
            if (override == null) return real;
            List<BookReaderCatalog.Entry> entries = new ArrayList<>();
            boolean replacedPdf = false;
            for (MediaFormat format : real.formats()) {
                var entry = real.require(format);
                if (format == MediaFormat.PDF) {
                    entries.add(new BookReaderCatalog.Entry(entry.pluginId(), entry.version(), override));
                    replacedPdf = true;
                } else {
                    entries.add(entry);
                }
            }
            if (!replacedPdf) {
                entries.add(new BookReaderCatalog.Entry("format-converter", "1.2.0", override));
            }
            return new BookReaderCatalog(entries);
        }).when(pluginManager).captureBookReaders();
        Mockito.doAnswer(inv -> List.copyOf(searchProviders)).when(searchProviderRegistry).getProvidersByMediaType(Mockito.anyString());
        Mockito.doAnswer(inv -> searchProviders.stream()
                .filter(p -> p.getSource().equals(inv.getArgument(0)))
                .findFirst()).when(searchProviderRegistry).getProvider(Mockito.anyString());
    }

    private UUID createOrganizerJob(Path inDir, Path outDir, String sourceAction,
                                    List<String> files, List<String> sources) {
        return createOrganizerJob(inDir, outDir, sourceAction, files, sources, false, false);
    }

    private UUID createOrganizerJob(Path inDir, Path outDir, String sourceAction,
                                    List<String> files, List<String> sources,
                                    boolean analysisAi, boolean internetSupplement) {
        var caps = new LinkedHashMap<String, Object>();
        caps.put("analysis.ai", analysisAi);
        for (var entry : sourcePlugins.entrySet()) {
            String id = entry.getKey();
            String capId = "metadata." + entry.getValue().pluginId() + "." + id;
            caps.put(capId, sources.contains(id));
        }
        products.saveOrganizerSettings(Map.of(
                "capabilities", caps,
                "retries", 0, "exhausted", "continue"));
        var created = products.createJob("novel-organizer", new ProductJobRequest(
                null,
                new ProductJobRequest.StoragePath(localNodeId, inDir.toString()),
                Map.of("analysis.ai", analysisAi, "internetSupplement", internetSupplement),
                Map.of(),
                files, null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, outDir.toString()),
                sourceAction, List.of(), null));
        var job = jobRepository.findById(created.id()).orElseThrow();
        var req = new LinkedHashMap<String, Object>(job.getBookRequest());
        req.put("requiredFields", List.of());
        req.put("sources", sources);
        req.put("overrides", Map.of());
        job.setBookRequest(req);
        jobRepository.saveAndFlush(job);
        return job.getId();
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow1_autoAdoptControl1DirectExistingAdoptionControl2AndHybridCrossSourceAdopt() throws Exception {
        // ── 1A. 对照①：《余生为期GL》长佩只有近名和错作者，晋江去 GL 命中闵然 → 查完整轮后自动采用，且归档改名至 <out>/余生为期/ ──
        Path inDir1 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1a-in"));
        Path outDir1 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1a-out"));
        Path bookFile1 = inDir1.resolve("余生为期GL.txt");
        Files.writeString(bookFile1, "书名：余生为期GL\n作者：闵然\n\n第一章 初遇\n这是余生为期的正文内容。", StandardCharsets.UTF_8);

        var jjwxcQueries = new ArrayList<String>();
        var changpeiQueries = new ArrayList<String>();
        BookMetadataPlugin changpeiWrong = controlledMetadataPlugin("changpei", "长佩文学", input -> {
            changpeiQueries.add(input.title());
            return new BookMetadataPlugin.Result(
                    BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                    new SourceArbitrationRequest("changpei", input.title(), input.author(), 2,
                            List.of("余生为期番外 / 闵然", "余生为期 / 其他作者"),
                            TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                            List.of(
                                    new SourceArbitrationRequest.CandidateSummary("changpei", "cp-near", "余生为期番外", List.of("闵然"), "近名", null),
                                    new SourceArbitrationRequest.CandidateSummary("changpei", "cp-wrong", "余生为期", List.of("其他作者"), "错作者", null)
                            )));
        });
        BookMetadataPlugin jjwxcHit = controlledMetadataPlugin("jjwxc", "晋江文学城", input -> {
            jjwxcQueries.add(input.title());
            if ("余生为期".equals(input.title())) {
                return new BookMetadataPlugin.Result(
                        BookMetadataPlugin.Status.FOUND,
                        Map.of(
                                "title", FieldValue.of("余生为期", Confidence.HIGH),
                                "author", FieldValue.of("闵然", Confidence.HIGH),
                                "summary", FieldValue.of("晋江已核实简介", Confidence.HIGH),
                                "externalIds", FieldValue.of(List.of(Map.of("source", "jjwxc", "identifier", "jj-3676002")), Confidence.HIGH)
                        ),
                        null, true, List.of(), null);
            }
            return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
        });
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0", changpeiWrong));
        sourcePlugins.put("jjwxc", new Pf4jPluginManager.MetadataCapability("p-jj", "1.0.0", jjwxcHit));

        UUID job1Id = createOrganizerJob(inDir1, outDir1, "COPY", List.of(bookFile1.toString()), List.of("changpei", "jjwxc"));
        var run1 = jobService.startRun(job1Id);
        jobService.executeRun(run1.getId());

        var tasks1 = taskRepository.findByRunIdOrderByCreatedAtAsc(run1.getId());
        assertThat(tasks1).hasSize(1);
        assertThat(tasks1.get(0).getStatus()).isIn("SUCCESS", "WARN");
        assertThat(changpeiQueries).contains("余生为期GL");
        assertThat(jjwxcQueries).containsExactly("余生为期GL", "余生为期");
        // 识别改名样本：原始文件名余生为期GL.txt，最终按 {{asset.title}}/{{material.fileName}} 落盘至 余生为期/余生为期GL.txt
        assertThat(Files.exists(outDir1.resolve("余生为期").resolve("余生为期GL.txt"))).isTrue();
        assertThat(Files.exists(outDir1.resolve("余生为期GL"))).isFalse();

        // ── 1B. 对照② + 直接采用已有候选（零自动补搜、零混合搜索）：核对落库来源 ID、作者、ISBN 与出版社 ──
        sourcePlugins.clear();
        searchProviders.clear();
        Mockito.doReturn(null).when(organizerInternetService).freeze();
        Mockito.doReturn(null).when(organizerInternetService).freeze(Mockito.any());
        Mockito.doAnswer(call -> call.getArgument(0)).when(organizerInternetService).freezeRun(Mockito.any());
        var internetFallbacks = new AtomicInteger();
        Mockito.doAnswer(call -> {
            BookInternetStage.Input input = call.getArgument(0);
            if (!input.enabled() || input.sourceMatched()) return call.callRealMethod();
            internetFallbacks.incrementAndGet();
            return new BookInternetStage.Result(BookInternetStage.Status.NOT_FOUND, null, null, false);
        }).when(bookInternetStage).execute(Mockito.any(), Mockito.any());
        Path inDir2 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1b-in"));
        Path outDir2 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1b-out"));
        Path bookFile2 = inDir2.resolve("荆棘之城.txt");
        Files.writeString(bookFile2, "书名：荆棘之城\n作者：萨拉·沃特斯\n\n第一章 序幕\n荆棘之城正文内容。", StandardCharsets.UTF_8);

        var adoptionLookups = new AtomicInteger();
        BookMetadataPlugin jjwxcEd1 = controlledMetadataPlugin("jjwxc", "晋江文学城", input -> {
            adoptionLookups.incrementAndGet();
            return new BookMetadataPlugin.Result(
                        BookMetadataPlugin.Status.FOUND,
                        Map.of(
                                "title", FieldValue.of("荆棘之城", Confidence.HIGH),
                                "author", FieldValue.of("萨拉·沃特斯", Confidence.HIGH),
                                "publisher", FieldValue.of("上海人民出版社", Confidence.HIGH),
                                "isbn", FieldValue.of("9787208106215", Confidence.HIGH),
                                "externalIds", FieldValue.of(List.of(Map.of("source", "jjwxc", "identifier", "jj-5001")), Confidence.HIGH)
                        ),
                        null, true, List.of(), null);
        });
        BookMetadataPlugin doubanEd2 = controlledMetadataPlugin("douban", "豆瓣图书", input -> {
            adoptionLookups.incrementAndGet();
            return new BookMetadataPlugin.Result(
                        BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                        new SourceArbitrationRequest("douban", input.title(), input.author(), 3,
                                List.of("荆棘之城", "荆棘之城", "荆棘之城外传"),
                                TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS,
                                List.of(
                                        new SourceArbitrationRequest.CandidateSummary("douban", "db-10546125", "荆棘之城",
                                                List.of("萨拉·沃特斯"), "译林精装版简介", "译林出版社 · 2018-09 · ISBN 9787544771234",
                                                "9787544771234", "译林出版社", "2018-09", "zh", 640, null, List.of("外国文学"), List.of("悬疑")),
                                        new SourceArbitrationRequest.CandidateSummary("douban", "db-wrong", "荆棘之城",
                                                List.of("其他作者"), "错作者", null),
                                        new SourceArbitrationRequest.CandidateSummary("douban", "db-near", "荆棘之城外传",
                                                List.of("萨拉·沃特斯"), "近名", null)
                                )));
        });
        sourcePlugins.put("jjwxc", new Pf4jPluginManager.MetadataCapability("p-jj", "1.0.0", jjwxcEd1));
        sourcePlugins.put("douban", new Pf4jPluginManager.MetadataCapability("p-db", "1.0.0", doubanEd2));

        var searchHits = new AtomicInteger(0);
        searchProviders.add(controlledSearchProvider("jjwxc", "晋江文学城", req -> {
            searchHits.incrementAndGet();
            return List.of();
        }));
        searchProviders.add(controlledSearchProvider("douban", "豆瓣图书", req -> {
            searchHits.incrementAndGet();
            return List.of();
        }));

        UUID job2Id = createOrganizerJob(inDir2, outDir2, "COPY", List.of(bookFile2.toString()), List.of("jjwxc", "douban"), false, true);
        var run2 = jobService.startRun(job2Id);
        jobService.executeRun(run2.getId());

        PipelineTask pausedTask2 = taskRepository.findByRunIdOrderByCreatedAtAsc(run2.getId()).get(0);
        assertThat(pausedTask2.getStatus()).isEqualTo("PENDING_ARBITRATION");
        // 任务列表等待计数按最终可信候选数（2），而非豆瓣插件原始搜索条数（3）
        Map<String, Object> waiting2 = (Map<String, Object>) pausedTask2.getOrganizationOutcome().get("waiting");
        assertThat(((Number) waiting2.get("candidates")).intValue()).isEqualTo(2);

        var ctxResp2 = http.getForEntity("/api/scrape/tasks/" + pausedTask2.getId() + "/arbitration-context", Map.class);
        assertThat(ctxResp2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(searchHits.get()).isZero();
        List<Map<String, Object>> existingCandidates = (List<Map<String, Object>>) ctxResp2.getBody().get("candidates");
        // 只列有冲突的两个可信候选，错作者与近名已被剔除
        assertThat(existingCandidates).hasSize(2);
        Map<String, Object> doubanCand = existingCandidates.stream()
                .filter(c -> "douban".equals(c.get("source")) && "db-10546125".equals(c.get("externalId")))
                .findFirst().orElseThrow();
        Map<String, Object> doubanDetail = (Map<String, Object>) doubanCand.get("detailDraft");
        assertThat(doubanDetail).isNotNull();
        assertThat(doubanDetail.get("publisher")).isEqualTo("译林出版社");
        assertThat(((Map<String, Object>) doubanDetail.get("extraData")).get("isbn")).isEqualTo("9787544771234");

        // 直接点选已有候选采用（不调用 hybrid-search），原任务续跑至完成
        var directApply = http.postForEntity("/api/scrape/apply", Map.of(
                "assetId", pausedTask2.getAssetId().toString(),
                "taskId", pausedTask2.getId().toString(),
                "source", "douban",
                "expectedDecisionId", ctxResp2.getBody().get("pendingDecisionId").toString(),
                "result", doubanCand), Map.class);
        assertThat(directApply.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(searchHits.get()).isZero();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var reloaded = taskRepository.findById(pausedTask2.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isIn("SUCCESS", "WARN");
        });
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run2.getId())).hasSize(1);
        var savedTask2 = taskRepository.findById(pausedTask2.getId()).orElseThrow();
        assertThat(((Map<?, ?>) savedTask2.getOrganizationOutcome().get("metadata")).get("internet")).isEqualTo("SOURCE_MATCHED");
        assertThat(internetFallbacks.get()).isZero();
        assertThat(adoptionLookups.get()).isEqualTo(2);
        var version2 = contentVersionRepository.findById(savedTask2.getContentVersionId()).orElseThrow();
        assertThat(version2.getAuthors()).contains("萨拉·沃特斯");
        assertThat(version2.getPublisher()).isEqualTo("译林出版社");
        assertThat(version2.getIsbn()).isEqualTo("9787544771234");
        assertThat(version2.getExternalIdentifiers()).anySatisfy(ext -> {
            assertThat(ext.source()).isEqualTo("douban");
            assertThat(ext.identifier()).isEqualTo("db-10546125");
        });

        // ── 1C. 主动混合搜索（含零来源零查询）+ 跨来源采用 ──
        sourcePlugins.clear();
        searchProviders.clear();
        Path inDir3 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1c-in"));
        Path outDir3 = Files.createDirectories(mediaDir.toRealPath().resolve("flow1c-out"));
        Path bookFile3 = inDir3.resolve("星辰变.txt");
        Files.writeString(bookFile3, "书名：星辰变\n作者：我吃西红柿\n\n第一章 秦羽\n星辰变正文内容。", StandardCharsets.UTF_8);

        BookMetadataPlugin changpeiAmbig = controlledMetadataPlugin("changpei", "长佩文学", input -> {
            adoptionLookups.incrementAndGet();
            return new BookMetadataPlugin.Result(
                        BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                        new SourceArbitrationRequest("changpei", input.title(), input.author(), 2,
                                List.of("星辰变", "星辰变"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                                List.of(
                                        new SourceArbitrationRequest.CandidateSummary("changpei", "cp-xc1", "星辰变", List.of("我吃西红柿"), "版本A", "典藏版"),
                                        new SourceArbitrationRequest.CandidateSummary("changpei", "cp-xc2", "星辰变", List.of("我吃西红柿"), "版本B", "修订版")
                                )));
        });
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0", changpeiAmbig));
        var hybridHits = new AtomicInteger(0);
        searchProviders.add(controlledSearchProvider("changpei", "长佩文学", req -> { hybridHits.incrementAndGet(); return List.of(); }));
        searchProviders.add(controlledSearchProvider("jjwxc", "晋江文学城", req -> {
            hybridHits.incrementAndGet();
            var d = new AssetDraft();
            d.setTitle("星辰变");
            d.setMediaType("BOOK");
            d.setSummary("晋江跨来源简介");
            d.addCreator(CreatorRole.AUTHOR, "我吃西红柿");
            return List.of(new ScraperSearchResult("jjwxc", "jj-9999", null, d, null, Map.of()));
        }));

        UUID job3Id = createOrganizerJob(inDir3, outDir3, "COPY", List.of(bookFile3.toString()), List.of("changpei"), false, true);
        var run3 = jobService.startRun(job3Id);
        jobService.executeRun(run3.getId());
        PipelineTask pausedTask3 = taskRepository.findByRunIdOrderByCreatedAtAsc(run3.getId()).get(0);
        assertThat(pausedTask3.getStatus()).isEqualTo("PENDING_ARBITRATION");

        var ctxResp3 = http.getForEntity("/api/scrape/tasks/" + pausedTask3.getId() + "/arbitration-context", Map.class);
        assertThat(ctxResp3.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(hybridHits.get()).isZero();

        // 空来源数组 → 零查询
        var emptyHybrid = http.postForEntity("/api/scrape/hybrid-search",
                Map.of("mediaType", "Book", "title", "星辰变", "sources", List.of()), Map.class);
        assertThat(emptyHybrid.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List<?>) emptyHybrid.getBody().get("queriedSources")).isEmpty();
        assertThat(hybridHits.get()).isZero();

        // 主动混合搜索 jjwxc 并跨来源采用
        var jjwxcHybrid = http.postForEntity("/api/scrape/hybrid-search",
                Map.of("mediaType", "Book", "title", "星辰变", "sources", List.of("jjwxc")), Map.class);
        assertThat(jjwxcHybrid.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(hybridHits.get()).isEqualTo(1);
        List<Map<String, Object>> hybridResults = (List<Map<String, Object>>) jjwxcHybrid.getBody().get("results");
        var crossApply = http.postForEntity("/api/scrape/apply", Map.of(
                "assetId", pausedTask3.getAssetId().toString(),
                "taskId", pausedTask3.getId().toString(),
                "source", "jjwxc",
                "expectedDecisionId", ctxResp3.getBody().get("pendingDecisionId").toString(),
                "result", hybridResults.get(0)), Map.class);
        assertThat(crossApply.getStatusCode().is2xxSuccessful()).isTrue();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var reloaded = taskRepository.findById(pausedTask3.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isIn("SUCCESS", "WARN");
        });
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run3.getId())).hasSize(1);
        var savedTask3 = taskRepository.findById(pausedTask3.getId()).orElseThrow();
        assertThat(((Map<?, ?>) savedTask3.getOrganizationOutcome().get("metadata")).get("internet")).isEqualTo("SOURCE_MATCHED");
        assertThat(internetFallbacks.get()).isZero();
        assertThat(adoptionLookups.get()).isEqualTo(3);
    }

    @Test
    void flow2_moveSyncFailureRetainsSourceAndRetryReusesTargetPlusEmbyLayoutPdfAndRescan() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow2-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow2-lib"));
        Path txtSource = inDir.resolve("三体.txt");
        byte[] txtBytes = "书名：三体\n作者：刘慈欣\n\n第一章 科学边界\n这是三体的测试正文内容。".getBytes(StandardCharsets.UTF_8);
        Files.write(txtSource, txtBytes);

        // 创建资源库 #1（MEDIA_FORMAL 指向 libRoot，正式元数据位置指向独立 metaRoot1）
        Path metaRoot1 = Files.createDirectories(mediaDir.toRealPath().resolve("flow2-meta1"));
        MediaLibrary lib1 = libraryRepository.save(MediaLibrary.builder()
                .name("IT书库1").allowedMediaTypes(List.of("BOOK")).displayOrder(1)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot1.toString())
                .localMetadataRoot(metaRoot1.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib1.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("书库1内容").build());

        // 反例1：第一次 MOVE 时让 libraryIndex.sync() 返回 false
        AtomicBoolean failSync = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failSync.get()) return false;
            return inv.callRealMethod();
        }).when(libraryPublicationIndexer).sync(Mockito.any(), Mockito.any(), Mockito.nullable(Path.class));

        UUID moveJobId = createOrganizerJob(inDir, libRoot, "MOVE", List.of(txtSource.toString()), List.of());
        var moveRun = jobService.startRun(moveJobId);
        jobService.executeRun(moveRun.getId());

        PipelineTask failedTask = taskRepository.findByRunIdOrderByCreatedAtAsc(moveRun.getId()).get(0);
        assertThat(failedTask.getStatus()).isEqualTo("FAILED");
        assertThat(failedTask.getErrorMessage()).contains("作品资料写入失败");

        // 断言：sync=false 失败后，来源仍在、目标原件字节完整、SOURCE_MOVE 为 STAGED 且后台清理不消费
        assertThat(Files.exists(txtSource)).isTrue();
        assertThat(Files.readAllBytes(txtSource)).isEqualTo(txtBytes);
        Path archivedTxt = libRoot.resolve("三体").resolve("三体.txt");
        assertThat(Files.exists(archivedTxt)).isTrue();
        assertThat(Files.readAllBytes(archivedTxt)).isEqualTo(txtBytes);
        assertThat(trashFileRepository.findByStatus("PENDING").stream()
                .filter(t -> "SOURCE_MOVE".equals(t.getSource())).toList()).isEmpty();
        var stagedMoves = trashFileRepository.findByStatus("STAGED").stream()
                .filter(t -> "SOURCE_MOVE".equals(t.getSource())).toList();
        assertThat(stagedMoves).hasSize(1);
        assertThat(managedResourceCleanup.reclaim(stagedMoves.get(0).getId())).isFalse();
        assertThat(Files.exists(txtSource)).isTrue();

        // 修复写入条件后重试同一任务：复用已传输目标、只登记一次、只清理一次
        failSync.set(false);
        var reactivated = jobService.activateRunForRetry(failedTask.getId());
        jobService.executeBookTask(failedTask.getId(), reactivated.getId());

        PipelineTask doneTxtTask = taskRepository.findById(failedTask.getId()).orElseThrow();
        assertThat(doneTxtTask.getStatus()).isIn("SUCCESS", "WARN");

        // 断言：来源已清理一次、作品目录含原书和三层伴生 work.json + 三体.txt.json、无任何 .umc 目录、本地索引只登记一次
        assertThat(Files.exists(txtSource)).isFalse();
        assertThat(Files.exists(archivedTxt)).isTrue();
        assertThat(Files.exists(libRoot.resolve("三体").resolve("work.json"))).isTrue();
        assertThat(Files.exists(libRoot.resolve("三体").resolve("三体.txt.json"))).isTrue();
        assertThat(Files.exists(libRoot.resolve(".umc"))).isFalse();
        var lib1Groups = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib1.getId());
        assertThat(lib1Groups).hasSize(1);
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(lib1Groups.get(0).getId())).hasSize(1);

        // 本地库打开阅读直接从已核验归档原书重建
        var loadedTxt = bookContentService.load(doneTxtTask.getAssetId(), doneTxtTask.getContentVersionId());
        assertThat(loadedTxt.document().content()).contains("这是三体的测试正文内容");

        // 人工修改书名并锁字段，写回作品目录 book.manifest.json
        collectionMetadataService.manualAdopt(lib1Groups.get(0).getId(),
                Map.of("title", "三体·人工校对版", "publisher", "重庆出版社·初版"), List.of("title", "publisher"));

        // 同目录双版本：将另一版本（不同正文内容、不同作者/版本资料）归档到同一个作品目录 <libRoot>/三体/
        Path txtVersion2 = inDir.resolve("三体-精装注释版.txt");
        Files.writeString(txtVersion2, "书名：三体\n作者：刘慈欣（注释）\n\n第一章 注释导读\n这是三体精装注释版的独立正文内容。", StandardCharsets.UTF_8);
        UUID v2JobId = createOrganizerJob(inDir, libRoot, "COPY", List.of(txtVersion2.toString()), List.of());
        var v2Run = jobService.startRun(v2JobId);
        jobService.executeRun(v2Run.getId());
        PipelineTask doneV2Task = taskRepository.findByRunIdOrderByCreatedAtAsc(v2Run.getId()).get(0);
        assertThat(doneV2Task.getStatus()).isIn("SUCCESS", "WARN");
        Path archivedV2 = libRoot.resolve("三体").resolve("三体-精装注释版.txt");
        assertThat(Files.exists(archivedV2)).isTrue();
        // 验证同目录下两个版本共存，且生成了独立区分的 manifest 文件（无 .umc）
        var lib1GroupsAfterV2 = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib1.getId());
        assertThat(lib1GroupsAfterV2).hasSize(2);
        var v2Group = lib1GroupsAfterV2.stream()
                .filter(g -> !g.getId().equals(lib1Groups.get(0).getId()))
                .findFirst().orElseThrow();
        collectionMetadataService.manualAdopt(v2Group.getId(),
                Map.of("title", "三体·精装注释人工版", "publisher", "四川科学技术出版社·注释版"), List.of("title", "publisher"));
        try (var dirStream = Files.list(libRoot.resolve("三体"))) {
            var sidecarFiles = dirStream.map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".json")).toList();
            assertThat(sidecarFiles).contains("work.json", "三体.txt.json", "三体-精装注释版.txt.json");
        }

        // COPY 扫描 PDF（受控 PDF 读取器返回 .pdfbook）：验证零 .umc 且 OCR 成果保持可读
        Path pdfSource = inDir.resolve("扫描样本.pdf");
        Files.write(pdfSource, "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));
        pdfReaderOverride = new BookReaderPlugin() {
            @Override public Set<MediaFormat> formats() { return Set.of(MediaFormat.PDF); }
            @Override public BookPluginSettings settings() {
                return new BookPluginSettings("PdfBookReader", new PluginConfigurationSpec(List.of(), Set.of()));
            }
            @Override public Result readBook(Input input) throws IOException {
                String hash = DigestUtil.computeContentHash(input.source());
                String body = "书名：扫描样本\n作者：测试作者\n第一章 扫描页\nPDF扫描OCR识别正文第一页\n";
                Path archive = input.workspace().allocate("scanned-" + UUID.randomUUID() + ".pdfbook");
                PdfBookPackage.write(input.source(), body, archive);
                var ref = new BookPackageReference(DigestUtil.computeContentHash(archive), Files.size(archive),
                        () -> Files.newInputStream(archive));
                return new Result(BookDocument.packaged(MediaFormat.PDF, input.fileName(), body, ref),
                        hash, Files.size(input.source()), null,
                        Map.of("pages", FieldValue.of(1, Confidence.HIGH),
                                "title", FieldValue.of("扫描样本", Confidence.HIGH)),
                        null, List.of());
            }
        };
        UUID pdfJobId = createOrganizerJob(inDir, libRoot, "COPY", List.of(pdfSource.toString()), List.of());
        var pdfRun = jobService.startRun(pdfJobId);
        jobService.executeRun(pdfRun.getId());

        PipelineTask donePdfTask = taskRepository.findByRunIdOrderByCreatedAtAsc(pdfRun.getId()).get(0);
        assertThat(donePdfTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(pdfSource)).isTrue(); // COPY 保留来源
        assertThat(Files.exists(libRoot.resolve("扫描样本").resolve("扫描样本.pdf"))).isTrue();
        assertThat(Files.exists(libRoot.resolve("扫描样本").resolve("work.json"))).isTrue();
        assertThat(Files.exists(libRoot.resolve("扫描样本").resolve("扫描样本.pdf.json"))).isTrue();
        assertThat(Files.exists(libRoot.resolve("扫描样本").resolve("扫描样本.pdf.ocr.txt"))).isTrue();
        assertThat(Files.exists(libRoot.resolve(".umc"))).isFalse();
        var loadedPdf = bookContentService.load(donePdfTask.getAssetId(), donePdfTask.getContentVersionId());
        assertThat(loadedPdf.document().content()).contains("PDF扫描OCR识别正文第一页");

        // 新建空库 #2 重扫作品目录：验证书名/人工修改/多作品全部扫回恢复
        Path metaRoot2 = Files.createDirectories(mediaDir.toRealPath().resolve("flow2-meta2"));
        MediaLibrary lib2 = libraryRepository.save(MediaLibrary.builder()
                .name("IT重扫库2").allowedMediaTypes(List.of("BOOK")).displayOrder(2)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot2.toString())
                .localMetadataRoot(metaRoot2.toString()).build());
        MediaLibraryDirectory dir2 = libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib2.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("重扫目录").build());
        var scanReport = libraryDirectoryScanner.scan(lib2.getId(), dir2.getId(), () -> {}, p -> {});
        // 三体/work.json + 扫描样本/work.json 共 2 份作品伴生入口，还原出 3 个版本组（三体双版本 + 扫描样本）
        assertThat(((Number) scanReport.get("manifests")).intValue()).isEqualTo(2);
        assertThat(((Number) scanReport.get("restored")).intValue()).isEqualTo(3);
        assertThat(((Number) scanReport.get("failed")).intValue()).isZero();
        var lib2Groups = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib2.getId());
        assertThat(lib2Groups).hasSize(3);
        // 核对同目录双版本在新库都能找到、锁定字段完整恢复，且各自正文可读
        assertThat(lib2Groups).anySatisfy(g -> {
            assertThat(g.getAdoptedMetadata().get("title")).isEqualTo("三体·精装注释人工版");
            assertThat(g.getAdoptedMetadata().get("publisher")).isEqualTo("四川科学技术出版社·注释版");
            assertThat(g.getLockedFields()).contains("title", "publisher");
        });
        var loadedV1 = bookContentService.load(doneTxtTask.getAssetId(), doneTxtTask.getContentVersionId());
        var loadedV2 = bookContentService.load(doneV2Task.getAssetId(), doneV2Task.getContentVersionId());
        assertThat(loadedV1.document().content()).contains("这是三体的测试正文内容");
        assertThat(loadedV2.document().content()).contains("这是三体精装注释版的独立正文内容");

        // 同库二次重扫防重：再次扫描 lib2，作品组与文件数不变（不产生重复）
        var rescanReport = libraryDirectoryScanner.scan(lib2.getId(), dir2.getId(), () -> {}, p -> {});
        assertThat(((Number) rescanReport.get("failed")).intValue()).isZero();
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib2.getId())).hasSize(3);

        // 列表接口核对（本地库列表返回 3 组且无重复，其中 2 个为同目录双版本《三体》）
        var listResp = http.getForEntity("/api/libraries/" + lib2.getId() + "/groups", List.class);
        assertThat(listResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listResp.getBody()).hasSize(3);
        long sanTiCount = listResp.getBody().stream()
                .filter(item -> item instanceof Map<?, ?> m && String.valueOf(m.get("title")).startsWith("三体"))
                .count();
        assertThat(sanTiCount).isEqualTo(2);

        // 删除归档原书后打开阅读如实报 UNAVAILABLE
        Files.delete(archivedTxt);
        assertThatThrownBy(() -> bookContentService.load(doneTxtTask.getAssetId(), doneTxtTask.getContentVersionId()))
                .isInstanceOf(ContentResourceException.class)
                .satisfies(ex -> assertThat(((ContentResourceException) ex).state())
                        .isEqualTo(ContentResourceException.State.UNAVAILABLE));
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow3_archivePreviewConsistencyAndTransferIndexFailureRetryAndAllMissSwitches() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-lib"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-meta"));

        MediaLibrary lib = libraryRepository.save(MediaLibrary.builder()
                .name("IT预览与失败库").allowedMediaTypes(List.of("BOOK")).displayOrder(3)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("预览库目录").build());

        // 1. 通过正式 HTTP 预览接口核对默认目录规则（{{asset.title}}/{{material.fileName}}）与只读不支持反馈
        var defaultPreview = http.postForEntity("/api/products/novel-organizer/archive-preview", Map.of(
                "inputStorageNodeId", localNodeId.toString(),
                "outputStorageNodeId", localNodeId.toString(),
                "outputPath", libRoot.toRealPath().toString(),
                "fileName", "三体预览.txt",
                "sourceFileAction", "COPY",
                "hasMetadataSources", true), Map.class);
        assertThat(defaultPreview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(defaultPreview.getBody().get("pathRule")).isEqualTo("{{asset.title}}/{{material.fileName}}");
        assertThat(defaultPreview.getBody().get("estimated")).isEqualTo(true);
        assertThat((List<String>) defaultPreview.getBody().get("pendingFields")).contains("作品名");

        // 2. 全来源未命中 + 后续开关关闭（internetSupplement=false, analysis.ai=false）：不误暂停、正常保存落盘
        sourcePlugins.clear();
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0",
                controlledMetadataPlugin("changpei", "长佩文学", in ->
                        new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null))));
        Path missFile = inDir.resolve("全未命中样本.txt");
        Files.writeString(missFile, "书名：全未命中样本\n作者：匿名测试\n\n第一章 开端\n正文内容用于验证全未命中开关。", StandardCharsets.UTF_8);

        // 3. 验证「本地索引登记失败」与重试：首次 register 抛异常 → archiveStages.localIndex=FAILED、原件与来源均保留；重试成功
        AtomicBoolean failIndex = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failIndex.get()) throw new IllegalStateException("模拟索引库锁冲突");
            return inv.callRealMethod();
        }).when(libraryPublicationIndexer).register(Mockito.any(), Mockito.any(), Mockito.any());

        UUID jobId = createOrganizerJob(inDir, libRoot, "MOVE", List.of(missFile.toString()), List.of("changpei"));
        var run = jobService.startRun(jobId);
        jobService.executeRun(run.getId());

        PipelineTask indexFailedTask = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(indexFailedTask.getStatus()).isEqualTo("FAILED");
        assertThat(indexFailedTask.getErrorMessage()).contains("本地索引登记失败");
        assertThat(Files.exists(missFile)).isTrue(); // MOVE 来源保留
        Map<String, Object> stages = (Map<String, Object>) indexFailedTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) stages.get("localIndex")).get("status")).isEqualTo("FAILED");

        // 修复索引登记后重试同一任务 → 成功且 MOVE 来源被清理，且与默认规则预览一致落盘于 <libRoot>/全未命中样本/全未命中样本.txt
        failIndex.set(false);
        var reactivated = jobService.activateRunForRetry(indexFailedTask.getId());
        jobService.executeBookTask(indexFailedTask.getId(), reactivated.getId());
        PipelineTask doneTask = taskRepository.findById(indexFailedTask.getId()).orElseThrow();
        assertThat(doneTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(missFile)).isFalse();
        assertThat(Files.exists(libRoot.resolve("全未命中样本").resolve("全未命中样本.txt"))).isTrue();
        // 验证全未命中且互联网/正文AI关闭时，internet 状态为 SKIPPED 或 DISABLED 且无 supplements 执行
        Map<String, Object> metaReceipt = (Map<String, Object>) doneTask.getOrganizationOutcome().get("metadata");
        assertThat(metaReceipt.get("internet")).isIn("DISABLED", "SKIPPED");
        assertThat((List<?>) metaReceipt.get("supplements")).isEmpty();

        // 4. 全未命中 + 互联网补充开关开启（internetSupplement=true）：实际调用 BookInternetStage 且补充结果落库
        Mockito.doReturn(null).when(organizerInternetService).freeze();
        Mockito.doReturn(null).when(organizerInternetService).freeze(Mockito.any());
        Mockito.doAnswer(inv -> inv.getArgument(0)).when(organizerInternetService).freezeRun(Mockito.any());
        AtomicInteger internetCalls = new AtomicInteger(0);
        Mockito.doAnswer(inv -> {
            BookInternetStage.Input in = inv.getArgument(0);
            if (in.enabled() && !in.sourceMatched()) {
                internetCalls.incrementAndGet();
                return new BookInternetStage.Result(BookInternetStage.Status.FOUND,
                        new EnrichmentResult("internet_supplement", Map.of(
                                "summary", FieldValue.of("互联网补充保存的简介内容", Confidence.HIGH))),
                        null, false, null, null);
            }
            return inv.callRealMethod();
        }).when(bookInternetStage).execute(Mockito.any(), Mockito.any());
        Path missOnFile = inDir.resolve("全未命中开启互联网.txt");
        Files.writeString(missOnFile, "书名：全未命中开启互联网\n作者：测试作者\n\n第一章 开端\n正文内容。", StandardCharsets.UTF_8);
        UUID missOnJobId = createOrganizerJob(inDir, libRoot, "COPY", List.of(missOnFile.toString()), List.of("changpei"), false, true);
        var missOnRun = jobService.startRun(missOnJobId);
        jobService.executeRun(missOnRun.getId());
        PipelineTask missOnTask = taskRepository.findByRunIdOrderByCreatedAtAsc(missOnRun.getId()).get(0);
        assertThat(missOnTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(internetCalls.get()).isEqualTo(1);
        Map<String, Object> missOnMeta = (Map<String, Object>) missOnTask.getOrganizationOutcome().get("metadata");
        assertThat(missOnMeta.get("internet")).isEqualTo("FOUND");
        var missOnDetailResp = http.getForEntity("/api/assets/" + missOnTask.getAssetId() + "/detail", Map.class);
        assertThat(missOnDetailResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(missOnDetailResp.getBody().get("effectiveSummary").toString()).contains("互联网补充保存的简介内容");
        Mockito.reset(bookInternetStage, organizerInternetService);

        // 5. 自定义目录规则仅有 {{material.fileName}}：预览与实际落盘路径完全一致，且验证同名冲突与只读存储不支持反馈
        Path flatLibRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-flat-lib"));
        Path flatMetaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-flat-meta"));
        MediaLibrary flatLib = libraryRepository.save(MediaLibrary.builder()
                .name("IT平铺规则库").allowedMediaTypes(List.of("BOOK")).displayOrder(4)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(flatMetaRoot.toString())
                .localMetadataRoot(flatMetaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(flatLib.getId()).storageNodeId(localNodeId)
                .rootPath(flatLibRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("平铺库目录").build());
        StorageNode localNode = storageNodeRepository.findById(localNodeId).orElseThrow();
        storageRoutingRepository.save(StorageRouting.builder()
                .libraryId(flatLib.getId()).mediaCategory("BOOK").attachmentRole("ALL")
                .primaryNode(localNode).pathTemplate("{{material.fileName}}").priority(50).build());
        storageRoutingService.refreshCache();

        var flatPreview = http.postForEntity("/api/products/novel-organizer/archive-preview", Map.of(
                "inputStorageNodeId", localNodeId.toString(),
                "outputStorageNodeId", localNodeId.toString(),
                "outputPath", flatLibRoot.toRealPath().toString(),
                "fileName", "直落样本.txt",
                "sourceFileAction", "COPY",
                "hasMetadataSources", true), Map.class);
        assertThat(flatPreview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(flatPreview.getBody().get("pathRule")).isEqualTo("{{material.fileName}}");
        assertThat(flatPreview.getBody().get("targetSubdir")).isEqualTo("");
        assertThat(flatPreview.getBody().get("relativePath")).isEqualTo("直落样本.txt");
        assertThat(flatPreview.getBody().get("estimated")).isEqualTo(false);
        assertThat((List<?>) flatPreview.getBody().get("pendingFields")).isEmpty();
        assertThat(flatPreview.getBody().get("sameNameConflict")).isEqualTo(false);

        var ruleSample = http.postForEntity("/api/storage-routings/preview", Map.of(
                "libraryId", flatLib.getId(), "mediaCategory", "BOOK",
                "title", "直落样本", "author", "平铺作者", "fileName", "直落样本.txt"), Map.class);
        assertThat(ruleSample.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ruleSample.getBody()).containsEntry("template", flatPreview.getBody().get("pathRule"))
                .containsEntry("relativePath", flatPreview.getBody().get("relativePath"));

        Path flatSource = inDir.resolve("直落样本.txt");
        Files.writeString(flatSource, "书名：直落样本\n作者：平铺作者\n\n第一章 内容\n测试平铺落盘。", StandardCharsets.UTF_8);
        Path secondFlatSource = Files.writeString(inDir.resolve("另一本平铺样本.txt"),
                "书名：另一本平铺样本\n作者：平铺作者\n\n第一章 内容\n测试批量平铺落盘。", StandardCharsets.UTF_8);
        var batchPreview = http.postForEntity("/api/products/novel-organizer/archive-preview/batch",
                new BookArchivePreviewService.BatchPreviewRequest(localNodeId, localNodeId, flatLibRoot.toString(), "COPY",
                        List.of(flatSource.getFileName().toString(), secondFlatSource.getFileName().toString())),
                BookArchivePreviewService.BatchPreviewResponse.class);
        assertThat(batchPreview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(batchPreview.getBody().files()).containsExactly(
                new BookArchivePreviewService.FilePreview("直落样本.txt", false, "CHECKED_CLEAR", false),
                new BookArchivePreviewService.FilePreview("另一本平铺样本.txt", false, "CHECKED_CLEAR", false));
        UUID flatJobId = createOrganizerJob(inDir, flatLibRoot, "COPY",
                List.of(flatSource.toString(), secondFlatSource.toString()), List.of());
        var flatRun = jobService.startRun(flatJobId);
        jobService.executeRun(flatRun.getId());
        var flatTasks = taskRepository.findByRunIdOrderByCreatedAtAsc(flatRun.getId());
        assertThat(flatTasks).hasSize(2)
                .allSatisfy(task -> assertThat(task.getStatus()).isIn("SUCCESS", "WARN"));
        for (var preview : batchPreview.getBody().files()) {
            assertThat(flatLibRoot.resolve(preview.relativePath())).isRegularFile();
        }
        assertThat(Files.exists(flatLibRoot.resolve("直落样本").resolve("直落样本.txt"))).isFalse();

        for (var task : flatTasks) {
            var detail = http.getForEntity("/api/pipeline/tasks/{taskId}/detail", Map.class, task.getId());
            assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(detail.getBody().get("contentVersionId")).isEqualTo(task.getContentVersionId().toString());
            var files = (List<Map<String, Object>>) detail.getBody().get("versionFiles");
            assertThat(files).allSatisfy(file ->
                    assertThat(file.get("contentVersionId")).isEqualTo(task.getContentVersionId().toString()));
            var saved = files.stream().filter(file -> "BOOK_DOCUMENT".equals(file.get("publicationPurpose")))
                    .findFirst().orElseThrow();
            var reading = http.getForEntity("/api/assets/{assetId}/reader-source/{fileId}/{fileName}",
                    byte[].class, task.getAssetId(), saved.get("id"), saved.get("fileName"));
            assertThat(reading.getStatusCode()).isEqualTo(HttpStatus.OK);
            String expectedTitle = task.getFilePath().equals(flatSource.toString()) ? "书名：直落样本" : "书名：另一本平铺样本";
            byte[] body = reading.getBody();
            if (body.length > 1 && body[0] == (byte) 0x1f && body[1] == (byte) 0x8b) {
                try (var gzip = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(body))) {
                    body = gzip.readAllBytes();
                }
            }
            assertThat(new String(body, StandardCharsets.UTF_8)).contains(expectedTitle);
        }

        // 同名冲突与只读存储不支持反馈
        var conflictPreview = http.postForEntity("/api/products/novel-organizer/archive-preview", Map.of(
                "inputStorageNodeId", localNodeId.toString(),
                "outputStorageNodeId", localNodeId.toString(),
                "outputPath", flatLibRoot.toRealPath().toString(),
                "fileName", "直落样本.txt",
                "sourceFileAction", "COPY",
                "hasMetadataSources", false), Map.class);
        assertThat(conflictPreview.getBody().get("sameNameConflict")).isEqualTo(true);

        StorageNode readonlyNode = storageNodeRepository.save(StorageNode.builder()
                .name("IT-Readonly").providerType("LOCAL").autoSwitchThreshold(0L)
                .isReadonly(true).connectionConfig("{}").build());
        var readonlyPreview = http.postForEntity("/api/products/novel-organizer/archive-preview", Map.of(
                "inputStorageNodeId", localNodeId.toString(),
                "outputStorageNodeId", readonlyNode.getId().toString(),
                "outputPath", flatLibRoot.toRealPath().toString(),
                "fileName", "直落样本.txt",
                "sourceFileAction", "COPY",
                "hasMetadataSources", false), Map.class);
        assertThat(readonlyPreview.getBody().get("supported")).isEqualTo(false);
        assertThat(readonlyPreview.getBody().get("unsupportedReason").toString()).contains("只读");

        // 同一个输出目录归属两个库：预览与正式提交报完全一致的阻碍原因
        Path twoLibDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-two-libs"));
        Path twoLibMetaA = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-two-meta-a"));
        Path twoLibMetaB = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-two-meta-b"));
        MediaLibrary twoLibA = libraryRepository.save(MediaLibrary.builder()
                .name("IT冲突库A").allowedMediaTypes(List.of("BOOK")).displayOrder(7)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(twoLibMetaA.toString())
                .localMetadataRoot(twoLibMetaA.toString()).build());
        MediaLibrary twoLibB = libraryRepository.save(MediaLibrary.builder()
                .name("IT冲突库B").allowedMediaTypes(List.of("BOOK")).displayOrder(8)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(twoLibMetaB.toString())
                .localMetadataRoot(twoLibMetaB.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(twoLibA.getId()).storageNodeId(localNodeId)
                .rootPath(twoLibDir.toRealPath().toString()).role("MEDIA_FORMAL").displayName("冲突目录A").build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(twoLibB.getId()).storageNodeId(localNodeId)
                .rootPath(twoLibDir.toRealPath().toString()).role("MEDIA_FORMAL").displayName("冲突目录B").build());
        var twoLibPreview = http.postForEntity("/api/products/novel-organizer/archive-preview", Map.of(
                "inputStorageNodeId", localNodeId.toString(),
                "outputStorageNodeId", localNodeId.toString(),
                "outputPath", twoLibDir.toRealPath().toString(),
                "fileName", "直落样本.txt",
                "sourceFileAction", "COPY",
                "hasMetadataSources", false), Map.class);
        assertThat(twoLibPreview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(twoLibPreview.getBody().get("supported")).isEqualTo(false);
        assertThat(twoLibPreview.getBody().get("unsupportedReason")).isEqualTo("输出目录属于多个库，请先明确库目录归属");
        assertThat(twoLibPreview.getBody().get("pathRule")).isEqualTo("");
        assertThatThrownBy(() -> {
            UUID twoLibJobId = createOrganizerJob(inDir, twoLibDir, "COPY", List.of(flatSource.toString()), List.of());
            jobService.startRun(twoLibJobId);
        })
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("输出目录属于多个库，请先明确库目录归属");

        // 6. 验证「原件传输失败」与重试：首次 publishDeferred 返回失败 → archiveStages.originalTransfer=FAILED、MOVE 来源保留；重试成功并清理来源
        AtomicBoolean failTransfer = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failTransfer.get()) {
                return new BookOriginalPublication.PublishOutcome(
                        new VfsSaveExecutor.ExecuteResult(List.of(), List.of(
                                new VfsSaveExecutor.FailedCommand(AssetRole.ORIGINAL_SOURCE, "mock", "模拟目标存储写入超时"))),
                        List.of());
            }
            return inv.callRealMethod();
        }).when(bookOriginalPublication).publishDeferred(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Path transferFailSource = inDir.resolve("传输失败样本.txt");
        Files.writeString(transferFailSource, "书名：传输失败样本\n作者：测试\n\n第一章 内容\n用于验证原件传输失败重试。", StandardCharsets.UTF_8);
        UUID transferJobId = createOrganizerJob(inDir, libRoot, "MOVE", List.of(transferFailSource.toString()), List.of());
        var transferRun = jobService.startRun(transferJobId);
        jobService.executeRun(transferRun.getId());
        PipelineTask transferFailedTask = taskRepository.findByRunIdOrderByCreatedAtAsc(transferRun.getId()).get(0);
        assertThat(transferFailedTask.getStatus()).isEqualTo("FAILED");
        assertThat(transferFailedTask.getErrorMessage()).contains("原件传输失败");
        assertThat(Files.exists(transferFailSource)).isTrue();
        Map<String, Object> transferStages = (Map<String, Object>) transferFailedTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) transferStages.get("originalTransfer")).get("status")).isEqualTo("FAILED");

        failTransfer.set(false);
        var transferRetryRun = jobService.activateRunForRetry(transferFailedTask.getId());
        jobService.executeBookTask(transferFailedTask.getId(), transferRetryRun.getId());
        PipelineTask transferDoneTask = taskRepository.findById(transferFailedTask.getId()).orElseThrow();
        assertThat(transferDoneTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(transferFailSource)).isFalse();
        assertThat(Files.exists(libRoot.resolve("传输失败样本").resolve("传输失败样本.txt"))).isTrue();

        // 7. 第 5/6 项：从正常整理入口提交上下两卷（confirmedFragments VOLUME 1/2）→ 正常上传封面与编辑锁字段 → 空库重扫与二次重扫防重
        Path multiRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-multi-lib"));
        Path multiMeta1 = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-multi-meta1"));
        MediaLibrary multiLib1 = libraryRepository.save(MediaLibrary.builder()
                .name("IT多卷源库").allowedMediaTypes(List.of("BOOK")).displayOrder(5)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(multiMeta1.toString())
                .localMetadataRoot(multiMeta1.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(multiLib1.getId()).storageNodeId(localNodeId)
                .rootPath(multiRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("多卷源目录").build());
        Path vol1Src = inDir.resolve("长夜余火-上卷.txt");
        Path vol2Src = inDir.resolve("长夜余火-下卷.txt");
        Files.writeString(vol1Src, "书名：长夜余火\n作者：爱潜水的乌贼\n\n第一章 上卷开篇\n上卷正文。", StandardCharsets.UTF_8);
        Files.writeString(vol2Src, "书名：长夜余火\n作者：爱潜水的乌贼\n\n第一百章 下卷终章\n下卷正文。", StandardCharsets.UTF_8);
        String vol1Sha = DigestUtil.computeContentHash(vol1Src);
        String vol2Sha = DigestUtil.computeContentHash(vol2Src);
        var confirmedGroup = new ConfirmedFragments.Group("vol-changyeyuhuo", "长夜余火", List.of(
                new ConfirmedFragments.File(vol1Src.toRealPath().toString(), vol1Sha, 1, "VOLUME"),
                new ConfirmedFragments.File(vol2Src.toRealPath().toString(), vol2Sha, 2, "VOLUME")
        ));
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("analysis.ai", false),
                "retries", 0, "exhausted", "continue"));
        var multiCreated = products.createJob("novel-organizer", new ProductJobRequest(
                null,
                new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("analysis.ai", false, "internetSupplement", false, "recognizeFragments", true),
                Map.of(),
                List.of(vol1Src.toRealPath().toString(), vol2Src.toRealPath().toString()),
                null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, multiRoot.toRealPath().toString()),
                "COPY", List.of(confirmedGroup), null));
        var multiRun = jobService.startRun(multiCreated.id());
        jobService.executeRun(multiRun.getId());
        var multiTasks = taskRepository.findByRunIdOrderByCreatedAtAsc(multiRun.getId());
        assertThat(multiTasks).hasSize(2);
        assertThat(multiTasks).allSatisfy(t -> assertThat(t.getStatus()).isIn("SUCCESS", "WARN"));

        // 核对正常入口归组：1 个 VOLUMES 组、2 个有序条目 [1, 2]、2 份归档原件与作品目录 book.manifest.json
        var multiGroups = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(multiLib1.getId());
        assertThat(multiGroups).hasSize(1);
        var multiGroup = multiGroups.get(0);
        assertThat(multiGroup.getOrganizationMode()).isEqualTo("VOLUMES");
        var multiEntries = collectionEntryRepository.findByGroupIdOrderByPositionAsc(multiGroup.getId());
        assertThat(multiEntries).hasSize(2);
        assertThat(multiEntries.stream().map(CollectionEntry::getPosition).toList()).containsExactly(1, 2);
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(multiGroup.getId())).hasSize(2);
        assertThat(Files.exists(multiRoot.resolve("长夜余火").resolve("长夜余火-上卷.txt"))).isTrue();
        assertThat(Files.exists(multiRoot.resolve("长夜余火").resolve("长夜余火-下卷.txt"))).isTrue();
        assertThat(Files.exists(multiRoot.resolve("长夜余火").resolve("work.json"))).isTrue();
        assertThat(Files.exists(multiRoot.resolve("长夜余火").resolve("长夜余火-上卷.txt.json"))).isTrue();
        assertThat(Files.exists(multiRoot.resolve("长夜余火").resolve("长夜余火-下卷.txt.json"))).isTrue();

        // 通过正常编辑入口上传封面（PNG）并人工修改＋锁定字段
        byte[] pngCover = new byte[] {
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                0x08, 0x02, 0x00, 0x00, 0x00, (byte) 0x90, 0x77, 0x53, (byte) 0xDE
        };
        collectionMetadataService.storeCover(multiGroup.getId(), pngCover, "png");
        var adoptResp = http.postForEntity("/api/collections/" + multiGroup.getId() + "/adopt", Map.of(
                "patch", Map.of("title", "长夜余火·精校双卷本", "publisher", "起点精装社"),
                "addLocks", List.of("title", "publisher")), Map.class);
        assertThat(adoptResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        var coverGet1 = http.getForEntity("/api/collections/" + multiGroup.getId() + "/cover", byte[].class);
        assertThat(coverGet1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(coverGet1.getBody()).isEqualTo(pngCover);

        // 空库重扫多卷目录 → 核对卷序 [1, 2]、封面字节与锁定字段完整恢复
        Path multiMeta2 = Files.createDirectories(mediaDir.toRealPath().resolve("flow3-multi-meta2"));
        MediaLibrary multiLib2 = libraryRepository.save(MediaLibrary.builder()
                .name("IT多卷空库").allowedMediaTypes(List.of("BOOK")).displayOrder(6)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(multiMeta2.toString())
                .localMetadataRoot(multiMeta2.toString()).build());
        MediaLibraryDirectory multiDir2 = libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(multiLib2.getId()).storageNodeId(localNodeId)
                .rootPath(multiRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("多卷空库目录").build());
        var multiScan1 = libraryDirectoryScanner.scan(multiLib2.getId(), multiDir2.getId(), () -> {}, p -> {});
        assertThat(((Number) multiScan1.get("failed")).intValue()).isZero();
        var restoredMultiGroups = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(multiLib2.getId());
        assertThat(restoredMultiGroups).hasSize(1);
        var restoredGroup = restoredMultiGroups.get(0);
        assertThat(restoredGroup.getOrganizationMode()).isEqualTo("VOLUMES");
        assertThat(restoredGroup.getAdoptedMetadata().get("title")).isEqualTo("长夜余火·精校双卷本");
        assertThat(restoredGroup.getAdoptedMetadata().get("publisher")).isEqualTo("起点精装社");
        assertThat(restoredGroup.getLockedFields()).contains("title", "publisher");
        var restoredEntries = collectionEntryRepository.findByGroupIdOrderByPositionAsc(restoredGroup.getId());
        assertThat(restoredEntries).hasSize(2);
        assertThat(restoredEntries.stream().map(CollectionEntry::getPosition).toList()).containsExactly(1, 2);
        var restoredVolFiles = collectionFileRepository.findByGroupIdOrderByPositionAsc(restoredGroup.getId());
        assertThat(restoredVolFiles).hasSize(2);
        var coverGet2 = http.getForEntity("/api/collections/" + restoredGroup.getId() + "/cover", byte[].class);
        assertThat(coverGet2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(coverGet2.getBody()).isEqualTo(pngCover);

        // 同库二次重扫防重：组数仍为 1、条目仍为 2、卷文件数仍为 2
        var multiScan2 = libraryDirectoryScanner.scan(multiLib2.getId(), multiDir2.getId(), () -> {}, p -> {});
        assertThat(((Number) multiScan2.get("failed")).intValue()).isZero();
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(multiLib2.getId())).hasSize(1);
        assertThat(collectionEntryRepository.findByGroupIdOrderByPositionAsc(restoredGroup.getId())).hasSize(2);
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(restoredGroup.getId())).hasSize(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow4_twoAiSwitchesGlobalInheritanceAndPerRunOverrideAndNearTitleMiss() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow4-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow4-lib"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow4-meta"));
        MediaLibrary lib = libraryRepository.save(MediaLibrary.builder()
                .name("IT双AI开关库").allowedMediaTypes(List.of("BOOK")).displayOrder(9)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("双AI开关目录").build());

        var callOrder = new ArrayList<String>();
        var identityAiCalls = new AtomicInteger(0);
        var textAiCalls = new AtomicInteger(0);

        // 1. 受控来源：
        //    - changpei 直接返回 FOUND（模拟插件直返近名另一部作品《长安十二时辰·后传》，带 cp-sequel-999 与简介）
        //    - douban 返回 NEEDS_SELECTION（近名另一部作品《长安十二时辰·后传》）
        //    验证两条路径均被第 25 项排除、后续已选来源仍查完、落库不带入后传来源 ID 或资料，并继续后续 AI 开关。
        sourcePlugins.clear();
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0",
                controlledMetadataPlugin("changpei", "长佩文学", in -> {
                    callOrder.add("source-lookup-changpei");
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.FOUND,
                            Map.of(
                                    "title", FieldValue.of("长安十二时辰·后传", Confidence.HIGH),
                                    "author", FieldValue.of("马伯庸", Confidence.HIGH),
                                    "summary", FieldValue.of("后传简介不应落库", Confidence.HIGH),
                                    "externalIds", FieldValue.of(List.of(Map.of("source", "changpei", "identifier", "cp-sequel-999")), Confidence.HIGH)),
                            null, true, List.of(), null);
                })));
        sourcePlugins.put("douban", new Pf4jPluginManager.MetadataCapability("p-db", "1.0.0",
                controlledMetadataPlugin("douban", "豆瓣图书", in -> {
                    callOrder.add("source-lookup-douban");
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                            new SourceArbitrationRequest("douban", in.title(), in.author(), 1,
                                    List.of("长安十二时辰·后传"), TitleMatchUtil.MatchReason.NO_TITLE_MATCH,
                                    List.of(new SourceArbitrationRequest.CandidateSummary(
                                            "douban", "db-near-other", "长安十二时辰·后传", List.of("马伯庸"),
                                            "另一部近名作品", "博集天卷 · 2021"))));
                })));

        // 2. 查源前身份 AI 夹具：包装真实 BookIdentityPlugin，按冻结后的 model 是否非空计数并按真实阶段顺序执行
        var realIdentityCap = pluginManager.requireBookIdentity(MediaFormat.TXT);
        BookIdentityPlugin wrappedIdentity = new BookIdentityPlugin() {
            @Override public Set<MediaFormat> formats() { return realIdentityCap.plugin().formats(); }
            @Override public BookPluginSettings settings() { return realIdentityCap.plugin().settings(); }
            @Override public Result extract(Input input) {
                var base = realIdentityCap.plugin().extract(new Input(
                        input.document(), input.embedded(), input.corrections(),
                        "", null, null, input.execution()));
                if (input.model() != null && !input.model().isBlank()) {
                    identityAiCalls.incrementAndGet();
                    callOrder.add("identity-ai");
                    var fields = new LinkedHashMap<>(base.fields());
                    fields.put("author", FieldValue.of("身份AI提取作者", Confidence.HIGH));
                    fields.put("creators", FieldValue.of(List.of(Map.of("name", "身份AI提取作者", "role", "AUTHOR")), Confidence.HIGH));
                    return new Result(fields, "AI", base.warnings(), base.review());
                }
                return base;
            }
        };
        var wrappedIdentityCap = new Pf4jPluginManager.IdentityCapability(
                realIdentityCap.pluginId(), realIdentityCap.version(), wrappedIdentity, realIdentityCap.ai(), realIdentityCap.memo());
        Mockito.doReturn(wrappedIdentityCap).when(pluginManager).requireBookIdentity(MediaFormat.TXT);

        // 3. 查源后正文 AI 夹具：注册为真实 BookSupplementPlugin 扩展，经 BookTaskSupplementStage 实际调用
        final String textExtId = "extension.fixture-text-ai";
        final String textExtCapId = textExtId;
        BookSupplementPlugin controlledTextAi = new BookSupplementPlugin() {
            @Override public Declaration declaration() {
                return new Declaration(textExtId, "正文AI分析", "查源后分析正文补充简介与标签",
                        Set.of());
            }
            @Override public BookPluginSettings settings() {
                return new BookPluginSettings("FixtureTextAi", new PluginConfigurationSpec(List.of(), Set.of()));
            }
            @Override public Result supplement(Input input) {
                textAiCalls.incrementAndGet();
                callOrder.add("text-ai");
                return new Result(Status.ENRICHED, new EnrichmentResult("ai_text_analysis", Map.of(
                        "summary", FieldValue.of("正文AI补充保存的简介", Confidence.HIGH))));
            }
        };
        var textExtCap = new Pf4jPluginManager.ExtensionCapability("p-text-ai", "1.0.0", controlledTextAi, null, null, null);
        Mockito.doAnswer(inv -> {
            var map = new LinkedHashMap<String, Pf4jPluginManager.ExtensionCapability>(
                    (Map<String, Pf4jPluginManager.ExtensionCapability>) inv.callRealMethod());
            map.put(textExtId, textExtCap);
            return Map.copyOf(map);
        }).when(pluginManager).captureBookExtensions();
        Mockito.doAnswer(inv -> {
            var settings = new LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) inv.callRealMethod());
            sourcePlugins.values().forEach(cap -> {
                var decl = cap.plugin().declaration();
                settings.put(decl.configurationId(), new Pf4jPluginManager.SettingsCapability(
                        cap.pluginId(), cap.version(), new BookPluginSettings(decl.configurationId(), decl.globalConfiguration())));
            });
            settings.put(controlledTextAi.settings().id(), new Pf4jPluginManager.SettingsCapability(
                    "p-text-ai", "1.0.0", controlledTextAi.settings()));
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();

        // 写入正式插件默认配置（plugin.node.BookIdentityExtractorNode），不走真实付费网络，不 mock freezeBook
        String fixtureModelRef = new com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef(
                UUID.randomUUID(), "fixture-model").configurationValue();
        systemSettingsService.saveSetting("plugin.node." + realIdentityCap.plugin().settings().id(),
                Map.of("aiModel", fixtureModelRef));
        Mockito.doAnswer(inv -> inv.getArgument(0)).when(aiCapabilityService).freezeRun(Mockito.any(), Mockito.anyList());

        // 用例 A：全局两开关均关闭（identityAi=false, analysis.ai=false, textExt=false），inherit 提交 → 均 0 次调用，双源均查完且近名 FOUND/NEEDS_SELECTION 均被排除不暂停，正常保存且不含后传资料
        Path fileA = inDir.resolve("长安十二时辰·前传-A.txt");
        Files.writeString(fileA, "书名：长安十二时辰·前传\n作者：马伯庸\n\n第一章 开端\n样本A正文。", StandardCharsets.UTF_8);
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("identityAi", false, "analysis.ai", false, "metadata.p-cp.changpei", true, "metadata.p-db.douban", true, textExtCapId, false),
                "retries", 0, "exhausted", "continue"));
        assertThat(products.organizerSettings().get("identityAi")).isEqualTo(false);
        var jobA = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit"), Map.of(),
                List.of(fileA.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var runA = jobService.startRun(jobA.id());
        jobService.executeRun(runA.getId());
        PipelineTask taskA = taskRepository.findByRunIdOrderByCreatedAtAsc(runA.getId()).get(0);
        assertThat(taskA.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(identityAiCalls.get()).isZero();
        assertThat(textAiCalls.get()).isZero();
        assertThat(callOrder).containsExactly("source-lookup-changpei", "source-lookup-douban");
        var detailA = http.getForEntity("/api/assets/" + taskA.getAssetId() + "/detail", Map.class);
        assertThat(detailA.getBody().toString()).doesNotContain("cp-sequel-999").doesNotContain("后传简介不应落库");

        // 用例 B：全局仅开身份 AI（identityAi=true），正文 AI 关闭（analysis.ai=false, textExt=false），inherit 提交 → 仅身份 AI 在查源前调用 1 次，不连带打开正文 AI
        callOrder.clear();
        Path fileB = inDir.resolve("长安十二时辰·前传-B.txt");
        Files.writeString(fileB, "书名：长安十二时辰·前传\n\n第一章 开端\n样本B正文无署名。", StandardCharsets.UTF_8);
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("identityAi", true, "analysis.ai", false, "metadata.p-cp.changpei", true, "metadata.p-db.douban", true, textExtCapId, false),
                "retries", 0, "exhausted", "continue"));
        var jobB = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit"), Map.of(),
                List.of(fileB.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var runB = jobService.startRun(jobB.id());
        jobService.executeRun(runB.getId());
        PipelineTask taskB = taskRepository.findByRunIdOrderByCreatedAtAsc(runB.getId()).get(0);
        assertThat(taskB.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(identityAiCalls.get()).isEqualTo(1);
        assertThat(textAiCalls.get()).isZero();
        assertThat(callOrder).containsExactly("identity-ai", "source-lookup-changpei", "source-lookup-douban");
        var detailB = http.getForEntity("/api/assets/" + taskB.getAssetId() + "/detail", Map.class);
        assertThat(detailB.getBody().toString()).contains("身份AI提取作者").doesNotContain("cp-sequel-999");

        // 用例 C：本次覆盖（policyMode=custom）：关身份 AI（identityAi=false）、开正文 AI（textExt=true）→ 仅正文 AI 在查源后调用 1 次，不连带打开身份 AI，全局配置不变
        callOrder.clear(); identityAiCalls.set(0); textAiCalls.set(0);
        Path fileC = inDir.resolve("长安十二时辰·前传-C.txt");
        Files.writeString(fileC, "书名：长安十二时辰·前传\n作者：马伯庸\n\n第一章 开端\n样本C正文。", StandardCharsets.UTF_8);
        var jobC = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "custom", "identityAi", false, "analysis.ai", false, "metadata.p-cp.changpei", true, "metadata.p-db.douban", true, textExtCapId, true),
                Map.of(), List.of(fileC.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var runC = jobService.startRun(jobC.id());
        jobService.executeRun(runC.getId());
        PipelineTask taskC = taskRepository.findByRunIdOrderByCreatedAtAsc(runC.getId()).get(0);
        assertThat(taskC.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(identityAiCalls.get()).isZero();
        assertThat(textAiCalls.get()).isEqualTo(1);
        assertThat(callOrder).containsExactly("source-lookup-changpei", "source-lookup-douban", "text-ai");
        var detailC = http.getForEntity("/api/assets/" + taskC.getAssetId() + "/detail", Map.class);
        assertThat(detailC.getBody().get("effectiveSummary").toString()).contains("正文AI补充保存的简介");
        assertThat(detailC.getBody().toString()).doesNotContain("身份AI提取作者").doesNotContain("cp-sequel-999");
        assertThat(products.organizerSettings().get("identityAi")).isEqualTo(true);

        // 用例 D：全局两开关均开（identityAi=true, textExt=true），inherit 提交 → 身份 AI（查源前）与正文 AI（查源后）按序各调 1 次，两者结果均落库
        callOrder.clear(); identityAiCalls.set(0); textAiCalls.set(0);
        Path fileD = inDir.resolve("长安十二时辰·前传-D.txt");
        Files.writeString(fileD, "书名：长安十二时辰·前传\n\n第一章 开端\n样本D正文。", StandardCharsets.UTF_8);
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("identityAi", true, "analysis.ai", false, "metadata.p-cp.changpei", true, "metadata.p-db.douban", true, textExtCapId, true),
                "retries", 0, "exhausted", "continue"));
        var jobD = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit"), Map.of(),
                List.of(fileD.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var runD = jobService.startRun(jobD.id());
        jobService.executeRun(runD.getId());
        PipelineTask taskD = taskRepository.findByRunIdOrderByCreatedAtAsc(runD.getId()).get(0);
        assertThat(taskD.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(identityAiCalls.get()).isEqualTo(1);
        assertThat(textAiCalls.get()).isEqualTo(1);
        assertThat(callOrder).containsExactly("identity-ai", "source-lookup-changpei", "source-lookup-douban", "text-ai");
        var detailD = http.getForEntity("/api/assets/" + taskD.getAssetId() + "/detail", Map.class);
        assertThat(detailD.getBody().toString()).contains("身份AI提取作者").doesNotContain("cp-sequel-999");
        assertThat(detailD.getBody().get("effectiveSummary").toString()).contains("正文AI补充保存的简介");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow5_resumeFromRealCheckpointsPreservesNearTitleRejectionAndPartialSourceResume() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow5-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow5-lib"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow5-meta"));
        MediaLibrary lib = libraryRepository.save(MediaLibrary.builder()
                .name("IT续跑核对库").allowedMediaTypes(List.of("BOOK")).displayOrder(10)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("续跑核对目录").build());

        // 场景 1：全部来源已有检查点再续跑（长佩直返后传 FOUND，豆瓣未命中；首次在本地索引登记失败，重试续跑）
        var cpCalls1 = new AtomicInteger(0);
        var dbCalls1 = new AtomicInteger(0);
        sourcePlugins.clear();
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0",
                controlledMetadataPlugin("changpei", "长佩文学", in -> {
                    cpCalls1.incrementAndGet();
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.FOUND,
                            Map.of(
                                    "title", FieldValue.of("长安十二时辰·后传", Confidence.HIGH),
                                    "author", FieldValue.of("马伯庸", Confidence.HIGH),
                                    "summary", FieldValue.of("后传简介不应落库", Confidence.HIGH),
                                    "externalIds", FieldValue.of(List.of(Map.of("source", "changpei", "identifier", "cp-sequel-999")), Confidence.HIGH)),
                            null, true, List.of(), null);
                })));
        sourcePlugins.put("douban", new Pf4jPluginManager.MetadataCapability("p-db", "1.0.0",
                controlledMetadataPlugin("douban", "豆瓣图书", in -> {
                    dbCalls1.incrementAndGet();
                    return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
                })));

        Path file1 = inDir.resolve("长安十二时辰·前传-全续跑.txt");
        Files.writeString(file1, "书名：长安十二时辰·前传\n作者：马伯庸\n\n第一章 开端\n全源检查点续跑正文。", StandardCharsets.UTF_8);

        AtomicBoolean failIndexOnce = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failIndexOnce.get()) throw new IllegalStateException("模拟首次索引登记中断以触发续跑");
            return inv.callRealMethod();
        }).when(libraryPublicationIndexer).register(Mockito.any(), Mockito.any(), Mockito.any());

        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("identityAi", false, "analysis.ai", false,
                        "metadata.p-cp.changpei", true, "metadata.p-db.douban", true),
                "retries", 0, "exhausted", "continue"));
        var job1 = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit"), Map.of(),
                List.of(file1.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var run1 = jobService.startRun(job1.id());
        jobService.executeRun(run1.getId());

        PipelineTask failedTask1 = taskRepository.findByRunIdOrderByCreatedAtAsc(run1.getId()).get(0);
        assertThat(failedTask1.getStatus()).isEqualTo("FAILED");
        assertThat(cpCalls1.get()).isEqualTo(1);
        assertThat(dbCalls1.get()).isEqualTo(1);

        // 修复索引登记并走真实续跑入口：不重查已完成的两个来源，且后传仍被判为 NOT_FOUND 不落库
        failIndexOnce.set(false);
        var retryRun1 = jobService.activateRunForRetry(failedTask1.getId());
        jobService.executeBookTask(failedTask1.getId(), retryRun1.getId());
        PipelineTask doneTask1 = taskRepository.findById(failedTask1.getId()).orElseThrow();
        assertThat(doneTask1.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(cpCalls1.get()).isEqualTo(1);
        assertThat(dbCalls1.get()).isEqualTo(1);
        var detail1 = http.getForEntity("/api/assets/" + doneTask1.getAssetId() + "/detail", Map.class);
        assertThat(detail1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail1.getBody().get("effectiveTitle")).isEqualTo("长安十二时辰·前传");
        assertThat(detail1.getBody().toString()).doesNotContain("cp-sequel-999").doesNotContain("后传简介不应落库");

        // 场景 2：只查完部分来源再续跑（长佩直返后传 FOUND 已落检查点，豆瓣首次 ERROR 中断；修复后豆瓣命中前传，续跑只查豆瓣且最终只采用前传）
        var cpCalls2 = new AtomicInteger(0);
        var dbCalls2 = new AtomicInteger(0);
        AtomicBoolean failDoubanOnce = new AtomicBoolean(true);
        sourcePlugins.clear();
        sourcePlugins.put("changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1.0.0",
                controlledMetadataPlugin("changpei", "长佩文学", in -> {
                    cpCalls2.incrementAndGet();
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.FOUND,
                            Map.of(
                                    "title", FieldValue.of("长安十二时辰·后传", Confidence.HIGH),
                                    "author", FieldValue.of("马伯庸", Confidence.HIGH),
                                    "summary", FieldValue.of("后传简介不应落库", Confidence.HIGH),
                                    "externalIds", FieldValue.of(List.of(Map.of("source", "changpei", "identifier", "cp-sequel-999")), Confidence.HIGH)),
                            null, true, List.of(), null);
                })));
        sourcePlugins.put("douban", new Pf4jPluginManager.MetadataCapability("p-db", "1.0.0",
                controlledMetadataPlugin("douban", "豆瓣图书", in -> {
                    dbCalls2.incrementAndGet();
                    if (failDoubanOnce.get()) {
                        throw new IllegalStateException("模拟豆瓣网络中断（未落检查点）");
                    }
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.FOUND,
                            Map.of(
                                    "title", FieldValue.of("长安十二时辰·前传", Confidence.HIGH),
                                    "author", FieldValue.of("马伯庸", Confidence.HIGH),
                                    "summary", FieldValue.of("前传正版简介", Confidence.HIGH),
                                    "externalIds", FieldValue.of(List.of(Map.of("source", "douban", "identifier", "db-prequel-101")), Confidence.HIGH)),
                            null, true, List.of(), null);
                })));

        Path file2 = inDir.resolve("长安十二时辰·前传-部分续跑.txt");
        Files.writeString(file2, "书名：长安十二时辰·前传\n作者：马伯庸\n\n第一章 开端\n部分检查点续跑正文。", StandardCharsets.UTF_8);

        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("identityAi", false, "analysis.ai", false,
                        "metadata.p-cp.changpei", true, "metadata.p-db.douban", true),
                "retries", 1, "exhausted", "stop"));
        var job2 = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit"), Map.of(),
                List.of(file2.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()), "COPY", List.of(), null));
        var run2 = jobService.startRun(job2.id());
        jobService.executeRun(run2.getId());

        PipelineTask failedTask2 = taskRepository.findByRunIdOrderByCreatedAtAsc(run2.getId()).get(0);
        assertThat(failedTask2.getStatus()).isEqualTo("FAILED");
        assertThat(cpCalls2.get()).isEqualTo(1);
        assertThat(dbCalls2.get()).isEqualTo(1);

        // 修复豆瓣后走真实续跑入口：不重查长佩（仍为 1），只查剩余豆瓣（变为 2），最终只采用前传且不含后传来源 ID 或简介
        failDoubanOnce.set(false);
        var retryRun2 = jobService.activateRunForRetry(failedTask2.getId());
        jobService.executeBookTask(failedTask2.getId(), retryRun2.getId());
        PipelineTask doneTask2 = taskRepository.findById(failedTask2.getId()).orElseThrow();
        assertThat(doneTask2.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(cpCalls2.get()).isEqualTo(1);
        assertThat(dbCalls2.get()).isEqualTo(2);
        var detail2 = http.getForEntity("/api/assets/" + doneTask2.getAssetId() + "/detail", Map.class);
        assertThat(detail2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail2.getBody().get("effectiveTitle")).isEqualTo("长安十二时辰·前传");
        assertThat(detail2.getBody().get("effectiveSummary").toString()).contains("前传正版简介");
        assertThat(detail2.getBody().toString()).contains("db-prequel-101")
                .doesNotContain("cp-sequel-999").doesNotContain("后传简介不应落库");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow6_copyAndMoveSkipRecordSkippedWithoutTargetRegistrationOrSourceDeletion() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow6-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow6-lib"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow6-meta"));
        MediaLibrary lib = libraryRepository.save(MediaLibrary.builder()
                .name("IT跳过测试库").allowedMediaTypes(List.of("BOOK")).displayOrder(10)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNodeId)
                .rootPath(libRoot.toRealPath().toString()).role("MEDIA_FORMAL").displayName("跳过测试目录").build());

        // 预先在目标位置放置一份不同内容的同名文件
        Path existingTargetDir = Files.createDirectories(libRoot.resolve("跳过样本"));
        Path existingTarget = Files.writeString(existingTargetDir.resolve("跳过样本.txt"), "已有目标旧内容-不可覆盖", StandardCharsets.UTF_8);

        // 关闭外部元数据刮削，直接进入归档发布阶段验证 COPY / MOVE 跳过记账
        var caps = new LinkedHashMap<String, Object>();
        caps.put("analysis.ai", false);
        for (var entry : sourcePlugins.entrySet()) {
            caps.put("metadata." + entry.getValue().pluginId() + "." + entry.getKey(), false);
        }
        products.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue", "targetConflictPolicy", "SKIP"));

        // 1) COPY 自定义书源等选项，冲突策略沿用全局 SKIP
        Path copySource = Files.writeString(inDir.resolve("跳过样本.txt"),
                "书名：跳过样本\n作者：测试作者\n\n第一章 正文\n这是待整理的新版本正文内容。", StandardCharsets.UTF_8);
        var copyCreated = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "custom", "analysis.ai", false, "internetSupplement", false), Map.of(),
                List.of(copySource.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()),
                "COPY", List.of(), null));
        var copyJob = jobRepository.findById(copyCreated.id()).orElseThrow();
        assertThat(copyJob.getBookRequest()).containsEntry("targetConflictPolicy", "SKIP");
        var copyReq = new LinkedHashMap<String, Object>(copyJob.getBookRequest());
        copyReq.put("requiredFields", List.of());
        copyReq.put("sources", List.of());
        copyReq.put("overrides", Map.of());
        copyJob.setBookRequest(copyReq);
        jobRepository.saveAndFlush(copyJob);
        var copyRun = jobService.startRun(copyCreated.id());
        jobService.executeRun(copyRun.getId());
        PipelineTask copyTask = taskRepository.findByRunIdOrderByCreatedAtAsc(copyRun.getId()).get(0);
        assertThat(copyTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.readString(existingTarget)).isEqualTo("已有目标旧内容-不可覆盖");
        assertThat(Files.exists(copySource)).isTrue();
        var copyStages = (Map<String, Object>) copyTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) copyStages.get("originalTransfer")).get("status")).isEqualTo("SKIPPED");
        assertThat(((Map<String, Object>) copyStages.get("localIndex")).get("status")).isEqualTo("SKIPPED");
        var copyPub = (Map<String, Object>) copyTask.getOrganizationOutcome().get("publication");
        assertThat((List<Map<String, Object>>) copyPub.get("skipped")).anySatisfy(s -> assertThat(s.get("role")).isEqualTo("ORIGINAL_SOURCE"));
        String existingTargetPath = existingTarget.toRealPath().toString();
        assertThat(assetFileRepository.findByAssetId(copyTask.getAssetId()).stream()
                .filter(f -> existingTargetPath.equals(f.getRemotePath())).toList()).isEmpty();
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib.getId())).isEmpty();

        // 2) 继承全局的其余设置，MOVE 单独选 SKIP（源文件和旧目标均保留）
        products.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue", "targetConflictPolicy", "ASK"));
        Path moveTargetDir = Files.createDirectories(libRoot.resolve("移动跳过样本"));
        Path moveExistingTarget = Files.writeString(moveTargetDir.resolve("移动跳过样本.txt"), "移动目标旧内容-不可覆盖", StandardCharsets.UTF_8);
        Path moveSource = Files.writeString(inDir.resolve("移动跳过样本.txt"),
                "书名：移动跳过样本\n作者：测试作者\n\n第一章 正文\n这是待移动的新版本正文内容。", StandardCharsets.UTF_8);
        var moveCreated = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "inherit", "targetConflictPolicy", "SKIP"), Map.of(),
                List.of(moveSource.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()),
                "MOVE", List.of(), null));
        var moveJob = jobRepository.findById(moveCreated.id()).orElseThrow();
        assertThat(moveJob.getBookRequest()).containsEntry("targetConflictPolicy", "SKIP").containsEntry("retries", 0);
        assertThat(products.defaultPolicy()).containsEntry("targetConflictPolicy", "ASK");
        var moveReq = new LinkedHashMap<String, Object>(moveJob.getBookRequest());
        moveReq.put("requiredFields", List.of());
        moveReq.put("sources", List.of());
        moveReq.put("overrides", Map.of());
        moveJob.setBookRequest(moveReq);
        jobRepository.saveAndFlush(moveJob);
        var moveRun = jobService.startRun(moveCreated.id());
        jobService.executeRun(moveRun.getId());
        PipelineTask moveTask = taskRepository.findByRunIdOrderByCreatedAtAsc(moveRun.getId()).get(0);
        assertThat(moveTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(moveSource)).isTrue(); // MOVE 跳过绝不删源文件！
        assertThat(Files.readString(moveExistingTarget)).isEqualTo("移动目标旧内容-不可覆盖");
        var moveStages = (Map<String, Object>) moveTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) moveStages.get("originalTransfer")).get("status")).isEqualTo("SKIPPED");
        assertThat(moveStages.get("sourceCleanup")).isNull();
        String moveExistingTargetPath = moveExistingTarget.toRealPath().toString();
        assertThat(assetFileRepository.findByAssetId(moveTask.getAssetId()).stream()
                .filter(f -> moveExistingTargetPath.equals(f.getRemotePath())).toList()).isEmpty();
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib.getId())).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow7_latestDefersOldOriginalCleanupUntilAfterWritebackForCopyAndMoveAndRetriesOnDeleteFailure() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-in"));
        Path lib1Root = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-lib1"));
        Path lib2Root = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-lib2"));
        Path lib3Root = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-lib3"));
        Path lib4Root = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-lib4"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-meta"));

        var lib1 = registerFormalLibrary("IT-LATEST库1", 21, lib1Root, metaRoot);
        var lib2 = registerFormalLibrary("IT-LATEST库2", 22, lib2Root, metaRoot);
        var lib3 = registerFormalLibrary("IT-LATEST库3", 23, lib3Root, metaRoot);
        var lib4 = registerFormalLibrary("IT-LATEST库4", 24, lib4Root, metaRoot);

        // 关闭外部元数据刮削，专注验证 LATEST 完整发布与旧原件延迟清理链路
        var caps = new LinkedHashMap<String, Object>();
        caps.put("analysis.ai", false);
        for (var entry : sourcePlugins.entrySet()) {
            caps.put("metadata." + entry.getValue().pluginId() + "." + entry.getKey(), false);
        }
        products.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));

        Path srcBook = Files.writeString(inDir.resolve("流浪地球.txt"),
                "书名：流浪地球\n作者：刘慈欣\n\n第一章 刹车时代\n这是用于验证 LATEST 完整链路的测试正文。", StandardCharsets.UTF_8);

        // ── 0) 初始 COPY 归档到 lib1，建立作品与初始旧原件登记 ──
        UUID initJobId = createLatestOrganizerJob(inDir, lib1Root, "COPY", List.of(srcBook.toRealPath().toString()), "ASK");
        var initRun = jobService.startRun(initJobId);
        jobService.executeRun(initRun.getId());
        PipelineTask initTask = taskRepository.findByRunIdOrderByCreatedAtAsc(initRun.getId()).get(0);
        assertThat(initTask.getStatus()).isIn("SUCCESS", "WARN");
        UUID workAssetId = initTask.getAssetId();
        Path lib1Archived = lib1Root.resolve("流浪地球").resolve("流浪地球.txt").toRealPath();
        assertThat(Files.exists(lib1Archived)).isTrue();
        assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);

        // ── 1) A01（COPY + LATEST）：本地索引登记失败时，旧原件物理文件与 DB 登记必须都保留 ──
        AtomicBoolean failIndex = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failIndex.get()) throw new IllegalStateException("模拟本地索引故障");
            return inv.callRealMethod();
        }).when(libraryPublicationIndexer).register(Mockito.any(), Mockito.any(), Mockito.any());

        UUID copyIndexFailJob = createLatestOrganizerJob(inDir, lib2Root, "COPY", List.of(srcBook.toRealPath().toString()), "LATEST");
        var copyIndexFailRun = jobService.startRun(copyIndexFailJob);
        jobService.executeRun(copyIndexFailRun.getId());
        PipelineTask copyIndexFailTask = taskRepository.findByRunIdOrderByCreatedAtAsc(copyIndexFailRun.getId()).get(0);
        assertThat(copyIndexFailTask.getStatus()).isEqualTo("FAILED");
        assertThat(copyIndexFailTask.getAssetId()).isEqualTo(workAssetId);
        assertThat(Files.exists(lib1Archived)).isTrue(); // 索引失败不得提前删旧原件
        assertThat(originalSourceFilesOf(workAssetId).stream().map(AssetFile::getRemotePath).toList())
                .contains(lib1Archived.toString());

        // ── 2) A01（COPY + LATEST）：索引恢复但作品资料写回失败时，旧原件物理文件与 DB 登记仍必须保留 ──
        failIndex.set(false);
        AtomicBoolean failSync = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            if (failSync.get()) return false;
            return inv.callRealMethod();
        }).when(libraryPublicationIndexer).sync(Mockito.any(), Mockito.any(), Mockito.nullable(Path.class));

        var syncFailRetry = jobService.activateRunForRetry(copyIndexFailTask.getId());
        jobService.executeBookTask(copyIndexFailTask.getId(), syncFailRetry.getId());
        PipelineTask copySyncFailTask = taskRepository.findById(copyIndexFailTask.getId()).orElseThrow();
        assertThat(copySyncFailTask.getStatus()).isEqualTo("FAILED");
        assertThat(copySyncFailTask.getErrorMessage()).contains("作品资料写入失败");
        assertThat(Files.exists(lib1Archived)).isTrue(); // 作品资料写回失败不得删旧原件
        assertThat(originalSourceFilesOf(workAssetId).stream().map(AssetFile::getRemotePath).toList())
                .contains(lib1Archived.toString());

        // ── 3) A01（COPY + LATEST）：恢复写回并重试同一任务 → 完成写回后清理旧原件，并移除旧登记 ──
        failSync.set(false);
        var copySuccessRetry = jobService.activateRunForRetry(copySyncFailTask.getId());
        jobService.executeBookTask(copySyncFailTask.getId(), copySuccessRetry.getId());
        PipelineTask copyDoneTask = taskRepository.findById(copySyncFailTask.getId()).orElseThrow();
        assertThat(copyDoneTask.getStatus()).isIn("SUCCESS", "WARN");
        Path lib2Archived = lib2Root.resolve("流浪地球").resolve("流浪地球.txt").toRealPath();
        assertThat(Files.exists(lib2Archived)).isTrue();
        assertThat(Files.exists(lib2Root.resolve("流浪地球").resolve("work.json"))).isTrue();
        assertThat(Files.exists(lib1Archived)).isFalse(); // COPY 同样在写回完成后清理了旧原件
        assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
        assertThat(originalSourceFilesOf(workAssetId).get(0).getRemotePath()).isEqualTo(lib2Archived.toString());
        var copyDoneStages = (Map<String, Object>) copyDoneTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) copyDoneStages.get("oldOriginalCleanup")).get("status")).isEqualTo("COMPLETED");
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib2.getId())).hasSize(1);
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(
                groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib1.getId()).get(0).getId())).isEmpty();

        // ── 4) A02（旧原件物理删除失败）：保留旧原件 DB 登记与具体失败原因；恢复后重试不重传、不重复登记并完成清理 ──
        Path lib2WorkDir = lib2Archived.getParent();
        var readOnlyPerms = java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x");
        var writablePerms = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(lib2WorkDir, readOnlyPerms);
        try {
            UUID delFailJob = createLatestOrganizerJob(inDir, lib3Root, "COPY", List.of(srcBook.toRealPath().toString()), "LATEST");
            var delFailRun = jobService.startRun(delFailJob);
            jobService.executeRun(delFailRun.getId());
            PipelineTask delFailTask = taskRepository.findByRunIdOrderByCreatedAtAsc(delFailRun.getId()).get(0);
            assertThat(delFailTask.getStatus()).isEqualTo("FAILED");
            assertThat(delFailTask.getErrorMessage()).contains("旧原件清理失败").contains("文件未能删除");
            var delFailStages = (Map<String, Object>) delFailTask.getOrganizationOutcome().get("archiveStages");
            Map<String, Object> cleanupStage = (Map<String, Object>) delFailStages.get("oldOriginalCleanup");
            assertThat(cleanupStage.get("status")).isEqualTo("FAILED");
            assertThat(String.valueOf(cleanupStage.get("error"))).contains("文件未能删除");

            // 物理删除失败时：旧原件文件仍在磁盘，且旧 AssetFile 登记必须完整保留！
            assertThat(Files.exists(lib2Archived)).isTrue();
            Path lib3Archived = lib3Root.resolve("流浪地球").resolve("流浪地球.txt").toRealPath();
            assertThat(Files.exists(lib3Archived)).isTrue();
            assertThat(originalSourceFilesOf(workAssetId).stream().map(AssetFile::getRemotePath).toList())
                    .containsExactlyInAnyOrder(lib2Archived.toString(), lib3Archived.toString());

            // 恢复目录写权限后重试同一任务：复用已落地的 lib3 成品（不重传、不重复登记），并完成旧原件删除与退登记
            var lib3MtimeBeforeRetry = Files.getLastModifiedTime(lib3Archived);
            Files.setPosixFilePermissions(lib2WorkDir, writablePerms);
            var delRetryRun = jobService.activateRunForRetry(delFailTask.getId());
            jobService.executeBookTask(delFailTask.getId(), delRetryRun.getId());

            PipelineTask delDoneTask = taskRepository.findById(delFailTask.getId()).orElseThrow();
            assertThat(delDoneTask.getStatus()).isIn("SUCCESS", "WARN");
            assertThat(Files.getLastModifiedTime(lib3Archived)).isEqualTo(lib3MtimeBeforeRetry); // 零重传
            assertThat(Files.exists(lib2Archived)).isFalse();
            assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
            assertThat(originalSourceFilesOf(workAssetId).get(0).getRemotePath()).isEqualTo(lib3Archived.toString());
            var delDoneStages = (Map<String, Object>) delDoneTask.getOrganizationOutcome().get("archiveStages");
            assertThat(((Map<String, Object>) delDoneStages.get("oldOriginalCleanup")).get("status")).isEqualTo("COMPLETED");
            assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib3.getId())).hasSize(1);
        } finally {
            if (Files.exists(lib2WorkDir)) {
                Files.setPosixFilePermissions(lib2WorkDir, writablePerms);
            }
        }

        // ── 5) A01（MOVE + LATEST）：目标核验、索引、资料写回完成后，同时清理旧原件与 MOVE 来源 ──
        Path moveInDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow7-move-in"));
        Path moveSrcBook = Files.copy(srcBook, moveInDir.resolve("流浪地球-移动版.txt"));
        UUID moveLatestJob = createLatestOrganizerJob(moveInDir, lib4Root, "MOVE", List.of(moveSrcBook.toRealPath().toString()), "LATEST");
        var moveLatestRun = jobService.startRun(moveLatestJob);
        jobService.executeRun(moveLatestRun.getId());
        PipelineTask moveLatestTask = taskRepository.findByRunIdOrderByCreatedAtAsc(moveLatestRun.getId()).get(0);
        assertThat(moveLatestTask.getStatus()).isIn("SUCCESS", "WARN");
        Path lib4Archived = lib4Root.resolve("流浪地球").resolve("流浪地球-移动版.txt").toRealPath();
        assertThat(Files.exists(lib4Archived)).isTrue();
        assertThat(Files.exists(lib4Root.resolve("流浪地球").resolve("work.json"))).isTrue();
        assertThat(Files.exists(moveSrcBook)).isFalse(); // MOVE 来源已清理
        assertThat(Files.exists(lib3Root.resolve("流浪地球").resolve("流浪地球.txt"))).isFalse(); // 旧原件已清理
        assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
        assertThat(originalSourceFilesOf(workAssetId).get(0).getRemotePath()).isEqualTo(lib4Archived.toString());
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib4.getId())).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow8_latestOldOriginalCleanupVerifiesIdentityAndDistinguishesAbsentFromInaccessible() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-in"));
        Path libARoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-libA"));
        Path libBRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-libB"));
        Path libCRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-libC"));
        Path libDRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-libD"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow8-meta"));

        var libA = registerFormalLibrary("IT-A01A02-库A", 31, libARoot, metaRoot);
        var libB = registerFormalLibrary("IT-A01A02-库B", 32, libBRoot, metaRoot);
        var libC = registerFormalLibrary("IT-A01A02-库C", 33, libCRoot, metaRoot);
        var libD = registerFormalLibrary("IT-A01A02-库D", 34, libDRoot, metaRoot);

        var caps = new LinkedHashMap<String, Object>();
        caps.put("analysis.ai", false);
        for (var entry : sourcePlugins.entrySet()) {
            caps.put("metadata." + entry.getValue().pluginId() + "." + entry.getKey(), false);
        }
        products.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));

        byte[] origBytes = "书名：球状闪电\n作者：刘慈欣\n\n第一章 雷雨夜\n这是原始归档内容AAA111。".getBytes(StandardCharsets.UTF_8);
        byte[] swappedSameSizeBytes = "书名：球状闪电\n作者：刘慈欣\n\n第一章 雷雨夜\n这是同长替换内容BBB222。".getBytes(StandardCharsets.UTF_8);
        assertThat(swappedSameSizeBytes.length).isEqualTo(origBytes.length);

        Path srcBook = inDir.resolve("球状闪电.txt");
        Files.write(srcBook, origBytes);

        // 0) 初始归档到 libA，建立旧原件文件、asset_files 登记与 collection_files 关联
        UUID initJob = createLatestOrganizerJob(inDir, libARoot, "COPY", List.of(srcBook.toRealPath().toString()), "ASK");
        var initRun = jobService.startRun(initJob);
        jobService.executeRun(initRun.getId());
        PipelineTask initTask = taskRepository.findByRunIdOrderByCreatedAtAsc(initRun.getId()).get(0);
        assertThat(initTask.getStatus()).isIn("SUCCESS", "WARN");
        UUID workAssetId = initTask.getAssetId();
        Path libAArchived = libARoot.resolve("球状闪电").resolve("球状闪电.txt").toRealPath();
        UUID libAFileId = originalSourceFilesOf(workAssetId).get(0).getId();
        UUID libAGroupId = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA.getId()).get(0).getId();
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libAGroupId)).hasSize(1);

        // ── 情况 1：旧路径在等待写回期间（删前）被换成另一份同大小文件 → 保留替换文件与旧登记，记录具体指纹不一致原因 ──
        AtomicBoolean swapDuringWriteback = new AtomicBoolean(true);
        Mockito.doAnswer(inv -> {
            Object res = inv.callRealMethod();
            if (swapDuringWriteback.compareAndSet(true, false)) {
                Files.write(libAArchived, swappedSameSizeBytes);
            }
            return res;
        }).when(libraryPublicationIndexer).sync(Mockito.any(), Mockito.any(), Mockito.nullable(Path.class));

        UUID swapJob = createLatestOrganizerJob(inDir, libBRoot, "COPY", List.of(srcBook.toRealPath().toString()), "LATEST");
        var swapRun = jobService.startRun(swapJob);
        jobService.executeRun(swapRun.getId());
        PipelineTask swapTask = taskRepository.findByRunIdOrderByCreatedAtAsc(swapRun.getId()).get(0);
        assertThat(swapTask.getStatus()).isEqualTo("FAILED");
        assertThat(swapTask.getErrorMessage()).contains("旧原件清理失败").contains("内容指纹与登记不一致");
        var swapStages = (Map<String, Object>) swapTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) swapStages.get("oldOriginalCleanup")).get("status")).isEqualTo("FAILED");
        assertThat(String.valueOf(((Map<String, Object>) swapStages.get("oldOriginalCleanup")).get("error")))
                .contains("内容指纹与登记不一致");

        // 核对文件与登记各自结果：替换后的同大小文件完好无损，旧登记与库关联保留；新成品 libB 已落地
        assertThat(Files.exists(libAArchived)).isTrue();
        assertThat(Files.readAllBytes(libAArchived)).isEqualTo(swappedSameSizeBytes);
        assertThat(assetFileRepository.findById(libAFileId)).isPresent();
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libAGroupId)).hasSize(1);
        Path libBArchived = libBRoot.resolve("球状闪电").resolve("球状闪电.txt").toRealPath();
        assertThat(Files.exists(libBArchived)).isTrue();

        // 恢复旧路径回原文件并重试同一任务，验证收敛到 libB 单份登记（也为后续场景建立干净基线）
        Files.write(libAArchived, origBytes);
        var swapRetry = jobService.activateRunForRetry(swapTask.getId());
        jobService.executeBookTask(swapTask.getId(), swapRetry.getId());
        PipelineTask swapDone = taskRepository.findById(swapTask.getId()).orElseThrow();
        assertThat(swapDone.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(libAArchived)).isFalse();
        assertThat(assetFileRepository.findById(libAFileId)).isEmpty();
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libAGroupId)).isEmpty();
        assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
        UUID libBFileId = originalSourceFilesOf(workAssetId).get(0).getId();
        UUID libBGroupId = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(libB.getId()).get(0).getId();

        // ── 情况 2 & 4：旧路径目录设为 000（不可访问，Files.isRegularFile 会返回 false）→ 不得按不存在退登记；恢复权限后重试继续清理 ──
        Path libBWorkDir = libBArchived.getParent();
        var noAccessPerms = java.nio.file.attribute.PosixFilePermissions.fromString("---------");
        var writablePerms = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(libBWorkDir, noAccessPerms);
        try {
            UUID inaccessibleJob = createLatestOrganizerJob(inDir, libCRoot, "COPY", List.of(srcBook.toRealPath().toString()), "LATEST");
            var inaccessibleRun = jobService.startRun(inaccessibleJob);
            jobService.executeRun(inaccessibleRun.getId());
            PipelineTask inaccessibleTask = taskRepository.findByRunIdOrderByCreatedAtAsc(inaccessibleRun.getId()).get(0);
            assertThat(inaccessibleTask.getStatus()).isEqualTo("FAILED");
            assertThat(inaccessibleTask.getErrorMessage()).contains("旧原件清理失败").contains("不可访问");
            var inaccStages = (Map<String, Object>) inaccessibleTask.getOrganizationOutcome().get("archiveStages");
            assertThat(((Map<String, Object>) inaccStages.get("oldOriginalCleanup")).get("status")).isEqualTo("FAILED");
            assertThat(String.valueOf(((Map<String, Object>) inaccStages.get("oldOriginalCleanup")).get("error")))
                    .contains("不可访问");

            // 关键断言：目录不可访问时绝不误删旧登记与库关联
            assertThat(assetFileRepository.findById(libBFileId)).isPresent();
            assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libBGroupId)).hasSize(1);
            Path libCArchived = libCRoot.resolve("球状闪电").resolve("球状闪电.txt").toRealPath();
            assertThat(Files.exists(libCArchived)).isTrue();

            // 恢复目录权限：确认旧文件仍完整在盘，再重试同一任务（零重传、不重复登记、完成旧原件删除与退登记）
            Files.setPosixFilePermissions(libBWorkDir, writablePerms);
            assertThat(Files.exists(libBArchived)).isTrue();
            assertThat(Files.readAllBytes(libBArchived)).isEqualTo(origBytes);
            var libCMtimeBeforeRetry = Files.getLastModifiedTime(libCArchived);

            var retryRun = jobService.activateRunForRetry(inaccessibleTask.getId());
            jobService.executeBookTask(inaccessibleTask.getId(), retryRun.getId());
            PipelineTask retryDone = taskRepository.findById(inaccessibleTask.getId()).orElseThrow();
            assertThat(retryDone.getStatus()).isIn("SUCCESS", "WARN");
            assertThat(Files.getLastModifiedTime(libCArchived)).isEqualTo(libCMtimeBeforeRetry); // 零重传
            assertThat(Files.exists(libBArchived)).isFalse();
            assertThat(assetFileRepository.findById(libBFileId)).isEmpty();
            assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libBGroupId)).isEmpty();
            assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
            assertThat(originalSourceFilesOf(workAssetId).get(0).getRemotePath()).isEqualTo(libCArchived.toString());
            var retryStages = (Map<String, Object>) retryDone.getOrganizationOutcome().get("archiveStages");
            assertThat(((Map<String, Object>) retryStages.get("oldOriginalCleanup")).get("status")).isEqualTo("COMPLETED");
            assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(libC.getId())).hasSize(1);
        } finally {
            if (Files.exists(libBWorkDir)) {
                Files.setPosixFilePermissions(libBWorkDir, writablePerms);
            }
        }

        // ── 情况 3：旧目录可访问且旧文件已确认物理不存在（ENOENT）→ 允许安全清理旧登记与库关联 ──
        Path libCArchived = libCRoot.resolve("球状闪电").resolve("球状闪电.txt").toRealPath();
        UUID libCFileId = originalSourceFilesOf(workAssetId).get(0).getId();
        UUID libCGroupId = groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(libC.getId()).get(0).getId();
        Files.delete(libCArchived); // 目录仍在且可访问，仅旧文件确实已被移除
        assertThat(Files.notExists(libCArchived)).isTrue();

        UUID absentJob = createLatestOrganizerJob(inDir, libDRoot, "COPY", List.of(srcBook.toRealPath().toString()), "LATEST");
        var absentRun = jobService.startRun(absentJob);
        jobService.executeRun(absentRun.getId());
        PipelineTask absentDone = taskRepository.findByRunIdOrderByCreatedAtAsc(absentRun.getId()).get(0);
        assertThat(absentDone.getStatus()).isIn("SUCCESS", "WARN");
        Path libDArchived = libDRoot.resolve("球状闪电").resolve("球状闪电.txt").toRealPath();
        assertThat(Files.exists(libDArchived)).isTrue();
        assertThat(Files.exists(libDRoot.resolve("球状闪电").resolve("work.json"))).isTrue();
        assertThat(assetFileRepository.findById(libCFileId)).isEmpty();
        assertThat(collectionFileRepository.findByGroupIdOrderByPositionAsc(libCGroupId)).isEmpty();
        assertThat(originalSourceFilesOf(workAssetId)).hasSize(1);
        assertThat(originalSourceFilesOf(workAssetId).get(0).getRemotePath()).isEqualTo(libDArchived.toString());
        var absentStages = (Map<String, Object>) absentDone.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) absentStages.get("oldOriginalCleanup")).get("status")).isEqualTo("COMPLETED");
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(libD.getId())).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void flow9_organizerEntryCoversAutoStrategyOneClickConfirmResumeAndFaultRecovery() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("flow9-in"));
        Path libRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow9-lib"));
        Path lib2Root = Files.createDirectories(mediaDir.toRealPath().resolve("flow9-lib2"));
        Path metaRoot = Files.createDirectories(mediaDir.toRealPath().resolve("flow9-meta"));

        var lib1 = registerFormalLibrary("IT-REQ-UX03-库1", 41, libRoot, metaRoot);
        var lib2 = registerFormalLibrary("IT-REQ-UX03-库2", 42, lib2Root, metaRoot);

        // ── 路径 1：自动执行（NEWER 根据真实修改时间自动覆盖 / 自动跳过，零人工打扰） ──
        var capsOff = new LinkedHashMap<String, Object>();
        capsOff.put("analysis.ai", false);
        for (var entry : sourcePlugins.entrySet()) {
            capsOff.put("metadata." + entry.getValue().pluginId() + "." + entry.getKey(), false);
        }
        products.saveOrganizerSettings(Map.of("capabilities", capsOff, "retries", 0, "exhausted", "continue"));

        Path autoTargetDir = Files.createDirectories(libRoot.resolve("自动策略样本"));
        Path autoExisting = Files.writeString(autoTargetDir.resolve("自动策略样本.txt"), "旧目标内容-时间较早", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(autoExisting, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-11-10T00:00:00Z")));

        Path newerSrc = Files.writeString(inDir.resolve("自动策略样本.txt"),
                "书名：自动策略样本\n作者：测试作者\n\n第一章 序幕\n这是修改时间更新的新版本正文内容。", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(newerSrc, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-11-28T12:00:00Z")));

        UUID newerAutoJob = createLatestOrganizerJob(inDir, libRoot, "COPY", List.of(newerSrc.toRealPath().toString()), "NEWER");
        var newerRun = jobService.startRun(newerAutoJob);
        jobService.executeRun(newerRun.getId());
        PipelineTask newerTask = taskRepository.findByRunIdOrderByCreatedAtAsc(newerRun.getId()).get(0);
        assertThat(newerTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.readString(autoExisting)).contains("这是修改时间更新的新版本正文内容");
        assertThat(Files.exists(autoTargetDir.resolve("work.json"))).isTrue();
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib1.getId())).hasSize(1);

        // 对照：来件修改时间更早 → NEWER 自动跳过，零人工打扰，现有目标与来源都完好
        Path skipTargetDir = Files.createDirectories(libRoot.resolve("自动跳过样本"));
        Path skipExisting = Files.writeString(skipTargetDir.resolve("自动跳过样本.txt"), "目标更新-不可被旧件覆盖", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(skipExisting, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-11-29T00:00:00Z")));
        Path olderSrc = Files.writeString(inDir.resolve("自动跳过样本.txt"),
                "书名：自动跳过样本\n作者：测试作者\n\n第一章 序幕\n这是一份较旧版本的正文。", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(olderSrc, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-11-01T00:00:00Z")));

        UUID olderSkipJob = createLatestOrganizerJob(inDir, libRoot, "COPY", List.of(olderSrc.toRealPath().toString()), "NEWER");
        var olderSkipRun = jobService.startRun(olderSkipJob);
        jobService.executeRun(olderSkipRun.getId());
        PipelineTask olderSkipTask = taskRepository.findByRunIdOrderByCreatedAtAsc(olderSkipRun.getId()).get(0);
        assertThat(olderSkipTask.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.readString(skipExisting)).isEqualTo("目标更新-不可被旧件覆盖");
        var olderStages = (Map<String, Object>) olderSkipTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<String, Object>) olderStages.get("originalTransfer")).get("status")).isEqualTo("SKIPPED");

        // ── 路径 2：一次确认接续（ASK 询问 + 确认期目标变化重提 + 一次确认续跑原任务并复用元数据/正文） ──
        var lookupCalls = new AtomicInteger(0);
        sourcePlugins.clear();
        sourcePlugins.put("douban", new Pf4jPluginManager.MetadataCapability("p-db", "1.0.0",
                controlledMetadataPlugin("douban", "豆瓣图书", in -> {
                    lookupCalls.incrementAndGet();
                    return new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.FOUND,
                            Map.of(
                                    "title", FieldValue.of("一次确认续跑样本", Confidence.HIGH),
                                    "author", FieldValue.of("续跑作者", Confidence.HIGH),
                                    "summary", FieldValue.of("已核验元数据简介", Confidence.HIGH)),
                            null, true, List.of(), null);
                })));
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("analysis.ai", false, "metadata.p-db.douban", true),
                "retries", 0, "exhausted", "continue"));

        Path confirmTargetDir = Files.createDirectories(libRoot.resolve("一次确认续跑样本"));
        Path confirmExisting = Files.writeString(confirmTargetDir.resolve("一次确认续跑样本.txt"), "已有目标初版-短", StandardCharsets.UTF_8);
        long initialExistingSize = Files.size(confirmExisting);
        Path confirmSrc = Files.writeString(inDir.resolve("一次确认续跑样本.txt"),
                "书名：一次确认续跑样本\n作者：续跑作者\n\n第一章 正文\n这是待整理并通过一次确认覆盖的新正文。", StandardCharsets.UTF_8);

        var askCreated = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "custom", "analysis.ai", false, "internetSupplement", false, "targetConflictPolicy", "ASK"),
                Map.of(), List.of(confirmSrc.toRealPath().toString()), null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, libRoot.toRealPath().toString()),
                "COPY", List.of(), null));
        var askJob = jobRepository.findById(askCreated.id()).orElseThrow();
        var askReq = new LinkedHashMap<String, Object>(askJob.getBookRequest());
        askReq.put("requiredFields", List.of());
        askReq.put("sources", List.of("douban"));
        askReq.put("overrides", Map.of());
        askJob.setBookRequest(askReq);
        jobRepository.saveAndFlush(askJob);

        var askRun = jobService.startRun(askCreated.id());
        jobService.executeRun(askRun.getId());
        PipelineTask waitingTask = taskRepository.findByRunIdOrderByCreatedAtAsc(askRun.getId()).get(0);
        assertThat(waitingTask.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(lookupCalls.get()).isEqualTo(1);

        // 通过真实任务详情接口核对：明确展示 TARGET_CONFLICT 双方差异信息与输入指纹
        var detailResp1 = http.getForEntity("/api/pipeline/tasks/" + waitingTask.getId(), Map.class);
        assertThat(detailResp1.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> outcome1 = (Map<String, Object>) detailResp1.getBody().get("organizationOutcome");
        assertThat(((Map<?, ?>) outcome1.get("waiting")).get("kind")).isEqualTo("TARGET_CONFLICT");
        Map<String, Object> review1 = (Map<String, Object>) outcome1.get("targetConflictReview");
        assertThat(((Number) review1.get("existingSize")).longValue()).isEqualTo(initialExistingSize);
        assertThat(((Number) review1.get("incomingSize")).longValue()).isEqualTo(Files.size(confirmSrc));
        assertThat(review1.get("contentMatches")).isEqualTo(Boolean.FALSE);
        assertThat(review1.get("decision")).isEqualTo("PENDING");
        String inputHash = String.valueOf(review1.get("inputHash"));

        // 2a) 确认期间目标发生变化 → 提交后系统复核发现目标变了，绝不覆盖新目标，而是重新回到待确认并刷新目标大小
        String changedTargetText = "确认期间被他人换掉的更长目标文件-必须保护";
        Files.writeString(confirmExisting, changedTargetText, StandardCharsets.UTF_8);
        long changedExistingSize = Files.size(confirmExisting);
        assertThat(changedExistingSize).isNotEqualTo(initialExistingSize);

        var firstDecide = http.postForEntity("/api/pipeline/tasks/" + waitingTask.getId() + "/target-conflict",
                Map.of("inputHash", inputHash, "choice", "OVERWRITE"), Map.class);
        assertThat(firstDecide.getStatusCode().is2xxSuccessful()).isTrue();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var reloaded = taskRepository.findById(waitingTask.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isEqualTo("PENDING_ARBITRATION");
            Map<String, Object> rev = (Map<String, Object>) reloaded.getOrganizationOutcome().get("targetConflictReview");
            assertThat(((Number) rev.get("existingSize")).longValue()).isEqualTo(changedExistingSize);
            assertThat(rev.get("decision")).isEqualTo("PENDING");
        });
        assertThat(Files.readString(confirmExisting)).isEqualTo(changedTargetText); // 新出现的目标未被盲目覆盖
        assertThat(lookupCalls.get()).isEqualTo(1); // 不重复查询元数据来源

        // 2b) 针对最新目标快照一次确认 OVERWRITE → 同一任务直接续跑完成，复用已查元数据和正文，落盘并写回伴生
        var secondDecide = http.postForEntity("/api/pipeline/tasks/" + waitingTask.getId() + "/target-conflict",
                Map.of("inputHash", inputHash, "choice", "OVERWRITE"), Map.class);
        assertThat(secondDecide.getStatusCode().is2xxSuccessful()).isTrue();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var reloaded = taskRepository.findById(waitingTask.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isIn("SUCCESS", "WARN");
        });
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(askRun.getId())).hasSize(1); // 原任务接续，零重复任务
        assertThat(lookupCalls.get()).isEqualTo(1); // 复用已完成元数据，未重查
        assertThat(Files.readString(confirmExisting)).contains("这是待整理并通过一次确认覆盖的新正文");
        assertThat(Files.exists(confirmTargetDir.resolve("work.json"))).isTrue();
        UUID confirmAssetId = taskRepository.findById(waitingTask.getId()).orElseThrow().getAssetId();

        // ── 路径 3：真实故障（旧原件目录无权限 → 任务详情接口准确暴露失败环节、具体原因与已完成步骤 → 修复后一次重试复用成品完成清理） ──
        var noAccessPerms = java.nio.file.attribute.PosixFilePermissions.fromString("---------");
        var writablePerms = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(confirmTargetDir, noAccessPerms);
        try {
            UUID faultJob = createLatestOrganizerJob(inDir, lib2Root, "COPY", List.of(confirmSrc.toRealPath().toString()), "LATEST");
            var faultRun = jobService.startRun(faultJob);
            jobService.executeRun(faultRun.getId());
            PipelineTask faultTask = taskRepository.findByRunIdOrderByCreatedAtAsc(faultRun.getId()).get(0);
            assertThat(faultTask.getStatus()).isEqualTo("FAILED");

            // 核对真实任务详情接口返回：明确区分已完成步骤（原件/索引/资料均 COMPLETED）与真实失败环节（oldOriginalCleanup=FAILED + 具体原因）
            var faultResp = http.getForEntity("/api/pipeline/tasks/" + faultTask.getId(), Map.class);
            assertThat(faultResp.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> faultOutcome = (Map<String, Object>) faultResp.getBody().get("organizationOutcome");
            Map<String, Object> faultStages = (Map<String, Object>) faultOutcome.get("archiveStages");
            assertThat(((Map<?, ?>) faultStages.get("originalTransfer")).get("status")).isEqualTo("COMPLETED");
            assertThat(((Map<?, ?>) faultStages.get("localIndex")).get("status")).isEqualTo("COMPLETED");
            assertThat(((Map<?, ?>) faultStages.get("workMetadata")).get("status")).isEqualTo("COMPLETED");
            Map<?, ?> cleanupFail = (Map<?, ?>) faultStages.get("oldOriginalCleanup");
            assertThat(cleanupFail.get("status")).isEqualTo("FAILED");
            assertThat(cleanupFail.get("errorStage")).isEqualTo("CLEANUP");
            assertThat(cleanupFail.get("errorStageLabel")).isEqualTo("清理旧原件");
            assertThat(String.valueOf(cleanupFail.get("error"))).contains("不可访问");

            Path lib2Archived = lib2Root.resolve("一次确认续跑样本").resolve("一次确认续跑样本.txt").toRealPath();
            var lib2MtimeBeforeRetry = Files.getLastModifiedTime(lib2Archived);

            // 恢复目录权限并经真实重试接口恢复：复用已核验成品与索引/资料，零重传，仅补清旧原件
            Files.setPosixFilePermissions(confirmTargetDir, writablePerms);
            var retryResp = http.postForEntity("/api/pipeline/tasks/" + faultTask.getId() + "/retry", Map.of(), Map.class);
            assertThat(retryResp.getStatusCode().is2xxSuccessful()).isTrue();

            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                var reloaded = taskRepository.findById(faultTask.getId()).orElseThrow();
                assertThat(reloaded.getStatus()).isIn("SUCCESS", "WARN");
            });
            assertThat(Files.getLastModifiedTime(lib2Archived)).isEqualTo(lib2MtimeBeforeRetry); // 零重传
            assertThat(Files.exists(confirmExisting)).isFalse(); // 旧原件已清理
            assertThat(originalSourceFilesOf(confirmAssetId)).hasSize(1);
            assertThat(originalSourceFilesOf(confirmAssetId).get(0).getRemotePath()).isEqualTo(lib2Archived.toString());
            assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib2.getId())).hasSize(1);
        } finally {
            if (Files.exists(confirmTargetDir)) {
                Files.setPosixFilePermissions(confirmTargetDir, writablePerms);
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void latest_keepOldAndFinish_preservesSwappedOldFileMarksWarnAndStaysTaskScoped() throws Exception {
        Path inDir = Files.createDirectories(mediaDir.toRealPath().resolve("a01-keepold-in"));
        Path lib1Root = Files.createDirectories(mediaDir.toRealPath().resolve("a01-keepold-lib1"));
        Path lib1Meta = Files.createDirectories(mediaDir.toRealPath().resolve("a01-keepold-meta1"));
        Path lib2Root = Files.createDirectories(mediaDir.toRealPath().resolve("a01-keepold-lib2"));
        Path lib2Meta = Files.createDirectories(mediaDir.toRealPath().resolve("a01-keepold-meta2"));

        registerFormalLibrary("A01保留旧件库一", 31, lib1Root, lib1Meta);
        MediaLibrary lib2 = registerFormalLibrary("A01保留旧件库二", 32, lib2Root, lib2Meta);

        // 1) 书A先归档到库一，随后旧路径被同大小新内容替换，再以 MOVE + LATEST 整理到库二
        String origBody = "书名：旧件保留验收样本\n作者：验收作者\n\n第一章 正文\n这是原始正文内容-AAA111。";
        Path srcA1 = inDir.resolve("旧件保留验收样本.txt");
        Files.writeString(srcA1, origBody, StandardCharsets.UTF_8);

        UUID jobA1 = createLatestOrganizerJob(inDir, lib1Root, "COPY", List.of(srcA1.toRealPath().toString()), "LATEST");
        var runA1 = jobService.startRun(jobA1);
        jobService.executeRun(runA1.getId());
        PipelineTask taskA1 = taskRepository.findByRunIdOrderByCreatedAtAsc(runA1.getId()).get(0);
        assertThat(taskA1.getStatus()).isIn("SUCCESS", "WARN");
        UUID assetA = taskA1.getAssetId();

        Path oldInLib1 = lib1Root.resolve("旧件保留验收样本").resolve("旧件保留验收样本.txt").toRealPath();
        byte[] origBytes = Files.readAllBytes(oldInLib1);
        byte[] swappedSameSize = new String(origBytes, StandardCharsets.UTF_8)
                .replace("AAA111", "BBB222").getBytes(StandardCharsets.UTF_8);
        assertThat(swappedSameSize.length).isEqualTo(origBytes.length);
        Files.write(oldInLib1, swappedSameSize);

        // 准备 MOVE 新来源（与原书内容一致，确保复用同一作品并触发 LATEST 跨目录旧原件清理）
        Path srcA2 = inDir.resolve("旧件保留验收样本-新来源.txt");
        Files.write(srcA2, origBytes);
        UUID jobA2 = createLatestOrganizerJob(inDir, lib2Root, "MOVE", List.of(srcA2.toRealPath().toString()), "LATEST");
        var runA2 = jobService.startRun(jobA2);
        jobService.executeRun(runA2.getId());
        PipelineTask taskA2 = taskRepository.findByRunIdOrderByCreatedAtAsc(runA2.getId()).get(0);
        assertThat(taskA2.getStatus()).isEqualTo("FAILED");
        assertThat(Files.exists(srcA2)).isTrue(); // MOVE 来源在旧原件清理完成前保留

        // 核对任务详情暴露了旧件位置、具体原因，且 keepOldAvailable=true
        var detailBefore = http.getForEntity("/api/pipeline/tasks/" + taskA2.getId(), Map.class);
        assertThat(detailBefore.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> outcomeBefore = (Map<String, Object>) detailBefore.getBody().get("organizationOutcome");
        Map<String, Object> reviewBefore = (Map<String, Object>) outcomeBefore.get("oldOriginalCleanupReview");
        assertThat(reviewBefore).isNotNull();
        assertThat(reviewBefore.get("keepOldAvailable")).isEqualTo(Boolean.TRUE);
        assertThat(reviewBefore.get("decision")).isEqualTo("PENDING");
        List<Map<String, Object>> reviewItems = (List<Map<String, Object>>) reviewBefore.get("items");
        assertThat(reviewItems).hasSize(1);
        assertThat(reviewItems.get(0).get("remotePath")).isEqualTo(oldInLib1.toString());
        assertThat(String.valueOf(reviewItems.get(0).get("reason"))).contains("内容指纹与登记不一致");

        Path newInLib2 = lib2Root.resolve("旧件保留验收样本").resolve("旧件保留验收样本-新来源.txt").toRealPath();
        var lib2MtimeBefore = Files.getLastModifiedTime(newInLib2);

        // 2a) 首次「保留旧件并完成」遇到派发失败（503）：验证决定已持久化为 KEEP_OLD，且不重传、不丢旧件与登记
        oldOriginalCleanupReview.confirmKeepOld(taskA2.getId());
        var activatedBeforeReject = jobService.activateRunForRetry(taskA2.getId());
        runService.markRunFailed(activatedBeforeReject.getId(), "模拟派发线程池饱和");
        runService.failDispatchedTask(taskA2.getId(), "retry", "模拟派发线程池饱和");

        PipelineTask afterDispatchReject = taskRepository.findById(taskA2.getId()).orElseThrow();
        assertThat(afterDispatchReject.getStatus()).isEqualTo("FAILED");
        assertThat(afterDispatchReject.getOrganizationOutcome().get("dispatchFailed")).isEqualTo(Boolean.TRUE);
        Map<String, Object> savedReviewAfterReject = (Map<String, Object>) afterDispatchReject.getOrganizationOutcome().get("oldOriginalCleanupReview");
        assertThat(savedReviewAfterReject.get("decision")).isEqualTo("KEEP_OLD");
        assertThat(Files.exists(srcA2)).isTrue();
        assertThat(Files.readAllBytes(oldInLib1)).isEqualTo(swappedSameSize);

        // 2b) 用户点击「继续完成」（沿用已保存 KEEP_OLD 决定，无需重新确认）→ 原任务收敛为 WARN「已完成，有提醒」，零重传，旧件与登记完整保留
        var keepResp = http.postForEntity(
                "/api/pipeline/tasks/" + taskA2.getId() + "/old-original-cleanup/keep-and-finish",
                Map.of(), Map.class);
        assertThat(keepResp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(keepResp.getBody().get("decision")).isEqualTo("KEEP_OLD");

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var reloaded = taskRepository.findById(taskA2.getId()).orElseThrow();
            assertThat(reloaded.getStatus()).isEqualTo("WARN");
        });
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runA2.getId())).hasSize(1); // 仍由原任务完成，零新建重复任务
        PipelineTask doneA2 = taskRepository.findById(taskA2.getId()).orElseThrow();
        Map<String, Object> doneStages = (Map<String, Object>) doneA2.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) doneStages.get("oldOriginalCleanup")).get("status")).isEqualTo("KEPT_OLD");
        assertThat(((Map<?, ?>) doneStages.get("sourceCleanup")).get("status")).isEqualTo("COMPLETED");
        assertThat(Files.getLastModifiedTime(newInLib2)).isEqualTo(lib2MtimeBefore); // 零重传
        assertThat(Files.exists(srcA2)).isFalse(); // MOVE 源已安全收口
        assertThat(Files.readAllBytes(oldInLib1)).isEqualTo(swappedSameSize); // 旧路径换包后的文件完好保留
        assertThat(originalSourceFilesOf(assetA)).hasSize(2); // 旧件与新件登记均保留
        assertThat(groupRepository.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib2.getId())).hasSize(1);

        // 3) 仅适用于本次任务：随后正常可安全删旧的 LATEST 任务仍自动删除旧原件
        Path srcB = inDir.resolve("正常自动删旧样本.txt");
        Files.writeString(srcB, "书名：正常自动删旧样本\n作者：自动作者\n\n第一章 正文\n验证仅单任务生效。", StandardCharsets.UTF_8);
        UUID jobB1 = createLatestOrganizerJob(inDir, lib1Root, "COPY", List.of(srcB.toRealPath().toString()), "LATEST");
        var runB1 = jobService.startRun(jobB1);
        jobService.executeRun(runB1.getId());
        PipelineTask taskB1 = taskRepository.findByRunIdOrderByCreatedAtAsc(runB1.getId()).get(0);
        Path oldBInLib1 = lib1Root.resolve("正常自动删旧样本").resolve("正常自动删旧样本.txt").toRealPath();
        assertThat(Files.exists(oldBInLib1)).isTrue();

        UUID jobB2 = createLatestOrganizerJob(inDir, lib2Root, "COPY", List.of(srcB.toRealPath().toString()), "LATEST");
        var runB2 = jobService.startRun(jobB2);
        jobService.executeRun(runB2.getId());
        PipelineTask taskB2 = taskRepository.findByRunIdOrderByCreatedAtAsc(runB2.getId()).get(0);
        assertThat(taskB2.getStatus()).isIn("SUCCESS", "WARN");
        assertThat(Files.exists(oldBInLib1)).isFalse();
        assertThat(originalSourceFilesOf(taskB1.getAssetId())).hasSize(1);

        // 4) 临时权限故障不开放「保留旧件并完成」（返回 409），应走重试清理
        Path srcC = inDir.resolve("权限故障仅重试样本.txt");
        Files.writeString(srcC, "书名：权限故障仅重试样本\n作者：权限作者\n\n第一章 正文\n验证临时故障不可直接跳过。", StandardCharsets.UTF_8);
        UUID jobC1 = createLatestOrganizerJob(inDir, lib1Root, "COPY", List.of(srcC.toRealPath().toString()), "LATEST");
        var runC1 = jobService.startRun(jobC1);
        jobService.executeRun(runC1.getId());
        Path oldCdir = lib1Root.resolve("权限故障仅重试样本").toRealPath();
        var noAccessPerms = java.nio.file.attribute.PosixFilePermissions.fromString("---------");
        var writablePerms = java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(oldCdir, noAccessPerms);
        try {
            UUID jobC2 = createLatestOrganizerJob(inDir, lib2Root, "COPY", List.of(srcC.toRealPath().toString()), "LATEST");
            var runC2 = jobService.startRun(jobC2);
            jobService.executeRun(runC2.getId());
            PipelineTask taskC2 = taskRepository.findByRunIdOrderByCreatedAtAsc(runC2.getId()).get(0);
            assertThat(taskC2.getStatus()).isEqualTo("FAILED");
            Map<String, Object> revC = (Map<String, Object>) taskC2.getOrganizationOutcome().get("oldOriginalCleanupReview");
            assertThat(revC.get("keepOldAvailable")).isEqualTo(Boolean.FALSE);

            var rejectKeep = http.postForEntity(
                    "/api/pipeline/tasks/" + taskC2.getId() + "/old-original-cleanup/keep-and-finish",
                    Map.of(), Map.class);
            assertThat(rejectKeep.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            if (Files.exists(oldCdir)) Files.setPosixFilePermissions(oldCdir, writablePerms);
        }
    }

    private MediaLibrary registerFormalLibrary(String name, int order, Path root, Path metaRoot) throws Exception {
        MediaLibrary lib = libraryRepository.save(MediaLibrary.builder()
                .name(name).allowedMediaTypes(List.of("BOOK")).displayOrder(order)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localNodeId).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        libraryDirectoryRepository.save(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNodeId)
                .rootPath(root.toRealPath().toString()).role("MEDIA_FORMAL").displayName(name + "目录").build());
        return lib;
    }

    private UUID createLatestOrganizerJob(Path inDir, Path outDir, String sourceAction,
                                          List<String> files, String conflictPolicy) throws Exception {
        var created = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, inDir.toRealPath().toString()),
                Map.of("policyMode", "custom", "analysis.ai", false, "internetSupplement", false,
                        "targetConflictPolicy", conflictPolicy),
                Map.of(), files, null, null, null,
                new ProductJobRequest.StoragePath(localNodeId, outDir.toRealPath().toString()),
                sourceAction, List.of(), null));
        var job = jobRepository.findById(created.id()).orElseThrow();
        var req = new LinkedHashMap<String, Object>(job.getBookRequest());
        req.put("requiredFields", List.of());
        req.put("sources", List.of());
        req.put("overrides", Map.of());
        job.setBookRequest(req);
        jobRepository.saveAndFlush(job);
        return created.id();
    }

    private List<AssetFile> originalSourceFilesOf(UUID assetId) {
        return assetFileRepository.findByAssetId(assetId).stream()
                .filter(f -> "VALID".equals(f.getPublicationState())
                        && f.getMediaDetails() != null
                        && AssetRole.ORIGINAL_SOURCE.name().equals(f.getMediaDetails().get("assetRole")))
                .toList();
    }

    @FunctionalInterface
    private interface LookupFn { BookMetadataPlugin.Result run(BookMetadataPlugin.Input input); }

    private static BookMetadataPlugin controlledMetadataPlugin(String id, String name, LookupFn fn) {
        return new BookMetadataPlugin() {
            @Override public String sourceId() { return id; }
            @Override public Declaration declaration() {
                return new Declaration("Fixture-" + id, name, false,
                        new PluginConfigurationSpec(List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.sourcePriority()), Set.of()),
                        Set.of());
            }
            @Override public Result lookup(Input input) { return fn.run(input); }
        };
    }

    @FunctionalInterface
    private interface SearchFn { List<ScraperSearchResult> run(ScraperSearchRequest req); }

    private static ScraperSearchProvider controlledSearchProvider(String id, String label, SearchFn fn) {
        return new ScraperSearchProvider() {
            @Override public String getSource() { return id; }
            @Override public String getLabel() { return label; }
            @Override public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }
            @Override public List<SearchFieldDef> getSearchFields() { return List.of(); }
            @Override public List<ScraperSearchResult> search(ScraperSearchRequest request) { return fn.run(request); }
        };
    }
}
