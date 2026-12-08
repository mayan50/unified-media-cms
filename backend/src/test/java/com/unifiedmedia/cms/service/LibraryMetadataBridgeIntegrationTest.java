package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.AssetCreator;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.Creator;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetCreatorRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.CreatorRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EU-1（docs/reviews/LIBRARY-ENTRY-UNIFIED-REVIEW-20261111）：收藏组已采用资料进入统一作品读模型。
 * 验证真实链路：组内采用／人工修改 → 统一摘要（V90 读模型）、作者检索、分类标签筛选和详情补接；
 * 同一作品多组资料有差异时按字段取最早持有该字段的已采用组值、不把最后一组回写成共同事实；
 * 字段清除不清回旧值、人工锁阻止自动覆盖、跨库隔离不传播。
 * 定向集成测试（真实 PostgreSQL，独立随机库），与前端 GET 夹具回归分别标明。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class LibraryMetadataBridgeIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "library_bridge_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT;
    static final Path PLUGINS;
    static {
        try {
            ROOT = Files.createTempDirectory("library-bridge-it-");
            PLUGINS = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) { s.execute("CREATE DATABASE " + DB); }
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryMetadataBridgeIntegrationTest::drop));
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
    @Autowired AssetService assetService;
    @Autowired AssetRepository assets;
    @Autowired AssetContentVersionRepository versions;
    @Autowired MediaLibraryRepository libraries;
    @Autowired CollectionGroupRepository groups;
    @Autowired CollectionMetadataService metadata;
    @Autowired CreatorRepository creators;
    @Autowired AssetCreatorRepository assetCreators;
    @Autowired BookWorkMetadataRepository workMetadata;
    @Autowired com.unifiedmedia.cms.repository.AssetFileRepository assetFiles;
    @Autowired com.unifiedmedia.cms.repository.StorageNodeRepository storageNodes;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManager entityManager;
    @Autowired org.springframework.test.web.servlet.MockMvc mockMvc;

    /** 组资料经服务层写库后，原生视图查询前先刷新/清空持久化上下文（JdbcTemplate 不感知 JPA 缓存）。 */
    private void flushForNativeReads() {
        entityManager.flush();
        entityManager.clear();
    }

    private static String text(Object v) { return v == null ? "" : String.valueOf(v); }

    private MediaLibrary library(String name) {
        return libraries.saveAndFlush(MediaLibrary.builder().name(name)
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(ROOT.resolve("meta-" + UUID.randomUUID()).toString()).build());
    }

    private CollectionGroup group(MediaLibrary library, Asset asset, String marker, Map<String, Object> adopted) {
        CollectionGroup g = groups.saveAndFlush(CollectionGroup.builder()
                .libraryId(library.getId()).assetId(asset.getId())
                .title(asset.getTitle()).workKey("wk-" + marker + "-" + UUID.randomUUID().toString().substring(0, 8))
                .groupKey("gk-" + marker + "-" + UUID.randomUUID().toString().substring(0, 8))
                .organizationMode("SINGLE").syncState("SYNCED").status("ACTIVE")
                .adoptedMetadata(new LinkedHashMap<>(adopted)).build());
        try { Thread.sleep(15); } catch (InterruptedException ignored) { } // 创始组判定依赖 created_at 先后
        return g;
    }

    private static LibraryQueryService.Query query(String q, String author, UUID library) {
        return new LibraryQueryService.Query(q, List.of(), List.of(), author, "BOOK",
                null, null, "title", "asc", 0, 30, null, library);
    }

    @Test @Transactional
    void groupAdoptedMetadataBridgesIntoUnifiedSummarySearchFacetsAndDetail() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var libraryA = library("资料桥库A" + marker);
        var libraryB = library("资料桥库B" + marker);
        var asset = assets.saveAndFlush(Asset.builder().title("星海游侠" + marker).mediaType("BOOK").titleProvisional(false).build());
        var adopted = new LinkedHashMap<String, Object>();
        adopted.put("title", "星海游侠（修订版）" + marker);
        adopted.put("summary", "组简介文本" + marker);
        adopted.put("author", "受控模拟作者甲");
        adopted.put("publishYear", "2023");
        adopted.put("tags", List.of("科幻", "太空歌剧"));
        adopted.put("coverRelativePath", "covers/bridge-" + marker + ".jpg");
        var g = group(libraryA, asset, marker, adopted);

        // 统一摘要：采用标题/作者/标签/出版年/封面进入读模型（不再只是裸 Asset + 库过滤）
        var summary = queries.find(asset.getId()).orElseThrow();
        assertThat(summary.getTitle()).isEqualTo("星海游侠（修订版）" + marker);
        assertThat(summary.getAuthorNames()).containsExactly("受控模拟作者甲");
        assertThat(summary.getTagNames()).containsExactlyInAnyOrder("科幻", "太空歌剧");
        assertThat(summary.getPublishYear()).isEqualTo(2023);
        assertThat(summary.getCoverProxyUrl()).isEqualTo("/api/collections/" + g.getId() + "/cover");
        assertThat(summary.getCoverUrl()).isEqualTo("/api/collections/" + g.getId() + "/cover");

        // 作者检索：全库与库范围命中同一资料依据（列表检索与显示同源，不靠前端补作者）
        assertThat(queries.search(query("", "受控模拟作者甲", libraryA.getId())).items())
                .extracting(AssetSummaryDTO::getId).containsExactly(asset.getId());
        assertThat(queries.search(query("", "受控模拟作者甲", null)).items())
                .extracting(AssetSummaryDTO::getId).contains(asset.getId());
        // 跨库隔离：作者与库范围不一致时不冒充命中
        assertThat(queries.search(query("", "受控模拟作者甲", libraryB.getId())).total()).isZero();
        // 关键词检索命中作者（包含路径）；不相关词不误伤
        assertThat(queries.search(query("完全无关词" + marker, null, null)).total()).isZero();
        assertThat(queries.search(query("模拟作者甲", null, null)).items())
                .extracting(AssetSummaryDTO::getId).contains(asset.getId());
        // facets 与 search 同口径：库范围内标签切面来自采用资料
        var facets = queries.facets(null, libraryA.getId());
        assertThat(facets.tags()).contains("科幻");
        // 标签筛选命中
        var tagScoped = queries.search(new LibraryQueryService.Query("", List.of(), List.of("太空歌剧"), null, "BOOK",
                null, null, "title", "asc", 0, 30, null, libraryA.getId()));
        assertThat(tagScoped.items()).extracting(AssetSummaryDTO::getId).containsExactly(asset.getId());

        // 详情补接：展示投影与可编辑拥有者资料分离（ER-2）——creators/tags 保持拥有者原值
        // （该资产无工作级资料，为空），组采用资料只进入 display*/effective* 展示字段
        var detail = assetService.getAssetDetail(asset.getId());
        assertThat(detail.getEffectiveTitle()).isEqualTo("星海游侠（修订版）" + marker);
        assertThat(detail.getEffectiveSummary()).isEqualTo("组简介文本" + marker);
        assertThat(detail.getCreators()).isEmpty();
        assertThat(detail.getDisplayCreators()).anySatisfy(c -> {
            assertThat(c.getRole()).isEqualTo(CreatorRole.AUTHOR.name());
            assertThat(c.getName()).isEqualTo("受控模拟作者甲");
        });
        assertThat(detail.getTags()).isEmpty();
        assertThat(detail.getDisplayTags()).extracting(t -> t.getName()).containsExactlyInAnyOrder("科幻", "太空歌剧");
        assertThat(detail.getEffectivePublishYear()).isEqualTo(2023);
        assertThat(detail.getCoverProxyUrl()).isEqualTo("/api/collections/" + g.getId() + "/cover");
    }

    @Test @Transactional
    void manualEditClearLockMultiGroupDifferencesAndCrossLibraryIsolationStayPerGroup() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var libraryA = library("差异库A" + marker);
        var libraryB = library("差异库B" + marker);
        var asset = assets.saveAndFlush(Asset.builder().title("多组作品" + marker).mediaType("BOOK").titleProvisional(false).build());

        // 创始组先建（作者甲），第二组后建（作者乙）：代表组 = 创始组，不是最后写入者
        var founding = group(libraryA, asset, marker, Map.of("author", "受控模拟作者甲"));
        var second = group(libraryA, asset, marker, Map.of("author", "受控模拟作者乙"));
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).containsExactly("受控模拟作者甲");
        // 多组差异保留在各自组上，不被回写成共同事实
        assertThat(text(groups.findById(second.getId()).orElseThrow().getAdoptedMetadata().get("author"))).isEqualTo("受控模拟作者乙");

        // 人工修改代表组 → 统一摘要与详情即时反映（真实采用链路）
        metadata.manualAdopt(founding.getId(), Map.of("author", "人工甲改"), List.of());
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).containsExactly("人工甲改");
        assertThat(assetService.getAssetDetail(asset.getId()).getDisplayCreators())
                .anySatisfy(c -> {
                    assertThat(c.getRole()).isEqualTo(CreatorRole.AUTHOR.name());
                    assertThat(c.getName()).isEqualTo("人工甲改");
                });

        // 字段清除（ER-3）：人工清空创始组作者即为明确清除——不回落另一组的作者乙，也不回落
        // 旧资产兜底；统一行作者为空，列表与详情同口径
        var clearPatch = new LinkedHashMap<String, Object>();
        clearPatch.put("author", null);
        metadata.manualAdopt(founding.getId(), clearPatch, List.of());
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).isEmpty();
        assertThat(assetService.getAssetDetail(asset.getId()).getDisplayCreators())
                .noneSatisfy(c -> CreatorRole.AUTHOR.name().equals(c.getRole()));
        assertThat(text(groups.findById(founding.getId()).orElseThrow().getAdoptedMetadata().get("author"))).isNullOrEmpty();
        metadata.manualAdopt(founding.getId(), Map.of("author", "人工甲改2"), List.of());

        // 人工锁：锁内字段阻止自动采用覆盖，人工入口不受限
        metadata.lockFields(founding.getId(), List.of("author"), false);
        var result = metadata.automatedAdopt(founding.getId(), Map.of("author", "自动覆盖乙"),
                Map.of("source", "controlled-sim"));
        assertThat((List<Object>) result.get("lockedSkipped")).containsExactly("author");
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).containsExactly("人工甲改2");
        metadata.manualAdopt(founding.getId(), Map.of("author", "人工终值"), List.of());
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).containsExactly("人工终值");

        // 代表字段选择：按字段取最早持有该字段的已采用值（不取最后写入者，后来组不抢既有展示）
        var bare = assets.saveAndFlush(Asset.builder().title("空创始组作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(libraryA, bare, marker, Map.of());
        var curated = group(libraryA, bare, marker, Map.of("author", "首个采用作者"));
        group(libraryA, bare, marker, Map.of("author", "后来采用作者"));
        flushForNativeReads();
        assertThat(queries.find(bare.getId()).orElseThrow().getAuthorNames()).containsExactly("首个采用作者");
        // 组差异保留：各组自己的采用资料不被覆盖
        var curatedEntity = groups.findById(curated.getId()).orElseThrow();
        assertThat(text(curatedEntity.getAdoptedMetadata().get("author"))).isEqualTo("首个采用作者");

        // 部分采用（一组只有题名、另一组只有作者）：统一行按字段分别取最早有效值
        var partial = assets.saveAndFlush(Asset.builder().title("部分采用作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(libraryA, partial, marker, Map.of("title", "部分题名"));
        group(libraryA, partial, marker, Map.of("author", "部分作者"));
        flushForNativeReads();
        var partialSummary = queries.find(partial.getId()).orElseThrow();
        assertThat(partialSummary.getTitle()).isEqualTo("部分题名");
        assertThat(partialSummary.getAuthorNames()).containsExactly("部分作者");

        // 跨库隔离：另一库的资料与锁不互通，作者+库范围不冒充命中
        var assetB = assets.saveAndFlush(Asset.builder().title("异库作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(libraryB, assetB, marker, Map.of("author", "受控模拟作者丙"));
        assertThat(queries.search(query("", "人工终值", libraryB.getId())).total()).isZero();
        assertThat(queries.search(query("", "受控模拟作者丙", libraryA.getId())).total()).isZero();
        assertThat(groups.findById(founding.getId()).orElseThrow().getLockedFields()).contains("author");
        var other = assets.saveAndFlush(Asset.builder().title("无锁作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var noLock = group(libraryB, other, marker, Map.of("author", "受控模拟作者丙"));
        assertThat(groups.findById(noLock.getId()).orElseThrow().getLockedFields()).isEmpty();
    }

    @Test @Transactional
    void legacyAssetsWithoutGroupsKeepOldFlowFacts() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        // 旧流程资产（无组）：创作者与工作级资料仍是权威，组资料补接不影响其展示
        var legacy = assets.saveAndFlush(Asset.builder().title("旧流程散件" + marker).mediaType("BOOK").titleProvisional(false).build());
        var creator = creators.saveAndFlush(Creator.builder().name("旧流程作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(legacy.getId()).creatorId(creator.getId()).role(CreatorRole.AUTHOR).build());
        var workRow = new BookWorkMetadata();
        workRow.setAssetId(legacy.getId());
        workRow.setTitle("工作级标题" + marker);
        workRow.setAuthors(new java.util.ArrayList<>(List.of("工作级作者")));
        workMetadata.saveAndFlush(workRow);
        var summary = queries.find(legacy.getId()).orElseThrow();
        assertThat(summary.getTitle()).isEqualTo("工作级标题" + marker);
        assertThat(summary.getAuthorNames()).containsExactly("工作级作者");
        assertThat(summary.getCoverProxyUrl()).isNull();

        // 旧流程资产 + 组采用资料：代表组采用值优先生效（库内整理是该库对作品的最新有效整理）
        var scoped = library("旧流程库" + marker);
        var adopted = new LinkedHashMap<String, Object>();
        adopted.put("title", "组内定题" + marker);
        adopted.put("author", "组内作者" + marker);
        group(scoped, legacy, marker, adopted);
        flushForNativeReads();
        var bridged = queries.find(legacy.getId()).orElseThrow();
        assertThat(bridged.getTitle()).isEqualTo("组内定题" + marker);
        assertThat(bridged.getAuthorNames()).containsExactly("组内作者" + marker);
        // 清除组资料后回落到旧流程工作级资料（V81 语义保留）
        var groupId = groups.findByAssetId(legacy.getId()).get(0).getId();
        var attached = groups.findById(groupId).orElseThrow();
        attached.getAdoptedMetadata().clear();
        groups.saveAndFlush(attached);
        var fallback = queries.find(legacy.getId()).orElseThrow();
        assertThat(fallback.getTitle()).isEqualTo("工作级标题" + marker);
        assertThat(fallback.getAuthorNames()).containsExactly("工作级作者");
        // ER-3：键存在且值为 null＝明确清除——不复活旧流程工作级资料，只保留结构化事实
        attached.getAdoptedMetadata().put("author", null);
        attached.getAdoptedMetadata().put("title", null);
        groups.saveAndFlush(attached);
        var cleared = queries.find(legacy.getId()).orElseThrow();
        assertThat(cleared.getTitle()).isEqualTo("旧流程散件" + marker);
        assertThat(cleared.getAuthorNames()).isEmpty();
    }

    @Test @Transactional
    void explicitClearBeatsLegacyFallbackAndLaterGroupsWhileAuthorArraysStayListSemantics() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var libraryA = library("清除语义库A" + marker);
        var libraryB = library("数组口径库B" + marker);

        // 旧资产兜底（资产级创作者 + 工作级资料）；创始组显式清除作者/标签/出版年（title 未提供）
        var asset = assets.saveAndFlush(Asset.builder().title("清除语义作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var legacyCreator = creators.saveAndFlush(Creator.builder().name("工作级作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(asset.getId()).creatorId(legacyCreator.getId()).role(CreatorRole.AUTHOR).build());
        var workRow = new BookWorkMetadata();
        workRow.setAssetId(asset.getId());
        workRow.setTitle("工作级标题" + marker);
        workRow.setAuthors(new java.util.ArrayList<>(List.of("工作级作者" + marker)));
        workMetadata.saveAndFlush(workRow);
        var clearedAdoption = new LinkedHashMap<String, Object>();
        clearedAdoption.put("author", null);
        clearedAdoption.put("tags", List.of());
        clearedAdoption.put("publishYear", null);
        var founding = group(libraryA, asset, marker, clearedAdoption);
        flushForNativeReads();
        var summary = queries.find(asset.getId()).orElseThrow();
        // 键不存在（title）→ V81 链回落工作级标题；显式清除字段不复活工作级/资产级值
        assertThat(summary.getTitle()).isEqualTo("工作级标题" + marker);
        assertThat(summary.getAuthorNames()).isEmpty();
        assertThat(summary.getTagNames()).isEmpty();
        assertThat(summary.getPublishYear()).isNull();
        // 后来的组提供作者也不复活（清除封住后续组与旧值）
        group(libraryA, asset, marker, Map.of("author", "后来作者乙" + marker));
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getAuthorNames()).isEmpty();
        // 检索与列表同口径：作者清空后旧作者检索不再命中
        assertThat(queries.search(query("", "工作级作者" + marker, libraryA.getId())).total()).isZero();
        // 明确清除题名 → 资产结构题名（不是另一组资料，也不是工作级覆盖）
        var titlePatch = new LinkedHashMap<String, Object>();
        titlePatch.put("title", null);
        metadata.manualAdopt(founding.getId(), titlePatch, List.of());
        flushForNativeReads();
        assertThat(queries.find(asset.getId()).orElseThrow().getTitle()).isEqualTo("清除语义作品" + marker);

        // ER-4：作者数组完整保留多作者列表语义（列表、检索、详情同口径）；数值出版年同样有效
        var arrayAsset = assets.saveAndFlush(Asset.builder().title("数组作者作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(libraryB, arrayAsset, marker, Map.of("author", List.of("数组作者甲" + marker, "数组作者乙" + marker), "publishYear", 2024));
        flushForNativeReads();
        var arraySummary = queries.find(arrayAsset.getId()).orElseThrow();
        assertThat(arraySummary.getAuthorNames()).containsExactly("数组作者甲" + marker, "数组作者乙" + marker);
        assertThat(arraySummary.getPublishYear()).isEqualTo(2024);
        assertThat(queries.search(query("", "数组作者乙" + marker, libraryB.getId())).items())
                .extracting(AssetSummaryDTO::getId).containsExactly(arrayAsset.getId());
        var arrayDetail = assetService.getAssetDetail(arrayAsset.getId());
        assertThat(arrayDetail.getDisplayCreators())
                .filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName())
                .containsExactly("数组作者甲" + marker, "数组作者乙" + marker);
        assertThat(arrayDetail.getEffectivePublishYear()).isEqualTo(2024);
        // 不支持的 JSON 类型（数值作者）＝未提供：回落资产级创作者，不拼造假作者
        var scalarAsset = assets.saveAndFlush(Asset.builder().title("口径作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var fallbackCreator = creators.saveAndFlush(Creator.builder().name("兜底作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(scalarAsset.getId()).creatorId(fallbackCreator.getId()).role(CreatorRole.AUTHOR).build());
        group(libraryB, scalarAsset, marker, Map.of("author", 20250));
        flushForNativeReads();
        assertThat(queries.find(scalarAsset.getId()).orElseThrow().getAuthorNames()).containsExactly("兜底作者" + marker);
    }

    @Test @Transactional
    void explicitVersionEditStaysOnItsOwnMetadataAndGroupSupplementNeverLeaksIntoSave() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var libraryA = library("版本归属库A" + marker);
        var asset = assets.saveAndFlush(Asset.builder().title("版本归属作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        // 版本乙拥有者资料（单作品权威行）
        var ownerRow = new BookWorkMetadata();
        ownerRow.setAssetId(asset.getId());
        ownerRow.setTitle("版本乙题名" + marker);
        ownerRow.setAuthors(new java.util.ArrayList<>(List.of("版本作者乙" + marker)));
        ownerRow.setPublisher("原出版社");
        workMetadata.saveAndFlush(ownerRow);
        var version = new AssetContentVersion();
        version.setAssetId(asset.getId());
        version.setDocumentFileId(UUID.randomUUID());
        version.setContentHash("a".repeat(64));
        version.setRegistrationHash("b".repeat(64));
        version.setRegistrationIdentity(new LinkedHashMap<>(Map.of("source", "controlled-sim")));
        version.setLogicalName("b.txt");
        version.setSourceFormat("TXT");
        version.setCharsetName("UTF-8");
        version.setLineCount(1);
        version.setNonWhitespaceCharCount(16);
        version.setChapterCatalog(new com.unifiedmedia.cms.pipeline.payload.ChapterCatalog("a".repeat(64),
                List.of(new com.unifiedmedia.cms.pipeline.payload.ChapterInfo("第一章", 1, 0, "TXT")), false));
        version = versions.saveAndFlush(version);
        var managed = assets.findById(asset.getId()).orElseThrow();
        managed.setSelectedContentVersionId(version.getId());
        assets.saveAndFlush(managed);
        // 组A：采用资料故意与版本乙不同（ER-2 回归场景）
        var adopted = new LinkedHashMap<String, Object>();
        adopted.put("author", "组作者甲" + marker);
        adopted.put("tags", List.of("组标签甲"));
        adopted.put("categories", List.of("组分类甲"));
        var groupA = group(libraryA, asset, marker, adopted);
        flushForNativeReads();

        // 统一读取：展示补接为组值，可编辑资料为拥有者（版本乙）的值
        var unified = assetService.getAssetDetail(asset.getId());
        assertThat(unified.getDisplayCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("组作者甲" + marker);
        assertThat(unified.getCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("版本作者乙" + marker);
        assertThat(unified.getDisplayTags()).extracting(t -> t.getName()).containsExactly("组标签甲");
        assertThat(unified.getTags()).isEmpty();

        // 打开B版本编辑器（显式版本读取）：只有版本乙自己的资料，无组补接
        var owned = assetService.getAssetDetail(asset.getId(), version.getId());
        assertThat(owned.getContentVersionId()).isEqualTo(version.getId());
        assertThat(owned.getCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("版本作者乙" + marker);
        assertThat(owned.getDisplayCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("版本作者乙" + marker);
        assertThat(owned.getTags()).isEmpty();
        assertThat(owned.getDisplayTags()).isEmpty();
        assertThat(owned.getEffectiveTitle()).isEqualTo("版本乙题名" + marker);

        // 编辑器全量提交（模拟只改出版社）：B 其余资料保持原值，组A与其他组不变
        var edit = new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setContentVersionId(version.getId());
        edit.setExpectedRowVersion(owned.getContentVersionRevision());
        edit.setTitle("版本乙题名" + marker);
        edit.setPublisher("新出版社");
        edit.setCreators(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.CreatorRef("版本作者乙" + marker, CreatorRole.AUTHOR.name())));
        edit.setTagNames(List.of());
        edit.setCategoryNames(List.of());
        edit.setExternalIds(List.of());
        assetService.updateAssetFull(asset.getId(), edit);
        flushForNativeReads();
        var saved = workMetadata.findById(asset.getId()).orElseThrow();
        assertThat(saved.getAuthors()).containsExactly("版本作者乙" + marker);
        assertThat(saved.getTitle()).isEqualTo("版本乙题名" + marker);
        assertThat(saved.getPublisher()).isEqualTo("新出版社");
        assertThat(text(groups.findById(groupA.getId()).orElseThrow().getAdoptedMetadata().get("author"))).isEqualTo("组作者甲" + marker);
        // 保存后重读：展示补接仍在（组资料未被编辑破坏），拥有者资料未被组污染
        var after = assetService.getAssetDetail(asset.getId());
        assertThat(after.getDisplayTags()).extracting(t -> t.getName()).containsExactly("组标签甲");
        assertThat(after.getCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("版本作者乙" + marker);

        // 版本 revision 保护：过期 expectedRowVersion 不得覆盖
        var stale = new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        stale.setContentVersionId(version.getId());
        stale.setExpectedRowVersion(owned.getContentVersionRevision());
        stale.setPublisher("过期编辑不得覆盖");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> assetService.updateAssetFull(asset.getId(), stale))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("版本资料已变化");

        // 普通统一详情修改（无显式版本）→ 写拥有者资料并读回一致
        var normal = new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        normal.setSummary("工作级新简介" + marker);
        normal.setCreators(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.CreatorRef("版本作者乙" + marker, CreatorRole.AUTHOR.name())));
        assetService.updateAssetFull(asset.getId(), normal);
        flushForNativeReads();
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getSummary()).isEqualTo("工作级新简介" + marker);
        var reread = assetService.getAssetDetail(asset.getId(), version.getId());
        assertThat(reread.getEffectiveSummary()).isEqualTo("工作级新简介" + marker);
        // RF-4：普通编辑后的统一页面——展示仍是组值（displaySources 标明来源），拥有者值只进
        // 编辑器投影（data.asset），两组资料互不冒充、互不回写；重新打开编辑器可见拥有者修改
        var afterNormal = assetService.getAssetDetail(asset.getId());
        assertThat(afterNormal.getEffectiveSummary()).isEqualTo("工作级新简介" + marker); // 组未对简介表态 → 拥有者回退
        assertThat(afterNormal.getDisplaySources()).doesNotContainKey("summary");
        assertThat(afterNormal.getDisplaySources()).containsEntry("author", String.valueOf(groupA.getId()));
        assertThat(afterNormal.getAsset().getSummary()).isEqualTo("工作级新简介" + marker);
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getSummary()).isEqualTo("工作级新简介" + marker);
        assertThat(text(groups.findById(groupA.getId()).orElseThrow().getAdoptedMetadata().get("author"))).isEqualTo("组作者甲" + marker);
        // 列表与检索一致：统一行作者取组展示补接（组作者甲），检索同口径命中；
        // 拥有者作者不进入统一展示行（编辑器仍读拥有者资料，不互相冒充）
        assertThat(queries.search(query("", "组作者甲" + marker, libraryA.getId())).items())
                .extracting(AssetSummaryDTO::getId).containsExactly(asset.getId());
        assertThat(queries.search(query("", "版本作者乙" + marker, libraryA.getId())).total()).isZero();
    }

    @Test @Transactional
    void fieldShapesStayConsistentBetweenDetailApiAndReadModelAcrossScalarArrayAndClearInputs() {
        // RF-1/RF-2：字段类型 × 三态 × 详情接口与读模型（真实 PostgreSQL，详情走服务层全链路）
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var library = library("字段口径库" + marker);

        // 题名数组：单元素/多元素数组取首个非空白元素（单值语义，与读模型同口径），不拼 JSON 串
        var titleArray = assets.saveAndFlush(Asset.builder().title("数组题名作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(library, titleArray, marker, Map.of("title", List.of("数组题名甲" + marker, "数组题名乙" + marker)));
        var titleBlank = assets.saveAndFlush(Asset.builder().title("空白题名作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(library, titleBlank, marker, Map.of("title", List.of("  ", "")));
        var summaryArray = assets.saveAndFlush(Asset.builder().title("数组简介作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(library, summaryArray, marker, Map.of("summary", List.of("数组简介甲" + marker, "数组简介乙" + marker)));
        flushForNativeReads();
        var titleDetail = assetService.getAssetDetail(titleArray.getId());
        assertThat(titleDetail.getEffectiveTitle()).isEqualTo("数组题名甲" + marker);
        assertThat(queries.find(titleArray.getId()).orElseThrow().getTitle()).isEqualTo("数组题名甲" + marker);
        assertThat(titleDetail.getDisplaySources()).containsEntry("title", text(groups.findByAssetId(titleArray.getId()).get(0).getId()));
        // 全空白题名数组＝明确清除 → 资产结构题名（读模型同口径回落 a.title）
        assertThat(assetService.getAssetDetail(titleBlank.getId()).getEffectiveTitle()).isEqualTo("空白题名作品" + marker);
        assertThat(queries.find(titleBlank.getId()).orElseThrow().getTitle()).isEqualTo("空白题名作品" + marker);
        // 简介数组＝首个非空白元素（RF-1：不再因只判断 String 而变 null）
        assertThat(assetService.getAssetDetail(summaryArray.getId()).getEffectiveSummary()).isEqualTo("数组简介甲" + marker);

        // RF-2：拥有者旧值非空，组逐字段明确清除后详情/摘要/检索不复活，且不删拥有者资料
        var ownerTag = com.unifiedmedia.cms.entity.Tag.builder().name("旧拥有者标签" + marker).build();
        var ownerCategory = com.unifiedmedia.cms.entity.Category.builder().name("旧拥有者分类" + marker).build();
        var asset = assets.saveAndFlush(Asset.builder().title("清除展示作品" + marker).mediaType("BOOK").titleProvisional(false)
                .tags(new java.util.HashSet<>(List.of(ownerTag)))
                .categories(new java.util.HashSet<>(List.of(ownerCategory)))
                .publishYear(1999).build());
        var legacyCreator = creators.saveAndFlush(Creator.builder().name("旧展示作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(asset.getId()).creatorId(legacyCreator.getId()).role(CreatorRole.AUTHOR).build());
        var ownerRow = new BookWorkMetadata();
        ownerRow.setAssetId(asset.getId());
        ownerRow.setSummary("旧拥有者简介" + marker);
        ownerRow.setAuthors(new java.util.ArrayList<>(List.of("旧拥有者作者" + marker)));
        workMetadata.saveAndFlush(ownerRow);
        var cleared = new LinkedHashMap<String, Object>();
        cleared.put("author", null);
        cleared.put("tags", List.of());
        cleared.put("categories", List.of());
        cleared.put("summary", null);
        cleared.put("publishYear", null);
        var clearGroup = group(library, asset, marker, cleared);
        flushForNativeReads();
        // 摘要：作者/标签/分类/年份全空，不复活旧拥有者值
        var summary = queries.find(asset.getId()).orElseThrow();
        assertThat(summary.getAuthorNames()).isEmpty();
        assertThat(summary.getTagNames()).isEmpty();
        assertThat(summary.getCategoryNames()).isEmpty();
        assertThat(summary.getPublishYear()).isNull();
        // 检索与筛选同口径：旧作者检索与旧标签筛选不再命中（组清除封住拥有者旧值）
        assertThat(queries.search(query("", "旧拥有者作者" + marker, library.getId())).total()).isZero();
        assertThat(queries.search(new LibraryQueryService.Query("", List.of(), List.of("旧拥有者标签" + marker), null, "BOOK",
                null, null, "title", "asc", 0, 30, null, library.getId())).total()).isZero();
        // 详情接口（真实服务全链路）：display* 为空、effective* 为空，displaySources 标明组已表态
        var detail = assetService.getAssetDetail(asset.getId());
        assertThat(detail.getDisplayCreators()).noneSatisfy(c -> CreatorRole.AUTHOR.name().equals(c.getRole()));
        assertThat(detail.getDisplayTags()).isEmpty();
        assertThat(detail.getDisplayCategories()).isEmpty();
        assertThat(detail.getEffectiveSummary()).isNull();
        assertThat(detail.getEffectivePublishYear()).isNull();
        assertThat(detail.getDisplaySources())
                .containsEntry("author", String.valueOf(clearGroup.getId()))
                .containsEntry("tags", String.valueOf(clearGroup.getId()))
                .containsEntry("summary", String.valueOf(clearGroup.getId()))
                .containsEntry("publishYear", String.valueOf(clearGroup.getId()));
        // 明确清除不删除拥有者原值与字典：编辑器仍读到旧拥有者资料
        assertThat(detail.getCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("旧拥有者作者" + marker);
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getSummary()).isEqualTo("旧拥有者简介" + marker);

        // RF-3：越界/异常年份不中断查询、不伪造年份（读模型实际查询）
        var yearAsset = assets.saveAndFlush(Asset.builder().title("异常年份作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var legacyYearCreator = creators.saveAndFlush(Creator.builder().name("年份兜底作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(yearAsset.getId()).creatorId(legacyYearCreator.getId()).role(CreatorRole.AUTHOR).build());
        var ownerYearRow = new BookWorkMetadata();
        ownerYearRow.setAssetId(yearAsset.getId());
        ownerYearRow.setAuthors(new java.util.ArrayList<>(List.of("年份兜底作者" + marker))); // 工作级行 authors 缺省空列表会遮蔽资产级创作者，须显式给出
        ownerYearRow.setPublishYear(1988);
        workMetadata.saveAndFlush(ownerYearRow);
        group(library, yearAsset, marker, Map.of("publishYear", 2147483648L));
        flushForNativeReads();
        // 2147483648 越界＝未提供 → V81 链回落工作级 1988，列表查询不抛异常
        assertThat(queries.find(yearAsset.getId()).orElseThrow().getPublishYear()).isEqualTo(1988);
        assertThat(queries.find(yearAsset.getId()).orElseThrow().getAuthorNames()).containsExactly("年份兜底作者" + marker);
        assertThat(queries.search(query("", "年份兜底作者" + marker, library.getId())).items())
                .extracting(AssetSummaryDTO::getId).containsExactly(yearAsset.getId());
        // 详情同口径：组越界年份视为未提供 → 拥有者回退（无 displaySources 表态）
        var yearDetail = assetService.getAssetDetail(yearAsset.getId());
        assertThat(yearDetail.getEffectivePublishYear()).isEqualTo(1988);
        assertThat(yearDetail.getDisplaySources()).doesNotContainKey("publishYear");

        // 未提供字段保留合法回退：键缺省时展示走拥有者链（displaySources 无该字段）
        var untouched = assets.saveAndFlush(Asset.builder().title("未提供作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var untouchedCreator = creators.saveAndFlush(Creator.builder().name("未提供作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(untouched.getId()).creatorId(untouchedCreator.getId()).role(CreatorRole.AUTHOR).build());
        group(library, untouched, marker, Map.of("title", "仅题名" + marker));
        flushForNativeReads();
        var untouchedDetail = assetService.getAssetDetail(untouched.getId());
        assertThat(untouchedDetail.getEffectiveTitle()).isEqualTo("仅题名" + marker);
        assertThat(untouchedDetail.getDisplayCreators()).filteredOn(c -> CreatorRole.AUTHOR.name().equals(c.getRole()))
                .extracting(c -> c.getName()).containsExactly("未提供作者" + marker);
        assertThat(untouchedDetail.getDisplaySources()).doesNotContainKey("author");
    }

    @Test @Transactional
    void rawAssetOverviewEndpointServesLazyCollectionsInsideReadTransaction() throws Exception {
        // RF-2 边界：LibraryHome.getAssetOverview 的真实 HTTP 端点（修前 500，见 cc-rf-fix-20261111 证据）
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var overviewTag = com.unifiedmedia.cms.entity.Tag.builder().name("概览标签" + marker).build();
        var asset = assets.saveAndFlush(Asset.builder().title("首页概览作品" + marker).mediaType("BOOK").titleProvisional(false)
                .tags(new java.util.HashSet<>(List.of(overviewTag))).build());
        var creator = creators.saveAndFlush(Creator.builder().name("概览作者" + marker).build());
        assetCreators.saveAndFlush(AssetCreator.builder().assetId(asset.getId()).creatorId(creator.getId()).role(CreatorRole.AUTHOR).build());
        flushForNativeReads();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/" + asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.title").value("首页概览作品" + marker))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.tagNames[0]").value("概览标签" + marker));
    }

    @Test @Transactional
    void readableFilePrefersProgressThenOriginalSourceAndReturnsNullWhenUnreadable() {
        var marker = UUID.randomUUID().toString().substring(0, 8);
        var node = storageNodes.saveAndFlush(com.unifiedmedia.cms.entity.StorageNode.builder()
                .name("本地读-" + marker).providerType("LOCAL").connectionConfig("{}").build());
        var libA = library("可读库A-" + marker);
        var libB = library("可读库B-" + marker);

        // 1) 无可读文件的作品（如仅元数据或非在线格式）→ readableFile 为 null
        var noFileBook = assets.saveAndFlush(Asset.builder().title("无文件作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        group(libA, noFileBook, marker, Map.of());

        // 2) 有 ORIGINAL_SOURCE(TXT) 和 BOOK_DOCUMENT(EPUB) 的作品 → 默认选 ORIGINAL_SOURCE；有阅读进度后优先选上次读的文件
        var readableBook = assets.saveAndFlush(Asset.builder().title("可读作品" + marker).mediaType("BOOK").titleProvisional(false).build());
        var docFile = assetFiles.saveAndFlush(com.unifiedmedia.cms.entity.AssetFile.builder()
                .assetId(readableBook.getId()).storageNodeId(node.getId()).remotePath("/lib-a/doc.epub")
                .fileName("doc.epub").mediaCategory("BOOK").mediaFormat("EPUB").mimeType("application/epub+zip")
                .publicationPurpose("BOOK_DOCUMENT").publicationState("VALID").build());
        var origFile = assetFiles.saveAndFlush(com.unifiedmedia.cms.entity.AssetFile.builder()
                .assetId(readableBook.getId()).storageNodeId(node.getId()).remotePath("/lib-a/orig.txt")
                .fileName("orig.txt").mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                .publicationPurpose("ORIGINAL_SOURCE").publicationState("VALID").build());
        var grpA = group(libA, readableBook, marker, Map.of());
        var grpB = group(libB, readableBook, marker, Map.of());
        jdbc.update("INSERT INTO collection_files (id, group_id, asset_file_id, file_role, position, content_sha256, created_at) VALUES (?, ?, ?, 'FORMAL_MEDIA', 0, 'sha-orig', CURRENT_TIMESTAMP)",
                UUID.randomUUID(), grpA.getId(), origFile.getId());
        jdbc.update("INSERT INTO collection_files (id, group_id, asset_file_id, file_role, position, content_sha256, created_at) VALUES (?, ?, ?, 'FORMAL_MEDIA', 0, 'sha-doc', CURRENT_TIMESTAMP)",
                UUID.randomUUID(), grpB.getId(), docFile.getId());
        flushForNativeReads();

        var pageAll = queries.search(query(marker, null, null));
        var mapAll = pageAll.items().stream().collect(java.util.stream.Collectors.toMap(AssetSummaryDTO::getId, a -> a));
        assertThat(mapAll.get(noFileBook.getId()).getReadableFile()).isNull();
        assertThat(mapAll.get(readableBook.getId()).getReadableFile())
                .isEqualTo(new AssetSummaryDTO.ReadableFile(origFile.getId(), "TXT"));

        // 按库范围隔离：在 libB 里只应返回 libB 的 EPUB
        var pageB = queries.search(query(marker, null, libB.getId()));
        assertThat(pageB.items()).hasSize(1);
        assertThat(pageB.items().get(0).getReadableFile())
                .isEqualTo(new AssetSummaryDTO.ReadableFile(docFile.getId(), "EPUB"));

        // 写入 reading_progress 后，全库视角优先延续上次阅读的 docFile(EPUB)
        jdbc.update("""
                INSERT INTO reading_progress (file_id, asset_id, rendition_fingerprint, location, updated_at)
                VALUES (?, ?, 'fp-1', '{}'::jsonb, CURRENT_TIMESTAMP)
                """, docFile.getId(), readableBook.getId());
        var pageAfterProgress = queries.search(query(marker, null, null));
        var readableAfter = pageAfterProgress.items().stream()
                .filter(a -> a.getId().equals(readableBook.getId())).findFirst().orElseThrow();
        assertThat(readableAfter.getReadableFile())
                .isEqualTo(new AssetSummaryDTO.ReadableFile(docFile.getId(), "EPUB"));
    }
}
