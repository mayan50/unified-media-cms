package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.CollectionFile;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 入口纠偏执行包 B.2：统一查询的“库范围”一致过滤。
 * 验证 /api/assets/query 与 facets 的 library 参数在 SQL 内一致过滤分页（不允许前端取页后过滤冒充），
 * 且未归属任何库的旧流程内容只在“全部库”可见；同作品不同库保留独立归属，不合并。
 * 定向集成测试（真实 PostgreSQL，独立随机库），与前端 GET 夹具回归分别标明。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class LibraryScopeQueryIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "library_scope_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT;
    static final Path PLUGINS;
    static {
        try {
            ROOT = Files.createTempDirectory("library-scope-it-");
            PLUGINS = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) { s.execute("CREATE DATABASE " + DB); }
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryScopeQueryIntegrationTest::drop));
        } catch (Exception e) { throw new IllegalStateException("无法创建隔离测试环境", e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("cms.plugin.dir", () -> PLUGINS.toString());
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("server.address", () -> "127.0.0.1");
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER); r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.content.root", () -> ROOT.resolve("managed").toString());
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
    }
    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) { s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }
        catch (Exception ignored) { }
    }
    @org.junit.jupiter.api.AfterAll
    static void cleanup() throws Exception {
        drop();
        try (var paths = Files.walk(ROOT)) { for (var p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
    }

    @Autowired LibraryQueryService queries;
    @Autowired AssetRepository assets;
    @Autowired MediaLibraryRepository libraries;
    @Autowired CollectionGroupRepository groups;
    @Autowired AssetFileRepository files;
    @Autowired CollectionFileRepository collectionFiles;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired PipelineJobRepository pipelineJobs;
    @Autowired PipelineRunRepository pipelineRuns;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Autowired MockMvc mvc;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;

    @Test @Transactional
    void libraryDetailsAndReorderUseCurrentCountsAndActiveScanSnapshots() throws Exception {
        var scanning = libraries.saveAndFlush(MediaLibrary.builder().name("扫描中的库")
                .metadataRetention("LONG_TERM").localMetadataRoot(ROOT.resolve("scanning").toString()).build());
        var finished = libraries.saveAndFlush(MediaLibrary.builder().name("扫描完成的库")
                .metadataRetention("LONG_TERM").localMetadataRoot(ROOT.resolve("finished").toString()).build());
        var asset = assets.saveAndFlush(Asset.builder().title("扫描库既有作品").mediaType("BOOK").build());
        groups.saveAndFlush(CollectionGroup.builder().libraryId(scanning.getId()).assetId(asset.getId())
                .title(asset.getTitle()).workKey("work-scan-summary").groupKey("group-scan-summary")
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE").build());

        var actualScan = Map.<String, Object>of("libraryId", scanning.getId().toString(), "operation", "SCAN_LIBRARY");
        var job = pipelineJobs.saveAndFlush(PipelineJob.builder().name("扫描请求")
                .jobConfigs(Map.of()).libraryScanRequest(actualScan).build());
        var run = pipelineRuns.saveAndFlush(PipelineRun.builder().jobId(job.getId())
                .status(PipelineRunStatus.RUNNING).libraryScanRequestSnapshot(actualScan).build());
        var finishedScan = Map.<String, Object>of("libraryId", finished.getId().toString(), "operation", "SCAN_LIBRARY");
        var oldJob = pipelineJobs.saveAndFlush(PipelineJob.builder().name("旧扫描请求")
                .jobConfigs(finishedScan).libraryScanRequest(finishedScan).build());
        pipelineRuns.saveAndFlush(PipelineRun.builder().jobId(oldJob.getId())
                .status(PipelineRunStatus.SUCCESS).libraryScanRequestSnapshot(finishedScan).build());
        pipelineRuns.saveAndFlush(PipelineRun.builder().jobId(oldJob.getId())
                .status(PipelineRunStatus.RUNNING).jobConfigsSnapshot(finishedScan).build());

        mvc.perform(get("/api/libraries/" + scanning.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.library.workCount").value(1))
                .andExpect(jsonPath("$.library.activeScanRunId").value(run.getId().toString()));
        mvc.perform(get("/api/libraries/" + finished.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.library.activeScanJobId").doesNotExist());

        var order = new java.util.ArrayList<>(List.of(finished.getId(), scanning.getId()));
        for (var library : libraries.findAllByOrderByDisplayOrderAscIdAsc())
            if (!order.contains(library.getId())) order.add(library.getId());
        mvc.perform(post("/api/libraries/reorder").contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("order", order))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[1].id").value(scanning.getId().toString()))
                .andExpect(jsonPath("$[1].workCount").value(1))
                .andExpect(jsonPath("$[1].typeCounts.BOOK").value(1))
                .andExpect(jsonPath("$[1].activeScanJobId").value(job.getId().toString()))
                .andExpect(jsonPath("$[1].activeScanRunId").value(run.getId().toString()));
    }

    @Test @Transactional
    void libraryScopeFiltersSearchAndFacetsInsideSqlAndKeepsUnscopedContentVisibleOnlyEverywhere() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var libraryA = libraries.saveAndFlush(MediaLibrary.builder().name("范围库A" + marker)
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(ROOT.resolve("meta-a").toString()).build());
        var libraryB = libraries.saveAndFlush(MediaLibrary.builder().name("范围库B" + marker)
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(ROOT.resolve("meta-b").toString()).build());
        // 同名作品分别登记到 A/B 库：两个独立资产、两个独立版本组，归属保留不合并
        var inA = assets.saveAndFlush(Asset.builder().title("同名作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var inB = assets.saveAndFlush(Asset.builder().title("同名作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var loose = assets.saveAndFlush(Asset.builder().title("旧流程散件" + marker).mediaType("BOOK").titleProvisional(false).build());
        groups.saveAndFlush(CollectionGroup.builder().libraryId(libraryA.getId()).assetId(inA.getId())
                .title("同名作品" + marker).workKey("work-a-" + marker).groupKey("g-a-" + marker)
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE").build());
        groups.saveAndFlush(CollectionGroup.builder().libraryId(libraryB.getId()).assetId(inB.getId())
                .title("同名作品" + marker).workKey("work-b-" + marker).groupKey("g-b-" + marker)
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE").build());

        var q = new LibraryQueryService.Query("同名作品" + marker, List.of(), List.of(), null, "BOOK",
                null, null, "title", "asc", 0, 30, null);
        var everywhere = queries.search(q);
        assertThat(everywhere.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId)
                .containsExactlyInAnyOrder(inA.getId(), inB.getId());

        var scopedA = queries.search(new LibraryQueryService.Query("同名作品" + marker, List.of(), List.of(), null, "BOOK",
                null, null, "title", "asc", 0, 30, null, libraryA.getId()));
        assertThat(scopedA.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).containsExactly(inA.getId());
        assertThat(scopedA.total()).isEqualTo(1);
        var scopedB = queries.search(new LibraryQueryService.Query("同名作品" + marker, List.of(), List.of(), null, "BOOK",
                null, null, "title", "asc", 0, 30, null, libraryB.getId()));
        assertThat(scopedB.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).containsExactly(inB.getId());

        // 无筛选全量：库范围只含本库登记内容；未归属库的旧流程内容只在“全部库”可见
        var allNoFilter = queries.search(new LibraryQueryService.Query("", List.of(), List.of(), null, null,
                null, null, "recent", "desc", 0, 50, null));
        assertThat(allNoFilter.total()).isEqualTo(3);
        var aNoFilter = queries.search(new LibraryQueryService.Query("", List.of(), List.of(), null, null,
                null, null, "recent", "desc", 0, 50, null, libraryA.getId()));
        assertThat(aNoFilter.total()).isEqualTo(1);
        assertThat(aNoFilter.items().get(0).getId()).isEqualTo(inA.getId());

        // facets 与 search 同口径：库范围内切面按范围收敛
        var facetsEverywhere = queries.facets(null, null);
        var facetsA = queries.facets(null, libraryA.getId());
        assertThat(facetsA.categories()).isSubsetOf(facetsEverywhere.categories());

        // 空范围库不冒充结果
        var emptyLibrary = libraries.saveAndFlush(MediaLibrary.builder().name("空库" + marker)
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(ROOT.resolve("meta-c").toString()).build());
        var emptyScoped = queries.search(new LibraryQueryService.Query("", List.of(), List.of(), null, null,
                null, null, "recent", "desc", 0, 50, null, emptyLibrary.getId()));
        assertThat(emptyScoped.total()).isZero();
        assertThat(emptyScoped.items()).isEmpty();
    }

    @Test @Transactional
    void missingMetadataAndFormatsFollowDisplayedValuesAndRegisteredLibraryFiles() throws Exception {
        var libraryA = libraries.saveAndFlush(MediaLibrary.builder().name("资料待补库").allowedMediaTypes(List.of("BOOK"))
                .metadataRetention("LONG_TERM").localMetadataRoot(ROOT.resolve("quality-a").toString()).build());
        var libraryB = libraries.saveAndFlush(MediaLibrary.builder().name("异格式库").allowedMediaTypes(List.of("BOOK"))
                .metadataRetention("LONG_TERM").localMetadataRoot(ROOT.resolve("quality-b").toString()).build());
        var incomplete = assets.saveAndFlush(Asset.builder().title("样本乙").mediaType("BOOK")
                .summary("已明确清除的旧简介").titleProvisional(false).build());
        var complete = assets.saveAndFlush(Asset.builder().title("样本甲").mediaType("BOOK")
                .coverUrl("https://example.test/cover.png").titleProvisional(false).build());
        var incompleteA = groups.saveAndFlush(CollectionGroup.builder().libraryId(libraryA.getId()).assetId(incomplete.getId())
                .title(incomplete.getTitle()).workKey("quality-incomplete").groupKey("quality-a").organizationMode("SINGLE")
                .syncState("SYNCED").status("ACTIVE").adoptedMetadata(Map.of("summary", List.of())).build());
        var incompleteB = groups.saveAndFlush(CollectionGroup.builder().libraryId(libraryB.getId()).assetId(incomplete.getId())
                .title(incomplete.getTitle()).workKey("quality-incomplete").groupKey("quality-b").organizationMode("SINGLE")
                .syncState("SYNCED").status("ACTIVE").adoptedMetadata(Map.of("summary", "其他组的简介")).build());
        var completeA = groups.saveAndFlush(CollectionGroup.builder().libraryId(libraryA.getId()).assetId(complete.getId())
                .title(complete.getTitle()).workKey("quality-complete").groupKey("quality-complete").organizationMode("SINGLE")
                .syncState("SYNCED").status("ACTIVE").adoptedMetadata(Map.of("tagline", "已采用的简介", "author", List.of("作者"))).build());
        var storage = storageNodes.saveAndFlush(StorageNode.builder().name("筛选样本存储").providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).autoSwitchThreshold(0L).build());
        for (var entry : Map.of(incompleteA, "TXT", incompleteB, "EPUB", completeA, "TXT").entrySet()) {
            var group = entry.getKey();
            var format = entry.getValue();
            var file = files.saveAndFlush(AssetFile.builder().assetId(group.getAssetId()).storageNodeId(storage.getId())
                    .fileName(group.getGroupKey()+"."+format.toLowerCase(java.util.Locale.ROOT))
                    .remotePath(ROOT.resolve(group.getGroupKey()).toString()).mediaCategory("BOOK").mediaFormat(format)
                    .mimeType("application/octet-stream").build());
            collectionFiles.saveAndFlush(CollectionFile.builder().groupId(group.getId()).assetFileId(file.getId())
                    .fileRole("FORMAL_MEDIA").contentSha256("0".repeat(64)).build());
        }

        mvc.perform(get("/api/assets/facets").param("library",libraryA.getId().toString()).param("type","BOOK"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.formats.length()").value(1))
                .andExpect(jsonPath("$.formats[0]").value("TXT"));
        mvc.perform(get("/api/assets/query").param("library",libraryA.getId().toString()).param("format","EPUB"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/assets/query").param("library",libraryA.getId().toString()).param("format","txt")
                        .param("missing","author","cover","summary").param("size","1").param("sort","title"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(incomplete.getId().toString()));
        mvc.perform(get("/api/assets/query").param("library",libraryA.getId().toString()).param("missing","summary"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }
}
