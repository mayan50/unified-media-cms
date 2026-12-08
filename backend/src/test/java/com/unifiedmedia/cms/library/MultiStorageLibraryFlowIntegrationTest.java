package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupDetail;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.*;
import com.unifiedmedia.cms.library.store.ControlledRemoteMetadataStore;
import com.unifiedmedia.cms.library.store.ControlledRemoteRegistry;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LocalMetadataCache;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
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
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/**
 * 首包 A 端到端：隔离一次性业务库 + 临时目录，真实本地 IO；
 * 受控远端仅用于证明仅缓存语义，不冒充真实网盘。不触碰主库/主服务/用户原件。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = MultiStorageLibraryFlowIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MultiStorageLibraryFlowIntegrationTest {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_library_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(MultiStorageLibraryFlowIntegrationTest::dropDb));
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
    }

    @TempDir static Path temp;
    static Path sourceRoot, targetRoot, moveSource, formalRootA, localMetaA;
    static Path sourceB, localMetaB, remoteRootB, remoteRootSwitch, copySource, copyTarget;
    static Path sourceC;

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired LibraryRestoreService restoreService;
    @Autowired CollectionQueryService queryService;
    @Autowired CollectionMetadataService metadataService;
    @Autowired LibraryStoreFactory storeFactory;
    @Autowired LibraryCacheCoordinator cacheCoordinator;
    @Autowired ControlledRemoteRegistry controlledRemoteRegistry;
    @Autowired com.unifiedmedia.cms.library.manifest.ManifestCodec codec;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired MediaLibraryDirectoryRepository directoryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionEntryRepository entryRepo;
    @Autowired CollectionFileRepository fileRepo;
    @Autowired AssetFileRepository assetFileRepo;
    @Autowired AssetRepository assetRepo;
    @Autowired AssetContentVersionRepository contentVersionRepo;
    @Autowired LibraryScanJobRepository jobRepo;
    @Autowired LibraryScanItemRepository itemRepo;
    @Autowired CollectionMetadataRevisionRepository revisionRepo;

    static UUID libA, libB, libC;
    static UUID sourceDirA, sourceDirB, sourceDirC;
    static StorageNode remoteNodeB, switchNode;
    static ControlledRemoteMetadataStore remoteB, remoteSwitch;
    static CollectionGroup zipGroup, pdfGroup, epubGroup, incompleteGroup;

    private StorageNode newLocalNode(String name, Path root) {
        return storageNodeRepo.save(StorageNode.builder().name(name).providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + root + "\"}").isReadonly(false).build());
    }

    private MediaLibraryDirectory dir(UUID libraryId, StorageNode node, Path root, String role) {
        return libraryService.addDirectory(libraryId, node.getId(), root.toString(), role, role + ":" + node.getName());
    }

    @Test @Order(1)
    void prepareLibrariesAndControlledRemote() throws Exception {
        sourceRoot = Files.createDirectories(temp.resolve("source-a"));
        targetRoot = Files.createDirectories(temp.resolve("target-a"));
        formalRootA = Files.createDirectories(temp.resolve("formal-a"));
        localMetaA = Files.createDirectories(temp.resolve("meta-a"));
        sourceB = Files.createDirectories(temp.resolve("source-b"));
        localMetaB = Files.createDirectories(temp.resolve("meta-b"));
        remoteRootB = Files.createDirectories(temp.resolve("remote-b"));
        remoteRootSwitch = Files.createDirectories(temp.resolve("remote-switch"));
        copySource = Files.createDirectories(temp.resolve("copy-source"));
        copyTarget = Files.createDirectories(temp.resolve("copy-target"));
        moveSource = Files.createDirectories(temp.resolve("move-source"));
        sourceC = Files.createDirectories(temp.resolve("source-c"));

        StorageNode sourceNode = newLocalNode("local-source-a", sourceRoot);
        StorageNode targetNode = newLocalNode("local-target-a", targetRoot);
        StorageNode formalNodeA = newLocalNode("local-formal-a", formalRootA);
        remoteNodeB = newLocalNode("controlled-remote-b", remoteRootB);
        switchNode = newLocalNode("controlled-remote-switch", remoteRootSwitch);
        StorageNode nodeB = newLocalNode("local-source-b", sourceB);
        StorageNode copySourceNode = newLocalNode("local-copy-source", copySource);
        StorageNode copyTargetNode = newLocalNode("local-copy-target", copyTarget);
        StorageNode nodeC = newLocalNode("local-source-c", sourceC);

        remoteB = new ControlledRemoteMetadataStore(remoteRootB);
        remoteSwitch = new ControlledRemoteMetadataStore(remoteRootSwitch);
        controlledRemoteRegistry.register(remoteNodeB.getId(), remoteB);
        controlledRemoteRegistry.register(switchNode.getId(), remoteSwitch);

        MediaLibrary a = libraryService.createLibrary("首包A-长期库", List.of("BOOK", "COMIC"),
                Map.of(LibraryEnums.SettingsKeys.DEFAULT_INGEST_MODE, "IN_PLACE"),
                LibraryEnums.Retention.LONG_TERM, formalNodeA.getId(), formalRootA.toString(),
                localMetaA.toString());
        libA = a.getId();
        sourceDirA = dir(libA, sourceNode, sourceRoot, LibraryEnums.DirectoryRole.SOURCE).getId();
        dir(libA, targetNode, targetRoot, LibraryEnums.DirectoryRole.TARGET);

        MediaLibrary b = libraryService.createLibrary("首包A-仅缓存库", List.of("BOOK"),
                Map.of(), LibraryEnums.Retention.CACHE_ONLY, remoteNodeB.getId(),
                remoteRootB.toString(), localMetaB.toString());
        libB = b.getId();
        sourceDirB = dir(libB, nodeB, sourceB, LibraryEnums.DirectoryRole.SOURCE).getId();

        MediaLibrary c = libraryService.createLibrary("首包A-隔离库C", List.of("BOOK"),
                Map.of(), LibraryEnums.Retention.LONG_TERM, formalNodeA.getId(),
                formalRootA.toString(), temp.resolve("meta-c").toString());
        libC = c.getId();
        sourceDirC = dir(libC, nodeC, sourceC, LibraryEnums.DirectoryRole.SOURCE).getId();
        dir(libA, copySourceNode, copySource, LibraryEnums.DirectoryRole.SOURCE);
        dir(libA, copyTargetNode, copyTarget, LibraryEnums.DirectoryRole.TARGET);

        assertThat(libraryService.listLibraries()).hasSize(3);
        // 仅缓存却不给正式位置必须被拒绝。
        assertThatThrownBy(() -> libraryService.createLibrary("bad", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.CACHE_ONLY, null, null, temp.resolve("bad").toString()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("正式资料位置");
    }

    @Test @Order(2)
    void inPlaceScanRegistersThreeComicGroupsAndNovels() {
        LibrarySampleBuilder.createThreeWayComic(sourceRoot);
        LibrarySampleBuilder.createIncompleteComic(sourceRoot);
        LibrarySampleBuilder.createNovels(sourceRoot);

        var job = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDirA, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat((int) job.getSummary().get("processed")).isEqualTo(75);
        assertThat((int) job.getSummary().get("skippedUnchanged")).isZero();

        List<CollectionGroup> groups = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA);
        zipGroup = groups.stream().filter(g -> g.getGroupKey().contains("50")).findFirst().orElseThrow();
        pdfGroup = groups.stream().filter(g -> g.getGroupKey().contains("10") && g.getGroupKey().contains("pdf")).findFirst().orElseThrow();
        epubGroup = groups.stream().filter(g -> g.getGroupKey().contains("epub")).findFirst().orElseThrow();
        incompleteGroup = groups.stream().filter(g -> g.getWorkKey().contains("incomplete") || g.getStatus().equals("PARTIAL")).findFirst().orElseThrow();

        assertThat(zipGroup.getOrganizationMode()).isEqualTo("CHAPTERS");
        assertThat(entryRepo.findByGroupIdOrderByPositionAsc(zipGroup.getId())).hasSize(50);
        assertThat(pdfGroup.getOrganizationMode()).isEqualTo("VOLUMES");
        assertThat(entryRepo.findByGroupIdOrderByPositionAsc(pdfGroup.getId())).hasSize(10);
        assertThat(epubGroup.getOrganizationMode()).isEqualTo("OMNIBUS");
        var epubEntries = entryRepo.findByGroupIdOrderByPositionAsc(epubGroup.getId());
        assertThat(epubEntries).hasSize(2);
        assertThat(epubEntries.get(0).getCoverage()).containsEntry("fascicle", "上");
        assertThat(epubEntries.get(1).getCoverage()).containsEntry("fascicle", "下");

        // 三组同属一个作品但彼此独立，不退化成单文件版本或附件。
        assertThat(groups.stream().filter(g -> g.getWorkKey().equals(zipGroup.getWorkKey())).count()).isEqualTo(3);
        assertThat(fileRepo.findByGroupIdOrderByPositionAsc(zipGroup.getId())).hasSize(50);
        assertThat(fileRepo.findByGroupIdOrderByPositionAsc(pdfGroup.getId())).hasSize(10);
        assertThat(fileRepo.findByGroupIdOrderByPositionAsc(epubGroup.getId())).hasSize(2);
        assertThat(assetFileRepo.count()).isEqualTo(75);
        // 旧单正文链路未被伪造：没有 AssetContentVersion。
        assertThat(contentVersionRepo.count()).isZero();

        // 差异保留：水印卷、未证实高清声明、缺卷 PARTIAL。
        var pdfEntries = entryRepo.findByGroupIdOrderByPositionAsc(pdfGroup.getId());
        assertThat(pdfEntries.get(6).getTraits()).containsEntry("watermark", true);
        var hdEntry = entryRepo.findByGroupIdOrderByPositionAsc(zipGroup.getId()).stream()
                .filter(e -> e.getTraits().containsKey("qualityClaim")).findFirst().orElseThrow();
        assertThat(hdEntry.getTraits()).containsEntry("qualityEvidence", false);
        assertThat(incompleteGroup.getStatus()).isEqualTo("PARTIAL");
        assertThat(entryRepo.countByGroupId(incompleteGroup.getId())).isEqualTo(9);

        // 单文件小说 SINGLE、系列小说 VOLUMES。
        var single = groups.stream().filter(g -> g.getOrganizationMode().equals("SINGLE")).findFirst().orElseThrow();
        assertThat(entryRepo.countByGroupId(single.getId())).isOne();
        var series = groups.stream().filter(g -> g.getTitle().contains("长河")).findFirst().orElseThrow();
        assertThat(series.getOrganizationMode()).isEqualTo("VOLUMES");
    }

    @Test @Order(3)
    void browseScopesByLibraryAndMediaType() {
        List<GroupSummary> all = queryService.browse(null, null);
        assertThat(all).isNotEmpty();
        List<GroupSummary> comics = queryService.browse(libA, "COMIC");
        // 同作品三载体同属 COMIC；纯 PDF 缺卷样本无漫画证据，保守留 BOOK，不凭扩展名臆测。
        assertThat(comics).allMatch(g -> g.mediaType().equals("COMIC")).hasSize(3);
        List<GroupSummary> books = queryService.browse(libA, "BOOK");
        assertThat(books).allMatch(g -> g.mediaType().equals("BOOK"))
                .anyMatch(g -> g.status().equals("PARTIAL"));
        assertThat(queryService.browse(libA, null)).hasSize(all.size());
        // 库 B/C 尚无资料时不串显 A 的组。
        assertThat(queryService.browse(libB, null)).isEmpty();

        GroupDetail detail = queryService.detail(zipGroup.getId());
        assertThat(detail.entries()).hasSize(50);
        assertThat(detail.looseFiles()).isEmpty();
        assertThat(detail.entries().get(0).files()).hasSize(1);
        assertThat(detail.syncState()).isEqualTo("SYNCED");
        assertThat(detail.cachePresent()).isTrue();
    }

    @Test @Order(4)
    void locksIsolateAdoptionAcrossGroupsAndLibraries() {
        // 组级锁：自动采用不得覆盖 title；另一同作品组不受影响。
        metadataService.lockFields(pdfGroup.getId(), List.of("title"), false);
        var skipped = metadataService.automatedAdopt(pdfGroup.getId(),
                Map.of("title", "错误自动标题", "summary", "PDF版简介"),
                Map.of("source", "unit-test-scraper"));
        @SuppressWarnings("unchecked")
        List<String> skippedFields = (List<String>) skipped.get("lockedSkipped");
        assertThat(skippedFields).contains("title");
        var pdfDetail = queryService.detail(pdfGroup.getId());
        assertThat(pdfDetail.adoptedMetadata()).doesNotContainKey("title");
        assertThat(pdfDetail.adoptedMetadata()).containsEntry("summary", "PDF版简介");
        assertThat(pdfDetail.sourceSnapshot()).containsEntry("source", "unit-test-scraper");

        // 人工采用可以显式改 title 并加锁。
        metadataService.manualAdopt(pdfGroup.getId(),
                Map.of("title", "星海游侠（10卷黑白PDF）"), List.of("title"));
        assertThat(queryService.detail(pdfGroup.getId()).adoptedMetadata())
                .containsEntry("title", "星海游侠（10卷黑白PDF）");

        // 同作品另一组的资料与锁完全独立。
        assertThat(queryService.detail(zipGroup.getId()).adoptedMetadata()).doesNotContainKey("title");
        assertThat(queryService.detail(zipGroup.getId()).lockedFields()).doesNotContain("title");
    }

    @Test @Order(5)
    void rescanIsIdempotentAndNewVolumeOnlySupplementsGroup() {
        var second = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDirA, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat(second.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat((int) second.getSummary().get("skippedUnchanged")).isEqualTo(75);
        assertThat((int) second.getSummary().get("processed")).isZero();
        assertThat(groupRepo.count()).isEqualTo(queryService.browse(libA, null).size());
        assertThat(assetFileRepo.count()).isEqualTo(75);

        // 补第 11 卷：只补对应组，不重建整组、不新增版本组。
        LibrarySampleBuilder.writeSimplePdf(sourceRoot.resolve("星海游侠/10卷PDF/第11卷.pdf"), "第11卷新增");
        var third = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDirA, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat((int) third.getSummary().get("processed")).isOne();
        assertThat((int) third.getSummary().get("skippedUnchanged")).isEqualTo(75);
        assertThat(entryRepo.countByGroupId(pdfGroup.getId())).isEqualTo(11);
        assertThat(fileRepo.countByGroupId(pdfGroup.getId())).isEqualTo(11);
        assertThat(groupRepo.findByLibraryIdAndGroupKey(libA, pdfGroup.getGroupKey())).isPresent();
    }

    @Test @Order(6)
    void manifestRoundTripAndLongTermEvictionReread() {
        CollectionManifest manifest = metadataService.readManifest(pdfGroup.getId());
        assertThat(manifest.group().groupKey()).isEqualTo(pdfGroup.getGroupKey());
        assertThat(manifest.entries()).hasSize(11);
        // 正式位置真实落盘，缓存是另一份可淘汰副本。
        MediaLibrary libraryA = libraryRepo.findById(libA).orElseThrow();
        String rel = LibraryKeys.manifestRelativePath(libraryA.getId(), libraryA.getName(),
                pdfGroup.getWorkKey(), pdfGroup.getGroupKey());
        assertThat(Files.exists(formalRootA.resolve(rel))).isTrue();
        LocalMetadataCache cache = storeFactory.cache(libraryRepo.findById(libA).orElseThrow());
        assertThat(cache.isCached(rel)).isTrue();

        // 封面同样正式保存并可淘汰回读。
        byte[] cover = "fake-jpeg-bytes".getBytes();
        metadataService.storeCover(pdfGroup.getId(), cover, "jpg");
        var eviction = metadataService.evictCache(libA);
        assertThat((int) eviction.get("evicted")).isGreaterThan(0);
        assertThat(cache.isCached(rel)).isFalse();
        assertThat(Files.exists(formalRootA.resolve(rel))).isTrue();

        // 淘汰后回读：从正式位置重建缓存，人工修改仍在。
        CollectionManifest reread = metadataService.readManifest(pdfGroup.getId());
        assertThat(reread.group().adoptedMetadata()).containsEntry("title", "星海游侠（10卷黑白PDF）");
        assertThat(cache.isCached(rel)).isTrue();
        byte[] coverBack = metadataService.readCover(pdfGroup.getId());
        assertThat(coverBack).containsExactly(cover);
    }

    @Test @Order(7)
    void cacheOnlyOfflinePendingProtectionAndReread() throws Exception {
        Files.writeString(sourceB.resolve("孤岛回响.txt"), "仅缓存库的单本小说。\n");
        var job = LibraryScanTestSupport.runScan(jobService, scanJobs, libB, sourceDirB, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        CollectionGroup bGroup = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libB).get(0);
        MediaLibrary libraryB = libraryRepo.findById(libB).orElseThrow();
        String rel = LibraryKeys.manifestRelativePath(libraryB.getId(), libraryB.getName(),
                bGroup.getWorkKey(), bGroup.getGroupKey());
        assertThat(Files.exists(remoteRootB.resolve(rel))).isTrue();

        // 远端离线：人工修改转为持久待同步，绝不假报成功。
        remoteB.setOnline(false);
        var pending = metadataService.manualAdopt(bGroup.getId(), Map.of("summary", "离线期间的人工简介"), List.of());
        assertThat(pending.get("syncState")).isEqualTo("PENDING_SYNC");
        bGroup = groupRepo.findById(bGroup.getId()).orElseThrow();
        final UUID bGroupId = bGroup.getId();
        assertThat(bGroup.getSyncState()).isEqualTo("PENDING_SYNC");
        assertThat(revisionRepo.existsByGroupIdAndState(bGroupId, "PENDING")).isTrue();

        // 未同步保护：淘汰跳过该组，缓存保留。
        var eviction = metadataService.evictCache(libB);
        assertThat((int) eviction.get("protected")).isOne();
        assertThat(storeFactory.cache(libraryRepo.findById(libB).orElseThrow()).isCached(rel)).isTrue();

        // 离线且未缓存时明确报错，不伪装空资料。
        storeFactory.cache(libraryRepo.findById(libB).orElseThrow()).evict(rel);
        assertThatThrownBy(() -> metadataService.readManifest(bGroupId))
                .isInstanceOf(MetadataUnavailableException.class).hasMessageContaining("不可用");

        // 恢复在线：待同步写回正式位置，随后淘汰可正常回读。
        remoteB.setOnline(true);
        var synced = metadataService.syncManifest(bGroupId);
        assertThat(synced.get("syncState")).isEqualTo("SYNCED");
        assertThat(codec.asUtf8(Files.readAllBytes(remoteRootB.resolve(rel)))).contains("离线期间的人工简介");
        metadataService.evictCache(libB);
        assertThat(metadataService.readManifest(bGroupId).group().adoptedMetadata())
                .containsEntry("summary", "离线期间的人工简介");
    }

    @Test @Order(8)
    void policySwitchFailureKeepsOldStateThenSucceeds() throws Exception {
        MediaLibrary before = libraryRepo.findById(libB).orElseThrow();
        remoteSwitch.setWriteProbeFails(true);
        assertThatThrownBy(() -> metadataService.switchRetentionPolicy(libB,
                LibraryEnums.Retention.CACHE_ONLY, switchNode.getId(), remoteRootSwitch.toString()))
                .isInstanceOf(IllegalStateException.class);
        MediaLibrary unchanged = libraryRepo.findById(libB).orElseThrow();
        assertThat(unchanged.getFormalMetadataNodeId()).isEqualTo(before.getFormalMetadataNodeId());
        assertThat(unchanged.getFormalMetadataRoot()).isEqualTo(before.getFormalMetadataRoot());

        // 探测恢复后切换成功；正式位置变更只影响后续写入：
        // 既有清单不复制到新位置、仍从原位置读取，组被固定到原位置（不因库级配置漂移改指）。
        remoteSwitch.setWriteProbeFails(false);
        MediaLibrary switched = metadataService.switchRetentionPolicy(libA,
                LibraryEnums.Retention.CACHE_ONLY, switchNode.getId(), remoteRootSwitch.toString());
        assertThat(switched.getMetadataRetention()).isEqualTo("CACHE_ONLY");
        assertThat(Files.walk(remoteRootSwitch).filter(Files::isRegularFile).findAny()).isEmpty();
        CollectionGroup any = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA).get(0);
        CollectionGroup reloaded = groupRepo.findById(any.getId()).orElseThrow();
        assertThat(reloaded.isFormalLocationPinned()).isTrue();
        assertThat(reloaded.getFormalMetadataRoot()).isEqualTo(formalRootA.toString());
        assertThat(reloaded.getFormalStorageNodeId()).isNotNull();
        assertThat(metadataService.readManifest(any.getId()).group().groupKey()).isEqualTo(any.getGroupKey());
    }

    @Test @Order(9)
    void copyModeAvoidsOverwriteAndMoveRemovesVerifiedSource() throws Exception {
        Files.writeString(copySource.resolve("短篇.txt"), "原始内容 v1\n");
        // 登记侧会把 LOCAL 根规范化为 canonical 路径（/var -> /private/var），比较侧保持一致。
        String copySourceCanonical = copySource.toRealPath().toString();
        String copyTargetCanonical = copyTarget.toRealPath().toString();
        var sourceDir = directoryRepo.findByLibraryIdAndRole(libA, LibraryEnums.DirectoryRole.SOURCE).stream()
                .filter(d -> d.getRootPath().equals(copySourceCanonical)).findFirst().orElseThrow();
        var targetDir = directoryRepo.findByLibraryIdAndRole(libA, LibraryEnums.DirectoryRole.TARGET).stream()
                .filter(d -> d.getRootPath().equals(copyTargetCanonical)).findFirst().orElseThrow();

        var copyJob = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDir.getId(), targetDir.getId(), LibraryEnums.IngestMode.COPY, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(copyJob.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        Path landed = Files.walk(copyTarget).filter(p -> p.getFileName().toString().endsWith(".txt")).findFirst().orElseThrow();
        assertThat(Files.exists(copySource.resolve("短篇.txt"))).isTrue();
        String firstHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(landed);

        // 同名不同内容：自动避让，不覆盖。
        Files.writeString(copySource.resolve("短篇.txt"), "完全不同的内容 v2\n");
        LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDir.getId(), targetDir.getId(), LibraryEnums.IngestMode.COPY, LibraryEnums.ScanTrigger.RESCAN);
        List<Path> txts = Files.walk(copyTarget).filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().contains("短篇")).toList();
        assertThat(txts).hasSize(2);
        assertThat(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(landed)).isEqualTo(firstHash);

        // MOVE：目标 hash 验证后才清来源。
        Path moveFile = Files.createDirectories(moveSource.resolve("移动组")).resolve("一册.txt");
        Files.writeString(moveFile, "移动归档内容\n");
        var moveSourceDir = libraryService.addDirectory(libA,
                storageNodeRepo.findByName("local-source-a").orElseThrow().getId(),
                moveSource.toString(), LibraryEnums.DirectoryRole.SOURCE, "move-source");
        var moveJob = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, moveSourceDir.getId(), targetDir.getId(), LibraryEnums.IngestMode.MOVE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(moveJob.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(Files.exists(moveFile)).isFalse();
        assertThat(Files.walk(copyTarget).anyMatch(p -> p.getFileName().toString().equals("一册.txt"))).isTrue();

        // MOVE 失败现场：只读来源无法清理原件时，目标保留、来源保留；整单 0 成功应判 FAILED，绝不假报完成。
        // （部分成功的 PARTIAL 语义已由缺卷场景覆盖。）
        Path readonlyRoot = Files.createDirectories(temp.resolve("readonly-source"));
        Path readonlyFile = Files.writeString(readonlyRoot.resolve("只读原件.txt"), "受保护原件\n");
        StorageNode readonlyNode = storageNodeRepo.save(StorageNode.builder().name("local-readonly")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + readonlyRoot + "\"}")
                .isReadonly(true).build());
        var readonlyDir = libraryService.addDirectory(libA, readonlyNode.getId(),
                readonlyRoot.toString(), LibraryEnums.DirectoryRole.SOURCE, "readonly");
        var failedMove = LibraryScanTestSupport.runScan(jobService, scanJobs, libA, readonlyDir.getId(), targetDir.getId(), LibraryEnums.IngestMode.MOVE,
                LibraryEnums.ScanTrigger.MANUAL);
        assertThat(failedMove.getStatus()).isEqualTo(LibraryEnums.ScanStatus.FAILED);
        assertThat(Files.exists(readonlyFile)).isTrue();
        assertThat(Files.walk(copyTarget).filter(Files::isRegularFile)
                .anyMatch(p -> p.getFileName().toString().equals("只读原件.txt"))).isTrue();
        var failedItem = itemRepo.findByJobIdOrderByRelativePathAsc(failedMove.getId()).stream()
                .filter(i -> i.getState().equals(LibraryEnums.ScanItemState.FAILED)).findFirst().orElseThrow();
        assertThat(failedItem.getError()).contains("来源清理未完成");
    }

    @Test @Order(10)
    void crossLibrarySameNameContentStaysIsolated() {
        LibrarySampleBuilder.createSameNameDifferentContent(sourceRoot.resolve("隔离对照X"), sourceC);
        LibraryScanTestSupport.runScan(jobService, scanJobs, libC, sourceDirC, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        // 给库 C 再建一份同名目录（库 A 侧）。
        Path other = sourceRoot.resolve("隔离对照X");
        var sourceDirAExtra = libraryService.addDirectory(libA,
                storageNodeRepo.findByName("local-source-a").orElseThrow().getId(),
                other.toString(), LibraryEnums.DirectoryRole.SOURCE, "iso-a");
        LibraryScanTestSupport.runScan(jobService, scanJobs, libA, sourceDirAExtra.getId(), null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);

        var cGroups = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libC);
        // A4 后作品归属跟随内嵌题名而非目录名，跨库隔离断言改为按登记物理位置选组，不绑定具体命名口径。
        var aGroups = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA).stream()
                .filter(g -> fileRepo.findByGroupIdOrderByPositionAsc(g.getId()).stream()
                        .map(CollectionFile::getAssetFileId)
                        .map(assetFileRepo::findById)
                        .filter(Optional::isPresent).map(Optional::get)
                        .anyMatch(af -> af.getRemotePath() != null && af.getRemotePath().contains("隔离对照X")))
                .toList();
        assertThat(cGroups).hasSize(1);
        assertThat(aGroups).isNotEmpty();
        CollectionGroup cGroup = cGroups.get(0);
        metadataService.manualAdopt(cGroup.getId(), Map.of("summary", "只属于库C的简介"), List.of());
        for (CollectionGroup g : aGroups) {
            assertThat(queryService.detail(g.getId()).adoptedMetadata()).doesNotContainKey("summary");
        }
        // 物理文件字节不同，各自登记为不同 AssetFile。
        long distinctHashes = fileRepo.findByGroupIdOrderByPositionAsc(cGroup.getId()).stream()
                .map(CollectionFile::getContentSha256).distinct().count();
        assertThat(distinctHashes).isOne();
    }

    @Test @Order(11)
    void oldBookTablesRemainUntouchedAndJobsAreAuditable() {
        assertThat(contentVersionRepo.count()).isZero();
        assertThat(assetRepo.findAll()).allMatch(a -> a.getSelectedContentVersionId() == null);
        List<LibraryScanJob> allJobs = jobRepo.findAll();
        assertThat(allJobs).isNotEmpty();
        for (LibraryScanJob j : allJobs) {
            long pending = itemRepo.countByJobIdAndState(j.getId(), LibraryEnums.ScanItemState.PENDING);
            assertThat(pending).isZero();
        }
    }

    @Test @Order(12)
    void staleReaderCannotResurrectEvictedCacheAndFirstRereadReportsFormal() {
        // S1 补（淘汰/回填并发）：浏览器用例 rl-library-scrape-simulated 第 83 行反例的服务侧确定性复刻。
        CollectionGroup cGroup = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libC).get(0);
        MediaLibrary library = libraryRepo.findById(libC).orElseThrow();
        String rel = LibraryKeys.manifestRelativePath(library.getId(), library.getName(),
                cGroup.getWorkKey(), cGroup.getGroupKey());
        LocalMetadataCache cache = storeFactory.cache(library);
        var formal = storeFactory.formalStore(library);
        assertThat(cache.isCached(rel)).isTrue();

        // 请求入口先快照世代（模拟详情请求在耗时 hash 核验前进入，淘汰在核验期间发生）。
        long staleEpoch = cacheCoordinator.snapshot(libC);
        var eviction = metadataService.evictCache(libC);
        assertThat((int) eviction.get("evicted")).isGreaterThan(0);
        assertThat(cache.isCached(rel)).isFalse();

        // 陈旧读者在淘汰完成后才走到回填：世代门控必须丢弃，缓存不得复活。
        cacheCoordinator.backfill(cache, libC, staleEpoch, rel, formal.read(rel));
        assertThat(cache.isCached(rel)).isFalse();

        // 淘汰后首次详情如实报告正式位置回读，绝不把被淘汰的缓存伪装成 CACHE。
        GroupDetail first = queryService.detail(cGroup.getId());
        assertThat(first.metadataReadSource()).isEqualTo("FORMAL");
        assertThat(first.cachePresent()).isFalse();
        assertThat(first.manifestReadMatchesDb()).isTrue();

        // 新世代读者完成回填后，下一次详情命中缓存且指纹仍与数据库一致。
        GroupDetail second = queryService.detail(cGroup.getId());
        assertThat(second.metadataReadSource()).isEqualTo("CACHE");
        assertThat(second.cachePresent()).isTrue();
        assertThat(second.manifestReadMatchesDb()).isTrue();
    }
}
