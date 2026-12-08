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
import com.unifiedmedia.cms.library.store.LocalMetadataLocationStore;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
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
 * 四轮返工（Spec P1）回归：本库正式清单仍在、数据库组行需要重建时，恢复必须整份采用同一份
 * 可信清单——资料、修订、字段锁、封面、条目全部来自本库正式副本，严禁“B 清单 SHA＋A 旧资料”的混用，
 * 也不能靠目录枚举顺序静默决定冲突；身份不匹配或损坏必须显式失败。
 * <p>
 * 真实 PG 一次性库＋真实本地文件 IO，无外部服务、无真实云盘。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryRestoreManifestConsistencyRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryRestoreManifestConsistencyRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_restore_consistency_" + UUID.randomUUID().toString().replace("-", "").substring(10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryRestoreManifestConsistencyRegressionIT::dropDb));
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
    static Path sharedFormalRoot, sourceRoot, metaA, metaB, metaC;
    static final String NODE_NAME = "c4-local-node";
    static final String WORK_FOLDER = "一致性作品";
    static final String OLD_A_SUMMARY = "old-A-summary-" + UUID.randomUUID();
    static final String NEWER_B_SUMMARY = "newer-B-summary-" + UUID.randomUUID();
    static final String POST_RESTORE_SUMMARY = "post-restore-summary-" + UUID.randomUUID();
    static final byte[] COVER_A = ("cover-a-" + UUID.randomUUID()).getBytes();
    static final byte[] COVER_B = ("cover-b-" + UUID.randomUUID()).getBytes();

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionMetadataService metadataService;
    @Autowired LibraryRestoreService restoreService;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired ManifestCodec codec;
    @Autowired NamedParameterJdbcTemplate jdbc;

    static UUID libAId, libBId, libCId, dirAId;
    static String groupKey;
    static String aManifestLocator, aCoverLocator, aManifestSha, aCoverSha;
    static String bLocator, bCoverLocator, bSha;
    static int bRevision;
    static CollectionManifest bManifestSnapshot;
    static String cLocator;
    static byte[] cValidManifestBytes;

    @Test @Order(1)
    void libraryAImportsAndBecomesTheOldSourceManifest() throws Exception {
        sharedFormalRoot = Files.createDirectories(temp.resolve("c4-shared-formal"));
        sourceRoot = Files.createDirectories(temp.resolve("c4-source"));
        metaA = Files.createDirectories(temp.resolve("c4-meta-a"));
        metaB = Files.createDirectories(temp.resolve("c4-meta-b"));
        metaC = Files.createDirectories(temp.resolve("c4-meta-c"));

        StorageNode formalNode = storageNodeRepo.save(StorageNode.builder().name("c4-formal")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + sharedFormalRoot + "\"}").build());
        StorageNode sourceNode = storageNodeRepo.save(StorageNode.builder().name(NODE_NAME)
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + sourceRoot + "\"}").isReadonly(false).build());

        MediaLibrary libA = libraryService.createLibrary("C4-A来源库-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                sharedFormalRoot.toString(), metaA.toString());
        libAId = libA.getId();
        Path work = Files.createDirectories(sourceRoot.resolve(WORK_FOLDER));
        Files.writeString(work.resolve("正文一.txt"), WORK_FOLDER + "\n正文一。\n");
        Files.writeString(work.resolve("正文二.txt"), WORK_FOLDER + "\n正文二。\n");
        dirAId = libraryService.addDirectory(libAId, sourceNode.getId(), sourceRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src").getId();

        var scan = LibraryScanTestSupport.runScan(jobService, scanJobs, libAId, dirAId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(scan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        List<CollectionGroup> groupsA = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libAId);
        assertThat(groupsA).hasSize(1);
        groupKey = groupsA.get(0).getGroupKey();

        CollectionGroup groupA = groupsA.get(0);
        metadataService.manualAdopt(groupA.getId(),
                Map.of("summary", OLD_A_SUMMARY, "title", "A 人工题名"), List.of("title"));
        metadataService.storeCover(groupA.getId(), COVER_A, "jpg");
        groupA = groupRepo.findById(groupA.getId()).orElseThrow();
        aManifestLocator = groupA.getFormalLocator();
        aCoverLocator = (String) groupA.getAdoptedMetadata().get("coverRelativePath");
        aManifestSha = DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator));
        aCoverSha = DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator));
    }

    @Test @Order(2)
    void libraryBRestoresThenBecomesTheNewerOwnedManifest() throws Exception {
        StorageNode formalNode = storageNodeRepo.findByName("c4-formal").orElseThrow();
        MediaLibrary libB = libraryService.createLibrary("C4-B恢复库-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                sharedFormalRoot.toString(), metaB.toString());
        libBId = libB.getId();

        var first = restoreService.restore(libBId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(first.errors()).isEmpty();
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKey).orElseThrow();
        assertThat(groupB.getAdoptedMetadata().get("summary")).isEqualTo(OLD_A_SUMMARY);
        assertThat(groupB.getFormalLocator()).contains(LibraryKeys.libraryNamespace(libBId, libB.getName()));
        assertThat(groupB.getFormalLocator()).isNotEqualTo(aManifestLocator);

        // B 随后产生更新的人工资料、字段锁与独立封面，正式清单成为本库较新副本。
        metadataService.manualAdopt(groupB.getId(),
                Map.of("summary", NEWER_B_SUMMARY), List.of("summary"));
        metadataService.storeCover(groupB.getId(), COVER_B, "png");
        groupB = groupRepo.findById(groupB.getId()).orElseThrow();
        bLocator = groupB.getFormalLocator();
        bSha = groupB.getManifestSha256();
        bRevision = groupB.getMetadataRevision();
        bCoverLocator = (String) groupB.getAdoptedMetadata().get("coverRelativePath");
        bManifestSnapshot = codec.read(
                java.nio.file.Files.readAllBytes(sharedFormalRoot.resolve(bLocator)));
        assertThat(bManifestSnapshot.library().name()).isEqualTo(libB.getName());
        assertThat(bManifestSnapshot.group().adoptedMetadata()).containsEntry("summary", NEWER_B_SUMMARY);
        assertThat(bManifestSnapshot.group().lockedFields()).contains("title", "summary");
        assertThat(bManifestSnapshot.group().cover()).isNotNull();
        assertThat(bManifestSnapshot.entries()).hasSize(2);

        // 关键前置：共享根按路径枚举时 A 的旧清单先于 B 的本库清单（旧缺陷即依赖该顺序静默混用）。
        List<String> manifests = new LocalMetadataLocationStore(sharedFormalRoot).list("").stream()
                .filter(p -> p.endsWith(".manifest.json")).sorted().toList();
        assertThat(manifests.indexOf(aManifestLocator)).isGreaterThanOrEqualTo(0);
        assertThat(manifests.indexOf(bLocator)).isGreaterThan(manifests.indexOf(aManifestLocator));
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator))).isEqualTo(aManifestSha);
    }

    @Test @Order(3)
    void bDatabaseRowsAreLostWhileFormalFilesSurvive() throws Exception {
        eraseLibraryRows(libBId);
        assertThat(groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libBId)).isEmpty();

        assertThat(Files.exists(sharedFormalRoot.resolve(bLocator))).isTrue();
        assertThat(Files.exists(sharedFormalRoot.resolve(bCoverLocator))).isTrue();
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(bLocator))).isEqualTo(bSha);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator))).isEqualTo(aManifestSha);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator))).isEqualTo(aCoverSha);
    }

    @Test @Order(4)
    void reRestoreRebuildsBEntirelyFromItsOwnedManifestWithoutMixingOldAData() throws Exception {
        var report = restoreService.restore(libBId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(report.errors()).isEmpty();

        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKey).orElseThrow();
        // 核心反例：旧实现恢复成 A 旧资料却登记 B 新清单的 SHA。
        assertThat(groupB.getAdoptedMetadata().get("summary")).isEqualTo(NEWER_B_SUMMARY);
        assertThat(groupB.getFormalLocator()).isEqualTo(bLocator);
        assertThat(groupB.getManifestSha256()).isEqualTo(bSha);
        assertThat(groupB.getMetadataRevision()).isEqualTo(bRevision);
        assertThat(groupB.getLockedFields()).contains("title", "summary");
        assertThat(metadataService.readCover(groupB.getId())).containsExactly(COVER_B);
        assertThat(groupB.getAdoptedMetadata().get("coverRelativePath")).isEqualTo(bCoverLocator);

        // 数据库与正式清单逐字段一致：资料、修订、锁、条目数量与定位。
        CollectionManifest formal = codec.read(Files.readAllBytes(sharedFormalRoot.resolve(bLocator)));
        assertThat(groupB.getAdoptedMetadata()).isEqualTo(formal.group().adoptedMetadata());
        assertThat(groupB.getMetadataRevision()).isEqualTo(formal.group().revision());
        assertThat(groupB.getLockedFields()).isEqualTo(formal.group().lockedFields());
        assertThat(groupB.getSourceSnapshot()).containsEntry("restoredFromManifestLocator", aManifestLocator);

        var entries = groupRepo.findById(groupB.getId()).orElseThrow().getId();
        Integer dbEntries = jdbc.queryForObject(
                "select count(*) from collection_entries where group_id = :groupId",
                Map.of("groupId", entries), Integer.class);
        Integer dbFiles = jdbc.queryForObject(
                "select count(*) from collection_files where group_id = :groupId",
                Map.of("groupId", entries), Integer.class);
        int portableFiles = formal.entries().stream().mapToInt(e -> e.files() == null ? 0 : e.files().size()).sum()
                + (formal.groupFiles() == null ? 0 : formal.groupFiles().size());
        assertThat(dbEntries).isEqualTo(formal.entries().size());
        assertThat(dbFiles).isEqualTo(portableFiles);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(bLocator))).isEqualTo(bSha);

        // A 库全程不被触碰。
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator))).isEqualTo(aManifestSha);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator))).isEqualTo(aCoverSha);
        CollectionGroup groupA = groupRepo.findByLibraryIdAndGroupKey(libAId, groupKey).orElseThrow();
        assertThat(groupA.getAdoptedMetadata().get("summary")).isEqualTo(OLD_A_SUMMARY);
    }

    @Test @Order(5)
    void postRestoreEditEvictAndRepeatRestoreKeepNewerDataAndFullRelations() throws Exception {
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKey).orElseThrow();
        long filesBefore = jdbc.queryForObject(
                "select count(*) from collection_files where group_id = :groupId",
                Map.of("groupId", groupB.getId()), Long.class);

        metadataService.manualAdopt(groupB.getId(), Map.of("summary", POST_RESTORE_SUMMARY), List.of());
        CollectionManifest updated = metadataService.readManifest(groupB.getId());
        assertThat(updated.group().adoptedMetadata()).containsEntry("summary", POST_RESTORE_SUMMARY);

        metadataService.evictCache(libBId);
        CollectionManifest reread = metadataService.readManifest(groupB.getId());
        assertThat(reread.group().adoptedMetadata()).containsEntry("summary", POST_RESTORE_SUMMARY);
        assertThat(metadataService.readCover(groupB.getId())).containsExactly(COVER_B);

        var repeat = restoreService.restore(libBId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(repeat.errors()).isEmpty();
        List<CollectionGroup> groupsB = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libBId);
        assertThat(groupsB).hasSize(1);
        CollectionGroup after = groupsB.get(0);
        assertThat(after.getAdoptedMetadata().get("summary")).isEqualTo(POST_RESTORE_SUMMARY);
        long filesAfter = jdbc.queryForObject(
                "select count(*) from collection_files where group_id = :groupId",
                Map.of("groupId", after.getId()), Long.class);
        assertThat(filesAfter).isEqualTo(filesBefore);
        Integer entries = jdbc.queryForObject(
                "select count(*) from collection_entries where group_id = :groupId",
                Map.of("groupId", after.getId()), Integer.class);
        assertThat(entries).isEqualTo(2);

        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator))).isEqualTo(aManifestSha);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator))).isEqualTo(aCoverSha);
    }

    @Test @Order(6)
    void corruptManifestForeignIdentityAndCoverTamperAreExplicitConflicts() throws Exception {
        StorageNode formalNode = storageNodeRepo.findByName("c4-formal").orElseThrow();
        MediaLibrary libC = libraryService.createLibrary("C4-C冲突库-" + UUID.randomUUID(),
                List.of("BOOK"), Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                sharedFormalRoot.toString(), metaC.toString());
        libCId = libC.getId();
        var first = restoreService.restore(libCId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(first.errors()).isEmpty();
        CollectionGroup groupC = groupRepo.findByLibraryIdAndGroupKey(libCId, groupKey).orElseThrow();
        cLocator = groupC.getFormalLocator();
        cValidManifestBytes = Files.readAllBytes(sharedFormalRoot.resolve(cLocator));
        CollectionManifest valid = codec.read(cValidManifestBytes);
        String coverRel = valid.group().cover().relativePath();
        byte[] validCover = Files.readAllBytes(sharedFormalRoot.resolve(coverRel));

        // 6a 清单损坏：显式失败，不允许回退用 A 旧资料静默建组。
        eraseLibraryRows(libCId);
        Files.writeString(sharedFormalRoot.resolve(cLocator), "broken-json-not-a-manifest{");
        var corrupt = restoreService.restore(libCId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(corrupt.errors()).isNotEmpty();
        assertThat(String.join("|", corrupt.errors())).containsAnyOf("损坏", "冲突", "反序列化", "不受支持");
        assertThat(groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libCId)).isEmpty();

        // 6b 封面被篡改：清单可读但正式副本有效性校验失败，同样显式冲突。
        Files.write(sharedFormalRoot.resolve(cLocator), cValidManifestBytes);
        eraseLibraryRows(libCId);
        Files.write(sharedFormalRoot.resolve(coverRel), "tampered-cover".getBytes());
        var coverConflict = restoreService.restore(libCId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(coverConflict.errors()).isNotEmpty();
        assertThat(String.join("|", coverConflict.errors())).contains("封面");
        assertThat(groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libCId)).isEmpty();

        // 6c 外库身份：本库 locator 上躺着其他库身份的清单，拒绝混用。
        Files.write(sharedFormalRoot.resolve(coverRel), validCover);
        eraseLibraryRows(libCId);
        CollectionManifest foreign = new CollectionManifest(valid.kind(), valid.manifestVersion(),
                valid.exportedAt(),
                new CollectionManifest.LibraryPortable("foreign-library-not-c", valid.library().allowedMediaTypes()),
                valid.group(), valid.entries(), valid.groupFiles());
        Files.write(sharedFormalRoot.resolve(cLocator), codec.write(foreign));
        var identityConflict = restoreService.restore(libCId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(identityConflict.errors()).isNotEmpty();
        assertThat(String.join("|", identityConflict.errors())).contains("身份");
        assertThat(groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libCId)).isEmpty();

        // 恢复有效字节后重建成功，证明冲突期间没有污染正式位置或其他库。
        Files.write(sharedFormalRoot.resolve(cLocator), cValidManifestBytes);
        var recovered = restoreService.restore(libCId,
                List.of(new LibraryRestoreService.MediaAnchor(NODE_NAME, sourceRoot.toString())));
        assertThat(recovered.errors()).isEmpty();
        CollectionGroup groupAgain = groupRepo.findByLibraryIdAndGroupKey(libCId, groupKey).orElseThrow();
        assertThat(groupAgain.getAdoptedMetadata().get("summary")).isEqualTo(OLD_A_SUMMARY);

        // A/B 在整轮冲突演练后保持各自资料与字节。
        CollectionGroup groupB = groupRepo.findByLibraryIdAndGroupKey(libBId, groupKey).orElseThrow();
        assertThat(groupB.getAdoptedMetadata().get("summary")).isEqualTo(POST_RESTORE_SUMMARY);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aManifestLocator))).isEqualTo(aManifestSha);
        assertThat(DigestUtil.computeContentHash(sharedFormalRoot.resolve(aCoverLocator))).isEqualTo(aCoverSha);
    }

    /** 模拟“正式文件仍在、数据库组行丢失”：删组行（级联条目/收藏/修订）并清理其资产行。 */
    private void eraseLibraryRows(UUID libraryId) {
        Map<String, Object> byLibrary = Map.of("libraryId", libraryId);
        List<UUID> assetIds = jdbc.queryForList(
                "select asset_id from collection_groups where library_id = :libraryId", byLibrary, UUID.class);
        jdbc.update("delete from collection_groups where library_id = :libraryId", byLibrary); // 级联 entries/files/revisions
        if (!assetIds.isEmpty()) {
            Map<String, Object> byAssets = Map.of("ids", assetIds);
            jdbc.update("delete from asset_files where asset_id in (:ids)", byAssets);
            jdbc.update("delete from assets where id in (:ids)", byAssets);
        }
    }
}
