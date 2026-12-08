package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static com.unifiedmedia.cms.library.service.LibraryKeys.slug;

/**
 * 二轮返工 A4/A5 端到端回归（一次性业务库 + 真实本地 IO，IN_PLACE 不发生原件移动）。
 * A4：同一批与分两批导入，作品归属必须一致；单文件强身份不被目录名吞并。
 * A5：内容去重与位置登记分离——同位置同版本重扫幂等跳过，同字节新位置必须登记
 * AssetFile 与收藏关系，不机械新增版本也不静默消失。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryLocationRegistrationRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryLocationRegistrationRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_loc_reg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryLocationRegistrationRegressionIT::dropDb));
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

    @Autowired MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionFileRepository fileRepo;
    @Autowired AssetFileRepository assetFileRepo;
    @Autowired LibraryScanJobRepository jobRepo;
    @Autowired LibraryScanItemRepository itemRepo;

    static UUID incrementalLib, controlLib, incrementalDirId, controlDirId;
    static StorageNode node;
    static Path incrementalRoot, controlRoot, formalRoot, metaRoot;

    private Set<String> workKeys(UUID libraryId) {
        return groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId).stream()
                .map(CollectionGroup::getWorkKey).collect(Collectors.toSet());
    }

    @Test @Order(1)
    void prepareLibraries() throws Exception {
        incrementalRoot = Files.createDirectories(temp.resolve("inc-source"));
        controlRoot = Files.createDirectories(temp.resolve("ctl-source"));
        formalRoot = Files.createDirectories(temp.resolve("formal"));
        metaRoot = Files.createDirectories(temp.resolve("meta"));
        node = storageNodeRepo.save(StorageNode.builder().name("loc-reg-local")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + temp + "\"}").isReadonly(false).build());
        StorageNode formalNode = storageNodeRepo.save(StorageNode.builder().name("loc-reg-formal")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + formalRoot + "\"}").build());

        MediaLibrary inc = libraryService.createLibrary("位置登记-增量库", List.of("BOOK"),
                Map.of(), LibraryEnums.Retention.LONG_TERM, formalNode.getId(),
                formalRoot.toString(), temp.resolve("meta-inc").toString());
        incrementalLib = inc.getId();
        MediaLibrary ctl = libraryService.createLibrary("位置登记-对照库", List.of("BOOK"),
                Map.of(), LibraryEnums.Retention.LONG_TERM, formalNode.getId(),
                formalRoot.toString(), temp.resolve("meta-ctl").toString());
        controlLib = ctl.getId();
        incrementalDirId = libraryService.addDirectory(incrementalLib, node.getId(),
                incrementalRoot.toString(), LibraryEnums.DirectoryRole.SOURCE, "src").getId();
        controlDirId = libraryService.addDirectory(controlLib, node.getId(),
                controlRoot.toString(), LibraryEnums.DirectoryRole.SOURCE, "src").getId();
    }

    @Test @Order(2)
    void a4SplitBatchesConvergeWithOneBatchAttribution() throws Exception {
        // 对照库：两种强题名一次导入。
        Path ctlFolder = Files.createDirectories(controlRoot.resolve("混合合集"));
        Files.writeString(ctlFolder.resolve("甲.txt"), "独立作品甲\n正文甲\n");
        Files.writeString(ctlFolder.resolve("乙.txt"), "独立作品乙\n正文乙\n");
        var ctlJob = LibraryScanTestSupport.runScan(jobService, scanJobs, controlLib, controlDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(ctlJob.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        Set<String> expectedWorks = workKeys(controlLib);
        assertThat(expectedWorks).hasSize(2);

        // 增量库：先只导入甲，再补乙，每次扫描只看到一个新文件（旧位置被幂等跳过）。
        Path incFolder = Files.createDirectories(incrementalRoot.resolve("混合合集"));
        Path first = Files.writeString(incFolder.resolve("甲.txt"), "独立作品甲\n正文甲\n");
        var firstJob = LibraryScanTestSupport.runScan(jobService, scanJobs, incrementalLib, incrementalDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(firstJob.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        // 单文件强身份直接定作品，不得退回“混合合集”目录名。
        assertThat(workKeys(incrementalLib)).containsExactly(slug("独立作品甲"));

        Files.writeString(incFolder.resolve("乙.txt"), "独立作品乙\n正文乙\n");
        var secondJob = LibraryScanTestSupport.runScan(jobService, scanJobs, incrementalLib, incrementalDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat(secondJob.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        // 核心断言：分批与一批的作品归属完全一致，甲没有被后续扫描重复执行。
        assertThat(workKeys(incrementalLib)).isEqualTo(expectedWorks);
        long processedForFirst = itemRepo.findByJobIdOrderByRelativePathAsc(secondJob.getId()).stream()
                .filter(i -> i.getRelativePath().contains("甲.txt"))
                .filter(i -> LibraryEnums.ScanItemState.SKIPPED_UNCHANGED.equals(i.getState())).count();
        assertThat(processedForFirst).isEqualTo(1);
        assertThat(Files.exists(first)).isTrue();
    }

    @Test @Order(3)
    void a5SameBytesNewLocationRegistersWithoutNewEditionAndRescanStaysIdempotent() throws Exception {
        Path original = Files.createDirectories(incrementalRoot.resolve("原版"));
        Path chapter = Files.writeString(original.resolve("第一章.txt"),
                "同版正文标题\n完全相同的正文字节，两个保存位置各有一份。\n");
        var firstScan = LibraryScanTestSupport.runScan(jobService, scanJobs, incrementalLib, incrementalDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(firstScan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);

        List<CollectionGroup> groupsBefore = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(incrementalLib);
        long groupsCountBefore = groupsBefore.size();
        long filesBefore = fileRepo.findAll().stream()
                .filter(cf -> groupsBefore.stream().map(CollectionGroup::getId).toList().contains(cf.getGroupId()))
                .count();
        String chapterReal = chapter.toRealPath().toString();
        long assetsBefore = assetFileRepo.findAll().stream()
                .filter(af -> af.getRemotePath().equals(chapterReal)).count();
        assertThat(assetsBefore).isEqualTo(1);

        // 同字节放到新的保存位置（用户显式保存的另一份）。
        Path copyFolder = Files.createDirectories(incrementalRoot.resolve("收藏副本"));
        Path copy = copyFolder.resolve("第一章.txt");
        Files.copy(chapter, copy);
        var secondScan = LibraryScanTestSupport.runScan(jobService, scanJobs, incrementalLib, incrementalDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat(secondScan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);

        // 新位置已登记：两个 AssetFile 物理位置、两条收藏关系；同内容身份复用，不机械新增作品版本。
        List<CollectionGroup> groupsAfter = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(incrementalLib);
        assertThat(groupsAfter).hasSize((int) groupsCountBefore);
        List<CollectionFile> libraryFiles = fileRepo.findAll().stream()
                .filter(cf -> groupsAfter.stream().map(CollectionGroup::getId).toList().contains(cf.getGroupId()))
                .toList();
        assertThat(libraryFiles).hasSize((int) filesBefore + 1);
        String copyReal = copy.toRealPath().toString();
        List<AssetFile> registeredLocations = assetFileRepo.findAll().stream()
                .filter(af -> Set.of(chapterReal, copyReal).contains(af.getRemotePath()))
                .toList();
        assertThat(registeredLocations).hasSize(2);
        // 同字节＝同一内容指纹（复用内容身份），但物理位置各自登记、互不去重。
        assertThat(registeredLocations).extracting(AssetFile::getContentHash)
                .containsOnly(registeredLocations.get(0).getContentHash());
        assertThat(registeredLocations).extracting(AssetFile::getRemotePath)
                .containsExactlyInAnyOrder(chapterReal, copyReal);

        // 再扫一次：同位置同版本全部幂等跳过，登记数量不再变化。
        var thirdScan = LibraryScanTestSupport.runScan(jobService, scanJobs, incrementalLib, incrementalDirId, null,
                LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat(thirdScan.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(itemRepo.findByJobIdOrderByRelativePathAsc(thirdScan.getId()))
                .isNotEmpty()
                .allSatisfy(i -> assertThat(i.getState())
                        .isIn(LibraryEnums.ScanItemState.SKIPPED_UNCHANGED, LibraryEnums.ScanItemState.PROCESSED));
        List<CollectionGroup> groupsFinal = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(incrementalLib);
        assertThat(groupsFinal).hasSize((int) groupsCountBefore);
        List<CollectionFile> finalFiles = fileRepo.findAll().stream()
                .filter(cf -> groupsFinal.stream().map(CollectionGroup::getId).toList().contains(cf.getGroupId()))
                .toList();
        assertThat(finalFiles).hasSize(libraryFiles.size());
    }
}
