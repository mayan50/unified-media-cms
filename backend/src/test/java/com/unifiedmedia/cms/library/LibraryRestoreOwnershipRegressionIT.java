package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryKeys;
import com.unifiedmedia.cms.library.service.LibraryRestoreService;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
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
 * 三轮返工 B1 回归（一次性业务库 + 真实本地 IO + 真实 PG，无外部服务）。
 * 场景：A 库导入并人工编辑（含封面），B 库共享同一正式根，仅凭清单可携带恢复。
 * 安全口径：恢复读取的“来源位置”与 B 库后续写入的“所有位置”必须分离——
 * B 的任何同步/编辑/封面写入都不得覆盖 A 的正式清单或封面字节；重复恢复幂等且不回退 B 的较新修改。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryRestoreOwnershipRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryRestoreOwnershipRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_restore_own_" + UUID.randomUUID().toString().replace("-", "").substring(10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryRestoreOwnershipRegressionIT::dropDb));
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
    static Path sharedFormalRoot, sourceRoot, metaA, metaB;
    static final String NODE_NAME = "b1-local-node";
    static final String WORK_FOLDER = "恢复归属作品";
    static final String FILE_NAME = "一册.txt";
    static final byte[] COVER_BYTES = ("b1-cover-" + UUID.randomUUID()).getBytes();

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionMetadataService metadataService;
    @Autowired LibraryRestoreService restoreService;
    @Autowired LibraryStoreFactory storeFactory;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionFileRepository fileRepo;
    @Autowired ManifestCodec codec;

    static UUID libAId, libBId, dirAId;
    static String summaryA;
    static String aManifestLocator;
    static String aCoverLocator;
    static String aManifestShaBefore;
    static String aCoverShaBefore;

    @Test @Order(1)
    void libraryAImportsAndManualEditsOnSharedFormalRoot() throws Exception {
        sharedFormalRoot = Files.createDirectories(temp.resolve("b1-shared-formal"));
        sourceRoot = Files.createDirectories(temp.resolve("b1-source"));
        metaA = Files.createDirectories(temp.resolve("b1-meta-a"));
        metaB = Files.createDirectories(temp.resolve("b1-meta-b"));

        StorageNode formalNode = storageNodeRepo.save(StorageNode.builder().name("b1-formal")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + sharedFormalRoot + "\"}").build());
        StorageNode sourceNode = storageNodeRepo.save(StorageNode.builder().name(NODE_NAME)
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + sourceRoot + "\"}").isReadonly(false).build());

        MediaLibrary libA = libraryService.createLibrary("B1归属来源库A-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                sharedFormalRoot.toString(), metaA.toString());
        libAId = libA.getId();
        Path work = Files.createDirectories(sourceRoot.resolve(WORK_FOLDER));
        Files.writeString(work.resolve(FILE_NAME), WORK_FOLDER + "\nB1 恢复归属正文。\n");
        dirAId = libraryService.addDirectory(libAId, sourceNode.getId(), sourceRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src").getId();

        var scan = LibraryScanTestSupport.runScan(jobService, scanJobs, libAId, dirAId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(scan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);

        CollectionGroup groupA = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId).get(0);
        summaryA = "A-original-manual-summary-" + UUID.randomUUID();
        metadataService.manualAdopt(groupA.getId(), Map.of("summary", summaryA), List.of());
        metadataService.storeCover(groupA.getId(), COVER_BYTES, "jpg");
        groupA = groupRepo.findById(groupA.getId()).orElseThrow();
        aManifestLocator = groupA.getFormalLocator();
        aCoverLocator = (String) groupA.getAdoptedMetadata().get("coverRelativePath");
        assertThat(aManifestLocator).isNotBlank();
        assertThat(aCoverLocator).isNotBlank();
        aManifestShaBefore = DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator));
        aCoverShaBefore = DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator));
    }

    @Test @Order(2)
    void libraryBRestoresFromSharedFormalRootButOwnsIndependentWriteLocations() throws Exception {
        StorageNode formalNode = storageNodeRepo.findByName("b1-formal").orElseThrow();
        MediaLibrary libB = libraryService.createLibrary("B1恢复独立库B-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                sharedFormalRoot.toString(), metaB.toString());
        libBId = libB.getId();

        var report = restoreService.restore(libBId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(report.errors()).isEmpty();
        assertThat(report.restored()).isGreaterThanOrEqualTo(1);

        CollectionGroup groupA = groupRepo.findByLibraryIdAndGroupKey(libAId, groupKeyOfA()).orElseThrow();
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKeyOfA()).orElseThrow();

        // 核心：B 的写入定位必须是自己的库命名空间，不得沿用 A 的清单路径。
        assertThat(groupB.getFormalLocator()).isNotEqualTo(groupA.getFormalLocator());
        assertThat(groupB.getFormalLocator())
                .contains(LibraryKeys.libraryNamespace(libBId, libB.getName()));
        assertThat(groupA.getFormalLocator())
                .contains(LibraryKeys.libraryNamespace(libAId, libraryRepo.findById(libAId).orElseThrow().getName()));
        // 来源位置仅作 provenance 保留，区别于所有写入位置。
        assertThat(groupB.getSourceSnapshot()).containsEntry("restoredFromManifestLocator", aManifestLocator);

        // 共享正式根内同时存在 A、B 两份清单，且 A 的字节在恢复前后逐字节不变。
        Path bManifest = sharedFormalRoot.resolve(groupB.getFormalLocator());
        assertThat(Files.exists(bManifest)).isTrue();
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator)))
                .isEqualTo(aManifestShaBefore);

        // 封面同样必须重新落位到 B 的命名空间，不能只隔离清单正文却继续共用/覆盖图片。
        String bCoverLocator = (String) groupB.getAdoptedMetadata().get("coverRelativePath");
        assertThat(bCoverLocator).isNotEqualTo(aCoverLocator);
        assertThat(Files.exists(sharedFormalRoot.resolve(bCoverLocator))).isTrue();
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator)))
                .isEqualTo(aCoverShaBefore);
        assertThat(groupB.getSourceSnapshot()).containsEntry("restoredFromCoverLocator", aCoverLocator);

        // B 恢复出的人工资料与 A 当时一致，但身份头已经是 B（淘汰身份校验才能通过）。
        CollectionManifest bManifestParsed = codec.read(Files.readAllBytes(bManifest));
        assertThat(bManifestParsed.library().name()).isEqualTo(libB.getName());
        assertThat(bManifestParsed.group().adoptedMetadata()).containsEntry("summary", summaryA);
        assertThat(metadataService.readCover(groupB.getId())).containsExactly(COVER_BYTES);
    }

    @Test @Order(3)
    void editsAndSyncInBNeverOverwriteAManifestOrCover() throws Exception {
        CollectionGroup groupA = groupRepo.findByLibraryIdAndGroupKey(libAId, groupKeyOfA()).orElseThrow();
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKeyOfA()).orElseThrow();

        String summaryB = "B-restored-edit-" + UUID.randomUUID();
        metadataService.manualAdopt(groupB.getId(), Map.of("summary", summaryB), List.of());
        byte[] newCoverB = ("b1-cover-B-only-" + UUID.randomUUID()).getBytes();
        metadataService.storeCover(groupB.getId(), newCoverB, "png");

        // A 的正式清单与封面字节必须保持恢复前的原样。
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator)))
                .isEqualTo(aManifestShaBefore);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator)))
                .isEqualTo(aCoverShaBefore);

        // B 的正式字节携带 B 的资料与 B 的库身份，封面也是 B 独立路径。
        CollectionManifest bManifest = metadataService.readManifest(groupB.getId());
        assertThat(bManifest.library().name()).isEqualTo(libraryRepo.findById(libBId).orElseThrow().getName());
        assertThat(bManifest.group().adoptedMetadata()).containsEntry("summary", summaryB);
        String bCoverAfter = (String) groupRepo.findById(groupB.getId()).orElseThrow()
                .getAdoptedMetadata().get("coverRelativePath");
        assertThat(bCoverAfter).isNotEqualTo(aCoverLocator);
        assertThat(metadataService.readCover(groupB.getId())).containsExactly(newCoverB);

        // A 淘汰后从自己的正式位置回读，资料仍是 A 的；B 同理互不串库。
        metadataService.evictCache(libAId);
        metadataService.evictCache(libBId);
        CollectionManifest rereadA = metadataService.readManifest(groupA.getId());
        CollectionManifest rereadB = metadataService.readManifest(groupB.getId());
        assertThat(rereadA.group().adoptedMetadata()).containsEntry("summary", summaryA);
        assertThat(rereadB.group().adoptedMetadata()).containsEntry("summary", summaryB);
        assertThat(metadataService.readCover(groupA.getId())).containsExactly(COVER_BYTES);
        assertThat(metadataService.readCover(groupB.getId())).containsExactly(newCoverB);
    }

    @Test @Order(4)
    void repeatedRestoreIsIdempotentAndNeverRollsBackNewerLibraryEdits() throws Exception {
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKeyOfA()).orElseThrow();
        long filesBefore = fileRepo.count();
        String newerSummary = "B-newer-than-manifest-" + UUID.randomUUID();
        metadataService.manualAdopt(groupB.getId(), Map.of("summary", newerSummary), List.of());

        var second = restoreService.restore(libBId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(second.errors()).isEmpty();

        // 不产生重复组/重复收藏；库内较新修改不被来源清单覆盖。
        List<CollectionGroup> groupsB = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libBId);
        assertThat(groupsB).hasSize(1);
        assertThat(fileRepo.count()).isEqualTo(filesBefore);
        CollectionGroup after = groupRepo.findById(groupB.getId()).orElseThrow();
        assertThat(after.getAdoptedMetadata().get("summary")).isEqualTo(newerSummary);
        assertThat(after.getFormalLocator()).isEqualTo(groupB.getFormalLocator());

        // A 的正式字节在整轮重复恢复后仍未被触碰。
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator)))
                .isEqualTo(aManifestShaBefore);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator)))
                .isEqualTo(aCoverShaBefore);

        // B 自己的正式位置可读且身份正确，淘汰保护不会误判为身份不匹配。
        MetadataLocationStore formal = storeFactory.formalStore(libraryRepo.findById(libBId).orElseThrow());
        CollectionManifest owned = codec.read(formal.read(after.getFormalLocator()));
        assertThat(owned.library().name()).isEqualTo(libraryRepo.findById(libBId).orElseThrow().getName());
        Map<String, Object> eviction = metadataService.evictCache(libBId);
        assertThat(eviction.get("protected")).isEqualTo(0);
    }

    private String groupKeyOfA() {
        return groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId).get(0).getGroupKey();
    }
}
