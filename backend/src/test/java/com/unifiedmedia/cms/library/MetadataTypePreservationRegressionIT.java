package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupDetail;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionGroupingHeuristic;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.CollectionQueryService;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 二轮返工 A7 后端回归：人工资料的数组/数字/对象/未知字段类型在“保存→正式写回→淘汰→回读”
 * 全链路保持不被字符串化；只改简介的保存不得触碰其他字段的值与类型。
 * 前端 String() 统一转换由浏览器侧用例与本类的结构化断言共同把关。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = MetadataTypePreservationRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MetadataTypePreservationRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_meta_type_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(MetadataTypePreservationRegressionIT::dropDb));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    static void dropDb() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME);
        } catch (Exception ignored) { }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        r.add("spring.datasource.username", () -> ADMIN_USER);
        r.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.library.cache.root", () -> java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_NAME).toString());
        r.add("umc.library.controlled-scraper.enabled", () -> "false");
    }

    @TempDir static Path temp;

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionMetadataService metadataService;
    @Autowired CollectionQueryService queryService;
    @Autowired LibraryStoreFactory storeFactory;
    @Autowired ManifestCodec codec;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;

    static UUID libraryId, groupId;
    static CollectionGroup group;

    @Test @Order(1)
    void prepareGroupWithStructuredManualMetadata() throws Exception {
        Path sourceRoot = Files.createDirectories(temp.resolve("type-source"));
        Path formalRoot = Files.createDirectories(temp.resolve("type-formal"));
        StorageNode node = storageNodeRepo.save(StorageNode.builder().name("type-local")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + temp + "\"}").isReadonly(false).build());
        StorageNode formalNode = storageNodeRepo.save(StorageNode.builder().name("type-formal-node")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + formalRoot + "\"}").build());
        MediaLibrary library = libraryService.createLibrary("类型保持回归库", List.of("BOOK"),
                Map.of(), LibraryEnums.Retention.LONG_TERM, formalNode.getId(),
                formalRoot.toString(), temp.resolve("type-meta").toString());
        libraryId = library.getId();
        UUID dirId = libraryService.addDirectory(libraryId, node.getId(), sourceRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src").getId();
        Files.writeString(sourceRoot.resolve("一册.txt"), "类型保持作品\n正文内容。\n");
        var scan = LibraryScanTestSupport.runScan(jobService, scanJobs, libraryId, dirId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(scan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId).get(0);
        groupId = group.getId();

        Map<String, Object> typedPatch = new java.util.LinkedHashMap<>();
        typedPatch.put("summary", "原始简介");
        typedPatch.put("tags", List.of("校园", "轻松"));
        typedPatch.put("publishYear", 2026);
        typedPatch.put("externalIds", Map.of("isbn", "978-0-00", "douban", Map.of("id", "123456")));
        typedPatch.put("scoreBoards", List.of(1, 2, 3));
        typedPatch.put("unknownObject", Map.of("nested", Map.of("flag", true), "label", "未知结构化字段"));
        metadataService.manualAdopt(groupId, typedPatch, List.of());

        CollectionGroup stored = groupRepo.findById(groupId).orElseThrow();
        assertThat(stored.getAdoptedMetadata().get("tags")).isInstanceOf(List.class)
                .asString().contains("[校园, 轻松]");
        assertThat(stored.getAdoptedMetadata().get("publishYear")).isInstanceOfSatisfying(Number.class,
                n -> assertThat(n.intValue()).isEqualTo(2026));
        assertThat(stored.getAdoptedMetadata().get("externalIds")).isInstanceOf(Map.class);
        assertThat(stored.getAdoptedMetadata().get("scoreBoards")).isInstanceOf(List.class);
        assertThat(stored.getAdoptedMetadata().get("unknownObject")).isInstanceOf(Map.class);
    }

    @Test @Order(2)
    void summaryOnlyEditAndNoopSaveKeepEveryTypeAndValue() {
        // 等价前端“只改简介”：其余字段以原类型原值原样提交（页面行模型透传，不做 String 转换）。
        Map<String, Object> before = new java.util.LinkedHashMap<>(
                groupRepo.findById(groupId).orElseThrow().getAdoptedMetadata());
        Map<String, Object> patch = new java.util.LinkedHashMap<>(before);
        patch.put("summary", "只修改了简介");
        metadataService.manualAdopt(groupId, patch, List.of());

        Map<String, Object> after = groupRepo.findById(groupId).orElseThrow().getAdoptedMetadata();
        assertThat(after.get("summary")).isEqualTo("只修改了简介");
        assertThat(after.get("tags")).isInstanceOf(List.class).isEqualTo(before.get("tags"));
        assertThat(after.get("publishYear")).isInstanceOfSatisfying(Number.class,
                n -> assertThat(n.intValue()).isEqualTo(2026));
        assertThat(after.get("externalIds")).isInstanceOf(Map.class).isEqualTo(before.get("externalIds"));
        assertThat(after.get("scoreBoards")).isInstanceOf(List.class).isEqualTo(before.get("scoreBoards"));
        assertThat(after.get("unknownObject")).isInstanceOf(Map.class).isEqualTo(before.get("unknownObject"));

        // 无修改再保存一次：值与类型仍稳定。
        metadataService.manualAdopt(groupId, new java.util.LinkedHashMap<>(after), List.of());
        Map<String, Object> again = groupRepo.findById(groupId).orElseThrow().getAdoptedMetadata();
        assertThat(again).isEqualTo(after);
        assertThat(again.get("tags")).isInstanceOf(List.class);
        assertThat(again.get("publishYear")).isInstanceOf(Number.class);
    }

    @Test @Order(3)
    void formalWriteEvictAndRereadPreserveStructuredTypes() {
        metadataService.syncManifest(groupId);
        MediaLibrary library = libraryRepo.findById(libraryId).orElseThrow();
        CollectionGroup synced = groupRepo.findById(groupId).orElseThrow();
        assertThat(synced.getSyncState()).isEqualTo(LibraryEnums.SyncState.SYNCED);

        // 正式清单字节内的结构化类型先做 JSON 级断言。
        MetadataLocationStore formal = storeFactory.formalStore(library);
        String locator = synced.getFormalLocator();
        CollectionManifest manifest = codec.read(formal.read(locator));
        Map<String, Object> portable = manifest.group().adoptedMetadata();
        assertThat(portable.get("tags")).isInstanceOf(List.class).isEqualTo(List.of("校园", "轻松"));
        assertThat(portable.get("publishYear")).isInstanceOfSatisfying(Number.class,
                n -> assertThat(n.intValue()).isEqualTo(2026));
        assertThat(portable.get("externalIds")).isInstanceOf(Map.class);
        assertThat(portable.get("unknownObject")).isInstanceOf(Map.class);

        // 淘汰缓存后详情必须从正式位置回读，结构化字段依旧带类型。
        Map<String, Object> eviction = metadataService.evictCache(libraryId);
        assertThat(eviction.get("protected")).isEqualTo(0);
        assertThat((int) eviction.get("evicted")).isGreaterThanOrEqualTo(1);
        GroupDetail detail = queryService.detail(groupId);
        assertThat(detail.metadataReadSource()).isEqualTo("FORMAL");
        Map<String, Object> reread = detail.adoptedMetadata();
        assertThat(reread.get("tags")).isInstanceOf(List.class).isEqualTo(List.of("校园", "轻松"));
        assertThat(reread.get("publishYear")).isInstanceOfSatisfying(Number.class,
                n -> assertThat(n.intValue()).isEqualTo(2026));
        assertThat(reread.get("externalIds")).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) reread.get("externalIds")).get("isbn")).isEqualTo("978-0-00");
        assertThat(reread.get("scoreBoards")).isInstanceOf(List.class);
        assertThat(reread.get("unknownObject")).isInstanceOf(Map.class);
        assertThat(reread.get("summary")).isEqualTo("只修改了简介");
    }

    @Test @Order(4)
    void nullValuedUnknownFieldSurvivesNoopSaveSummaryEditEvictAndFormalReread() {
        // 三轮返工 B3：未知字段显式为 null 时，无修改保存/只改简介都不得把 null 变成空字符串；
        // 保存→正式写回→淘汰→正式回读全链路保持 null 类型，对照组普通字符串保持原值。
        Map<String, Object> nullPatch = new java.util.LinkedHashMap<>();
        nullPatch.put("b3Nullable", null);
        nullPatch.put("b3NullableControl", "保持不变的字符串");
        metadataService.manualAdopt(groupId, nullPatch, List.of());

        CollectionGroup stored = groupRepo.findById(groupId).orElseThrow();
        assertThat(stored.getAdoptedMetadata()).containsKey("b3Nullable");
        assertThat(stored.getAdoptedMetadata().get("b3Nullable")).isNull();
        assertThat(stored.getAdoptedMetadata().get("b3NullableControl")).isEqualTo("保持不变的字符串");

        // 等价前端“无修改保存”：null 原样再次提交，不得落成 ""。
        metadataService.manualAdopt(groupId, new java.util.LinkedHashMap<>(stored.getAdoptedMetadata()), List.of());
        stored = groupRepo.findById(groupId).orElseThrow();
        assertThat(stored.getAdoptedMetadata().get("b3Nullable")).isNull();

        // 只改简介：null 字段与其他类型字段均不被触碰。
        Map<String, Object> summaryOnly = new java.util.LinkedHashMap<>(stored.getAdoptedMetadata());
        summaryOnly.put("summary", "B3 只改简介");
        metadataService.manualAdopt(groupId, summaryOnly, List.of());
        stored = groupRepo.findById(groupId).orElseThrow();
        assertThat(stored.getAdoptedMetadata().get("summary")).isEqualTo("B3 只改简介");
        assertThat(stored.getAdoptedMetadata().get("b3Nullable")).isNull();
        assertThat(stored.getAdoptedMetadata().get("b3NullableControl")).isEqualTo("保持不变的字符串");
        assertThat(stored.getAdoptedMetadata().get("publishYear")).isInstanceOf(Number.class);

        // 正式清单字节内 null 仍然是 JSON null（不是 ""），淘汰后正式回读依旧为 null。
        metadataService.syncManifest(groupId);
        MediaLibrary library = libraryRepo.findById(libraryId).orElseThrow();
        CollectionGroup synced = groupRepo.findById(groupId).orElseThrow();
        CollectionManifest formal = codec.read(
                storeFactory.formalStore(library).read(synced.getFormalLocator()));
        Map<String, Object> portable = formal.group().adoptedMetadata();
        assertThat(portable).containsKey("b3Nullable");
        assertThat(portable.get("b3Nullable")).isNull();
        assertThat(portable.get("b3NullableControl")).isEqualTo("保持不变的字符串");

        metadataService.evictCache(libraryId);
        GroupDetail detail = queryService.detail(groupId);
        assertThat(detail.metadataReadSource()).isEqualTo("FORMAL");
        Map<String, Object> reread = detail.adoptedMetadata();
        assertThat(reread).containsKey("b3Nullable");
        assertThat(reread.get("b3Nullable")).isNull();
        assertThat(reread.get("b3NullableControl")).isEqualTo("保持不变的字符串");
        assertThat(reread.get("summary")).isEqualTo("B3 只改简介");
    }
}
