package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryRestoreService;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import com.unifiedmedia.cms.library.store.ControlledRemoteMetadataStore;
import com.unifiedmedia.cms.library.store.ControlledRemoteRegistry;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 空业务库恢复：上下文 A 在 db_a 建立仅缓存库并把正式资料写入独立正式目录；
 * 上下文 B 连接另一个空库 db_b（Flyway 全新迁移），只凭正式资料重建作品/版本组/顺序/锁/人工资料。
 * 所有行 ID 在 B 重新生成，证明可携带身份不依赖原库 ID；不清理、不触碰主库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryRestoreAcrossDatabasesIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryRestoreAcrossDatabasesIntegrationTest {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDbs(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_A = "ms_restore_a_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    private static final String DB_B = "ms_restore_b_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_A);
            st.execute("CREATE DATABASE " + DB_B);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryRestoreAcrossDatabasesIntegrationTest::dropDbs));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    static void dropDbs() {
        for (String name : List.of(DB_A, DB_B)) {
            try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
                 Statement st = c.createStatement()) {
                st.execute("DROP DATABASE IF EXISTS " + name);
            } catch (Exception ignored) { }
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_A));
        r.add("spring.datasource.username", () -> ADMIN_USER);
        r.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.library.cache.root", () -> java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_A).toString());
    }

    @TempDir static Path temp;
    static Path mediaRoot, formalRoot, sourceRoot, metaA, metaB, emptyAnchor;
    static Path plugins;

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionMetadataService metadataService;
    @Autowired ControlledRemoteRegistry controlledRemoteRegistry;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired MediaLibraryDirectoryRepository directoryRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionEntryRepository entryRepo;
    @Autowired CollectionFileRepository fileRepo;

    static UUID libraryAId;
    static final String MEDIA_NODE_NAME = "restore-media-node";
    static final String FORMAL_NODE_NAME = "restore-formal-node";
    static Set<UUID> groupIdsA = new HashSet<>();
    static Set<UUID> entryIdsA = new HashSet<>();
    static Set<String> groupKeysA = new HashSet<>();
    static byte[] coverBytes = "restored-cover-bytes".getBytes();

    @BeforeAll
    static void stagePlugins() throws Exception {
        mediaRoot = Files.createDirectories(temp.resolve("media"));
        sourceRoot = Files.createDirectories(temp.resolve("source"));
        formalRoot = Files.createDirectories(temp.resolve("formal-remote"));
        metaA = Files.createDirectories(temp.resolve("meta-a"));
        metaB = Files.createDirectories(temp.resolve("meta-b"));
        emptyAnchor = Files.createDirectories(temp.resolve("empty-anchor"));
        plugins = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(temp.resolve("plugins"));
    }

    @Test @Order(1)
    void contextABuildsCacheOnlyLibraryWithPortableManifests() throws Exception {
        LibrarySampleBuilder.createThreeWayComic(sourceRoot);
        LibrarySampleBuilder.createNovels(sourceRoot);
        // 让正式媒体落在稳定锚点目录（节点名将在 B 重建）。
        copyTree(sourceRoot, mediaRoot);

        StorageNode mediaNode = storageNodeRepo.save(StorageNode.builder().name(MEDIA_NODE_NAME)
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + mediaRoot + "\"}").build());
        StorageNode formalNode = storageNodeRepo.save(StorageNode.builder().name(FORMAL_NODE_NAME)
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + formalRoot + "\"}").build());
        ControlledRemoteMetadataStore remote = new ControlledRemoteMetadataStore(formalRoot);
        // 上下文 A 的受控远端注册（模拟远端正式位置，真实落盘在隔离目录）；
        // B 上下文独立注册指向同一目录，证明资料只依赖正式位置、不依赖进程内状态。
        controlledRemoteRegistry.register(formalNode.getId(), remote);

        MediaLibrary library = libraryService.createLibrary("恢复演示-仅缓存库", List.of("BOOK", "COMIC"),
                Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNode.getId(),
                formalRoot.toString(), metaA.toString());
        libraryAId = library.getId();
        var sourceDir = libraryService.addDirectory(libraryAId, mediaNode.getId(),
                mediaRoot.toString(), LibraryEnums.DirectoryRole.SOURCE, "media");

        var job = LibraryScanTestSupport.runScan(jobService, scanJobs, libraryAId, sourceDir.getId(), null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);

        List<CollectionGroup> groups = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryAId);
        assertThat(groups).hasSize(5);
        CollectionGroup pdf = groups.stream().filter(g -> g.getGroupKey().contains("pdf")).findFirst().orElseThrow();
        // 人工资料、锁、顺序调整与封面，全部要跨库恢复。
        metadataService.manualAdopt(pdf.getId(), Map.of("title", "人工改题名", "summary", "人工简介"), List.of("title"));
        var entries = entryRepo.findByGroupIdOrderByPositionAsc(pdf.getId());
        List<UUID> reversed = entries.stream().map(CollectionEntry::getId).sorted(Comparator.reverseOrder()).toList();
        metadataService.reorderEntries(pdf.getId(), reversed);
        metadataService.storeCover(pdf.getId(), coverBytes, "jpg");

        groups = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryAId);
        groups.forEach(g -> {
            groupIdsA.add(g.getId());
            groupKeysA.add(g.getGroupKey());
            entryIdsA.addAll(entryRepo.findByGroupIdOrderByPositionAsc(g.getId()).stream()
                    .map(CollectionEntry::getId).toList());
        });
        assertThat(Files.walk(formalRoot).filter(Files::isRegularFile).findAny()).isPresent();
    }

    @Test @Order(2)
    void emptyDatabaseBRestoresEverythingFromFormalMetadataOnly() {
        String dbUrlB = ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_B);
        // 必须走命令行参数（最高优先级）：builder.properties(...) 属于 default properties，
        // 优先级低于 application.yml，会让数据源 URL 回退到默认库并触发 Flyway 非空 schema 报错。
        try (ConfigurableApplicationContext ctxB = new SpringApplicationBuilder(UnifiedMediaCmsApplication.class)
                .web(org.springframework.boot.WebApplicationType.NONE)
                .run(
                        "--spring.datasource.url=" + dbUrlB,
                        "--spring.datasource.username=" + ADMIN_USER,
                        "--spring.datasource.password=" + ADMIN_PASSWORD,
                        "--cms.plugin.dir=" + plugins,
                        "--cms.content.root=" + temp.resolve("b-content"),
                        "--cms.resources.temporary-root=" + temp.resolve("b-resources"),
                        "--cms.organizer.automation-enabled=false",
                        "--cms.conversions.refresh.enabled=false",
                        "--cms.covers.refresh.enabled=false",
                        "--spring.task.scheduling.enabled=false")) {

            var nodeRepoB = ctxB.getBean(StorageNodeRepository.class);
            var libServiceB = ctxB.getBean(MediaLibraryService.class);
            var restoreB = ctxB.getBean(LibraryRestoreService.class);
            var groupRepoB = ctxB.getBean(CollectionGroupRepository.class);
            var entryRepoB = ctxB.getBean(CollectionEntryRepository.class);
            var fileRepoB = ctxB.getBean(CollectionFileRepository.class);
            var registryB = ctxB.getBean(ControlledRemoteRegistry.class);
            var metaBService = ctxB.getBean(CollectionMetadataService.class);

            // B 是全新库：同名节点拿到新 UUID，证明清单不依赖节点/行 ID。
            StorageNode mediaNodeB = nodeRepoB.save(StorageNode.builder().name(MEDIA_NODE_NAME)
                    .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + mediaRoot + "\"}").build());
            StorageNode formalNodeB = nodeRepoB.save(StorageNode.builder().name(FORMAL_NODE_NAME)
                    .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + formalRoot + "\"}").build());
            registryB.register(formalNodeB.getId(), new ControlledRemoteMetadataStore(formalRoot));

            MediaLibrary libB = libServiceB.createLibrary("恢复演示-仅缓存库", List.of("BOOK", "COMIC"),
                    Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNodeB.getId(),
                    formalRoot.toString(), metaB.toString());

            var report = restoreB.restore(libB.getId(),
                    List.of(new LibraryRestoreService.MediaAnchor(MEDIA_NODE_NAME, mediaRoot.toString())));
            assertThat(report.errors()).isEmpty();
            assertThat(report.missingFiles()).isZero();

            List<CollectionGroup> groupsB = groupRepoB.findByLibraryIdOrderByTitleAscCreatedAtAsc(libB.getId());
            assertThat(groupsB).hasSize(5);
            Set<UUID> groupIdsB = new HashSet<>();
            Set<UUID> entryIdsB = new HashSet<>();
            for (CollectionGroup g : groupsB) {
                groupIdsB.add(g.getId());
                entryIdsB.addAll(entryRepoB.findByGroupIdOrderByPositionAsc(g.getId()).stream()
                        .map(CollectionEntry::getId).toList());
            }
            // 身份可携带但 ID 全新。
            assertThat(groupIdsB).doesNotContainAnyElementsOf(groupIdsA);
            assertThat(entryIdsB).doesNotContainAnyElementsOf(entryIdsA);
            assertThat(groupsB.stream().map(CollectionGroup::getGroupKey).toList())
                    .containsExactlyInAnyOrderElementsOf(groupKeysA);

            CollectionGroup pdfB = groupsB.stream().filter(g -> g.getGroupKey().contains("pdf")).findFirst().orElseThrow();
            assertThat(pdfB.getAdoptedMetadata()).containsEntry("title", "人工改题名")
                    .containsEntry("summary", "人工简介");
            assertThat(pdfB.getLockedFields()).contains("title");
            var pdfEntriesB = entryRepoB.findByGroupIdOrderByPositionAsc(pdfB.getId());
            var entriesA = entryRepo.findByGroupIdOrderByPositionAsc(
                    groupRepo.findByLibraryIdAndGroupKey(libraryAId, pdfB.getGroupKey()).orElseThrow().getId());
            assertThat(pdfEntriesB.stream().map(CollectionEntry::getSourceKey).toList())
                    .containsExactlyElementsOf(entriesA.stream().map(CollectionEntry::getSourceKey).toList());
            assertThat(pdfEntriesB.stream().map(CollectionEntry::getPosition).toList())
                    .containsExactlyElementsOf(entriesA.stream().map(CollectionEntry::getPosition).toList());
            // 封面从正式位置回读一致。
            assertThat(metaBService.readCover(pdfB.getId())).containsExactly(coverBytes);
            // 物理文件全部重新锚定且 hash 核对通过。
            assertThat(fileRepoB.count()).isEqualTo(fileRepo.count());

            // 重复恢复幂等：不新增组/条目，全部跳过或命中既有。
            var second = restoreB.restore(libB.getId(),
                    List.of(new LibraryRestoreService.MediaAnchor(MEDIA_NODE_NAME, mediaRoot.toString())));
            assertThat(groupRepoB.findByLibraryIdOrderByTitleAscCreatedAtAsc(libB.getId())).hasSize(5);
            assertThat(second.restored()).isZero();

            // 锚点指向空目录：关系与资料保留，文件明确缺失、组 PARTIAL，不自动删除。
            MediaLibrary libEmpty = libServiceB.createLibrary("恢复演示-缺失保留", List.of("BOOK"),
                    Map.of(), LibraryEnums.Retention.CACHE_ONLY, formalNodeB.getId(),
                    formalRoot.toString(), temp.resolve("meta-empty").toString());
            var missingReport = restoreB.restore(libEmpty.getId(),
                    List.of(new LibraryRestoreService.MediaAnchor(MEDIA_NODE_NAME, emptyAnchor.toString())));
            assertThat(missingReport.missingFiles()).isGreaterThan(0);
            assertThat(groupRepoB.findByLibraryIdOrderByTitleAscCreatedAtAsc(libEmpty.getId())).hasSize(5);
            assertThat(groupRepoB.findByLibraryIdOrderByTitleAscCreatedAtAsc(libEmpty.getId()))
                    .allMatch(g -> g.getStatus().equals("PARTIAL"));
        }
    }

    private static void copyTree(Path from, Path to) throws Exception {
        try (var stream = Files.walk(from)) {
            stream.forEach(source -> {
                try {
                    Path target = to.resolve(from.relativize(source).toString());
                    if (Files.isDirectory(source)) Files.createDirectories(target);
                    else { Files.createDirectories(target.getParent()); Files.copy(source, target); }
                } catch (Exception e) { throw new RuntimeException(e); }
            });
        }
    }
}
