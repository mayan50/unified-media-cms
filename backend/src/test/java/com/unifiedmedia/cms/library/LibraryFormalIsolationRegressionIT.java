package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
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
 * 二轮返工 A1/A2 回归（一次性业务库 + 真实本地 IO，无外部服务）。
 * A1：两个独立库显式共享同一正式根时，同作品/同组键的可变人工资料必须物理隔离，
 * 淘汰/回读/重启等价推导后各自资料仍在；跨库可携带恢复由 LibraryRestoreAcrossDatabasesIntegrationTest 继续把关。
 * A2：正式根在线但具体清单/封面缺失、损坏或身份不匹配时，淘汰必须保留唯一可读缓存并给出原因。
 * 全部样本由本类在临时目录自建，正式字节移动到保全目录而非删除，不接触任何用户原件。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryFormalIsolationRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryFormalIsolationRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_library_iso_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryFormalIsolationRegressionIT::dropDb));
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
    static Path sharedFormalRoot, sourceA, sourceB, metaA, metaB, preserveRoot;

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionMetadataService metadataService;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired ManifestCodec codec;
    @Autowired com.unifiedmedia.cms.library.store.LibraryStoreFactory storeFactory;

    static UUID libAId, libBId, dirAId, dirBId;
    static final String WORK_FOLDER = "共同作品";
    static final String FILE_NAME = "一册.txt";

    private StorageNode newLocalNode(String name, Path root) {
        return storageNodeRepo.save(StorageNode.builder().name(name).providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + root + "\"}").isReadonly(false).build());
    }

    private List<Path> formalManifests() throws Exception {
        try (var walk = Files.walk(sharedFormalRoot)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".manifest.json")).sorted().toList();
        }
    }

    @Test @Order(1)
    void prepareSharedFormalRootAndTwoIndependentLibraries() throws Exception {
        sharedFormalRoot = Files.createDirectories(temp.resolve("shared-formal"));
        sourceA = Files.createDirectories(temp.resolve("source-a"));
        sourceB = Files.createDirectories(temp.resolve("source-b"));
        metaA = Files.createDirectories(temp.resolve("meta-a"));
        metaB = Files.createDirectories(temp.resolve("meta-b"));
        preserveRoot = Files.createDirectories(temp.resolve("preserved-formal-bytes"));

        StorageNode formalNode = newLocalNode("iso-formal-shared", sharedFormalRoot);
        StorageNode nodeA = newLocalNode("iso-source-a", sourceA);
        StorageNode nodeB = newLocalNode("iso-source-b", sourceB);

        // 两个独立库：不同本地资料根、不同来源根，显式锚定同一个正式根。
        MediaLibrary libA = libraryService.createLibrary("隔离回归库A-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.LONG_TERM,
                formalNode.getId(), sharedFormalRoot.toString(), metaA.toString());
        MediaLibrary libB = libraryService.createLibrary("隔离回归库B-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.LONG_TERM,
                formalNode.getId(), sharedFormalRoot.toString(), metaB.toString());
        libAId = libA.getId();
        libBId = libB.getId();

        // 同作品/同组键：相同相对目录、相同文件名与字节（首行题名与目录同名，不受分批身份口径影响）。
        Path folderA = Files.createDirectories(sourceA.resolve(WORK_FOLDER));
        Path folderB = Files.createDirectories(sourceB.resolve(WORK_FOLDER));
        String body = WORK_FOLDER + "\n同作品独立库隔离占位正文。\n";
        Files.writeString(folderA.resolve(FILE_NAME), body);
        Files.writeString(folderB.resolve(FILE_NAME), body);

        dirAId = libraryService.addDirectory(libAId, nodeA.getId(), sourceA.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src-a").getId();
        dirBId = libraryService.addDirectory(libBId, nodeB.getId(), sourceB.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src-b").getId();
    }

    @Test @Order(2)
    void a1SharedFormalRootKeepsIndependentManualMetadataPhysicallyIsolated() throws Exception {
        var jobA = LibraryScanTestSupport.runScan(jobService, scanJobs, libAId, dirAId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        var jobB = LibraryScanTestSupport.runScan(jobService, scanJobs, libBId, dirBId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(jobA.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(jobB.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);

        CollectionGroup groupA = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId).get(0);
        CollectionGroup groupB = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libBId).get(0);
        // 反例前提：两库确实形成相同的可携带作品/组身份。
        assertThat(groupA.getWorkKey()).isEqualTo(groupB.getWorkKey());
        assertThat(groupA.getGroupKey()).isEqualTo(groupB.getGroupKey());

        String summaryA = "A库独立人工资料-" + UUID.randomUUID();
        String summaryB = "B库独立人工资料-" + UUID.randomUUID();
        metadataService.manualAdopt(groupA.getId(), Map.of("summary", summaryA), List.of());
        metadataService.manualAdopt(groupB.getId(), Map.of("summary", summaryB), List.of());

        // A1 核心断言：共享正式根内必须存在两份互不共址的清单，而不是互相覆盖的一份。
        List<Path> manifests = formalManifests();
        assertThat(manifests).hasSize(2);
        assertThat(manifests).doesNotHaveDuplicates();

        // 每份正式字节只携带所属库的人工资料，绝不读到另一个库的简介。
        List<String> formalSummaries = manifests.stream()
                .map(p -> codec.read(readAll(p)).group().adoptedMetadata().get("summary").toString()).toList();
        assertThat(formalSummaries).containsExactlyInAnyOrder(summaryA, summaryB);

        // 组级正式定位符持久化且两库不同（重启后仍按同一稳定身份找到各自文件）。
        groupA = groupRepo.findById(groupA.getId()).orElseThrow();
        groupB = groupRepo.findById(groupB.getId()).orElseThrow();
        assertThat(groupA.getFormalLocator()).isNotBlank();
        assertThat(groupB.getFormalLocator()).isNotBlank();
        assertThat(groupA.getFormalLocator()).isNotEqualTo(groupB.getFormalLocator());

        // 淘汰各自缓存后从正式位置回读，人工资料仍是自己的；两库互不串改。
        metadataService.evictCache(libAId);
        metadataService.evictCache(libBId);
        CollectionManifest rereadA = metadataService.readManifest(groupA.getId());
        CollectionManifest rereadB = metadataService.readManifest(groupB.getId());
        assertThat(rereadA.group().adoptedMetadata()).containsEntry("summary", summaryA);
        assertThat(rereadB.group().adoptedMetadata()).containsEntry("summary", summaryB);
        // 清单头携带可携带库身份，跨库恢复仍可识别来源库。
        assertThat(rereadA.library().name()).isEqualTo(libraryRepo.findById(libAId).orElseThrow().getName());
        assertThat(rereadB.library().name()).isEqualTo(libraryRepo.findById(libBId).orElseThrow().getName());
    }

    @Test @Order(3)
    void a2MissingFormalManifestProtectsLastReadableCacheWithExplicitReason() throws Exception {
        CollectionGroup group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId).get(0);
        String rel = group.getFormalLocator();
        Path formalFile = sharedFormalRoot.resolve(rel);
        Path cacheFile = storeFactory.cache(libraryRepo.findById(libAId).orElseThrow())
                .cacheRoot().resolve(rel);
        assertThat(Files.exists(formalFile)).isTrue();
        metadataService.syncManifest(group.getId());
        assertThat(Files.exists(cacheFile)).isTrue();

        // 正式根仍在线，仅移走该组的正式清单；字节移入保全目录，不删除任何用户资料。
        Path preserved = preserveRoot.resolve(formalFile.getFileName().toString() + "." + UUID.randomUUID());
        Files.createDirectories(preserved.getParent());
        Files.move(formalFile, preserved);
        try {
            Map<String, Object> eviction = metadataService.evictCache(libAId);
            assertThat((int) eviction.get("protected")).isGreaterThanOrEqualTo(1);
            @SuppressWarnings("unchecked")
            Map<String, String> reasons = (Map<String, String>) eviction.get("protectionReasons");
            assertThat(reasons).containsKey(group.getGroupKey());
            assertThat(reasons.get(group.getGroupKey())).contains("manifest");
            // 唯一可读缓存必须保留，淘汰不得把可读资料删成 409。
            assertThat(Files.exists(cacheFile)).isTrue();
            assertThat(metadataService.readManifest(group.getId()).group().groupKey())
                    .isEqualTo(group.getGroupKey());
        } finally {
            Files.move(preserved, formalFile);
        }

        // 正式副本恢复后，同组淘汰正常释放缓存。
        Map<String, Object> healthy = metadataService.evictCache(libAId);
        assertThat((int) healthy.get("evicted")).isGreaterThanOrEqualTo(1);
        assertThat(Files.exists(cacheFile)).isFalse();
        assertThat(metadataService.readManifest(group.getId()).group().groupKey())
                .isEqualTo(group.getGroupKey());
    }

    @Test @Order(4)
    void a2CorruptOrIdentityMismatchedFormalManifestProtectsCache() throws Exception {
        CollectionGroup group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libBId).get(0);
        String rel = group.getFormalLocator();
        Path formalFile = sharedFormalRoot.resolve(rel);
        Path cacheFile = storeFactory.cache(libraryRepo.findById(libBId).orElseThrow())
                .cacheRoot().resolve(rel);
        metadataService.syncManifest(group.getId());
        byte[] original = Files.readAllBytes(formalFile);
        try {
            // 损坏：正式位存在但无法解析。
            Files.write(formalFile, "{ this is not a valid manifest".getBytes());
            Map<String, Object> eviction = metadataService.evictCache(libBId);
            @SuppressWarnings("unchecked")
            Map<String, String> reasons = (Map<String, String>) eviction.get("protectionReasons");
            assertThat(reasons.get(group.getGroupKey())).containsAnyOf("corrupt", "manifest");
            assertThat(Files.exists(cacheFile)).isTrue();

            // 身份不匹配：可解析但组键属于另一个身份。
            CollectionManifest foreign = codec.read(original);
            CollectionManifest tampered = new CollectionManifest(foreign.kind(), foreign.manifestVersion(),
                    foreign.exportedAt(), foreign.library(),
                    new CollectionManifest.GroupPortable(foreign.group().workKey(),
                            foreign.group().groupKey() + "-foreign", foreign.group().title(),
                            foreign.group().mediaType(), foreign.group().organizationMode(),
                            foreign.group().status(), foreign.group().versionTraits(),
                            foreign.group().sourceSnapshot(), foreign.group().adoptedMetadata(),
                            foreign.group().lockedFields(), foreign.group().automationLocked(),
                            foreign.group().revision(), foreign.group().cover()),
                    foreign.entries(), foreign.groupFiles());
            Files.write(formalFile, codec.write(tampered));
            eviction = metadataService.evictCache(libBId);
            reasons = (Map<String, String>) eviction.get("protectionReasons");
            assertThat(reasons.get(group.getGroupKey())).contains("identity");
            assertThat(Files.exists(cacheFile)).isTrue();
        } finally {
            Files.write(formalFile, original);
        }
    }

    @Test @Order(5)
    void a2MissingFormalCoverProtectsCachedCoverWithReason() throws Exception {
        CollectionGroup group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId).get(0);
        byte[] cover = ("fake-cover-" + UUID.randomUUID()).getBytes();
        metadataService.storeCover(group.getId(), cover, "jpg");
        Object coverRel = groupRepo.findById(group.getId()).orElseThrow()
                .getAdoptedMetadata().get("coverRelativePath");
        assertThat(coverRel).isInstanceOf(String.class);
        Path formalCover = sharedFormalRoot.resolve((String) coverRel);
        Path cachedCover = storeFactory.cache(libraryRepo.findById(libAId).orElseThrow())
                .cacheRoot().resolve((String) coverRel);
        assertThat(Files.exists(formalCover)).isTrue();
        assertThat(Files.exists(cachedCover)).isTrue();

        Path preserved = preserveRoot.resolve(formalCover.getFileName().toString() + "." + UUID.randomUUID());
        Files.move(formalCover, preserved);
        try {
            Map<String, Object> eviction = metadataService.evictCache(libAId);
            @SuppressWarnings("unchecked")
            Map<String, String> reasons = (Map<String, String>) eviction.get("protectionReasons");
            assertThat(reasons.get(group.getGroupKey())).contains("cover");
            // 封面缓存同样受保护，回读仍可取。
            assertThat(Files.exists(cachedCover)).isTrue();
            assertThat(metadataService.readCover(group.getId())).containsExactly(cover);
        } finally {
            Files.move(preserved, formalCover);
        }
    }

    private static byte[] readAll(Path p) {
        try { return Files.readAllBytes(p); } catch (Exception e) { throw new RuntimeException(e); }
    }
}
