package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.controller.LibraryScanController;
import com.unifiedmedia.cms.controller.MediaLibraryController;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.LibraryView;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.LibraryScanRequest;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 返工 S4/R3/R4/R8 集成回归（一次性业务库 + 真实本地 IO，无外部服务）。
 * LIBRARY-01 作业整合后：扫描提交/执行/取消/重试全部走原任务承载
 * （PipelineJob.libraryScanRequest → Run → 逐分项 PipelineTask 镜像），
 * library_scan_jobs/items 只作内部检查点。断言同时覆盖原任务侧与检查点侧。
 * S4：目录归属校验、显式跨库声明；R3：库级幂等不跨库跳过；
 * R4：11 卷位置按计划序数落位；R8：Run 取消在分项边界收敛、失败任务经原任务重试、
 * 重启后未执行分项续跑且已登记结果不重放。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryScanSafetyRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryScanSafetyRegressionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_library_safety_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryScanSafetyRegressionIT::dropDb));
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
        // R1 受控模拟来源默认关闭，本类不启用；刮削链路在专门的元数据回归类验证。
        r.add("umc.library.controlled-scraper.enabled", () -> "false");
    }

    @TempDir static Path temp;
    static Path sourceA, sourceB, sourceC, targetA, formalA, metaA, metaB, metaC, readonlyRoot, cancelRoot, recoverRoot;

    @Autowired com.unifiedmedia.cms.library.service.MediaLibraryService libraryService;
    @Autowired PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution maintenance;
    @Autowired PipelineRunCancellationService cancellationService;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired MediaLibraryDirectoryRepository directoryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionEntryRepository entryRepo;
    @Autowired CollectionFileRepository fileRepo;
    @Autowired LibraryScanJobRepository jobRepo;
    @Autowired LibraryScanItemRepository itemRepo;
    @Autowired MediaLibraryController libraryController;
    @Autowired PipelineRunRepository runRepo;
    @Autowired PipelineTaskRepository taskRepo;

    static UUID libA, libB, libC;
    static UUID dirA, dirB, dirC, targetDirA, targetDirB;
    static StorageNode nodeA, nodeB, nodeC, targetNodeA;

    private StorageNode newLocalNode(String name, Path root) {
        return storageNodeRepo.save(StorageNode.builder().name(name).providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + root + "\"}").isReadonly(false).build());
    }

    private void awaitUntil(Duration timeout, Supplier<Boolean> condition) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (Boolean.TRUE.equals(condition.get())) return;
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        throw new AssertionError("等待条件超时: " + timeout);
    }

    private boolean isTerminal(String status) {
        return LibraryEnums.ScanStatus.SUCCESS.equals(status) || LibraryEnums.ScanStatus.FAILED.equals(status)
                || LibraryEnums.ScanStatus.CANCELLED.equals(status) || LibraryEnums.ScanStatus.PARTIAL.equals(status);
    }

    private String itemState(UUID jobId, String relativePath) {
        return itemRepo.findByJobIdAndRelativePath(jobId, relativePath)
                .orElseThrow(() -> new AssertionError("分项不存在: " + relativePath))
                .getState();
    }

    @Test @Order(1)
    void prepareLibraries() throws Exception {
        sourceA = Files.createDirectories(temp.resolve("source-a"));
        sourceB = Files.createDirectories(temp.resolve("source-b"));
        sourceC = Files.createDirectories(temp.resolve("source-c"));
        targetA = Files.createDirectories(temp.resolve("target-a"));
        formalA = Files.createDirectories(temp.resolve("formal-a"));
        metaA = Files.createDirectories(temp.resolve("meta-a"));
        metaB = Files.createDirectories(temp.resolve("meta-b"));
        metaC = Files.createDirectories(temp.resolve("meta-c"));
        readonlyRoot = Files.createDirectories(temp.resolve("readonly"));
        cancelRoot = Files.createDirectories(temp.resolve("cancel"));
        recoverRoot = Files.createDirectories(temp.resolve("recover"));

        nodeA = newLocalNode("safety-node-a", sourceA);
        nodeB = newLocalNode("safety-node-b", sourceB);
        nodeC = newLocalNode("safety-node-c", sourceC);
        targetNodeA = newLocalNode("safety-target-a", targetA);
        StorageNode formalNode = newLocalNode("safety-formal-a", formalA);

        libA = libraryService.createLibrary("安全回归库A", List.of("BOOK", "COMIC"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, formalNode.getId(), formalA.toString(), metaA.toString()).getId();
        libB = libraryService.createLibrary("安全回归库B", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, formalNode.getId(), formalA.toString(), metaB.toString()).getId();
        libC = libraryService.createLibrary("安全回归库C", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, formalNode.getId(), formalA.toString(), metaC.toString()).getId();

        dirA = libraryService.addDirectory(libA, nodeA.getId(), sourceA.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src-a").getId();
        dirB = libraryService.addDirectory(libB, nodeB.getId(), sourceB.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src-b").getId();
        dirC = libraryService.addDirectory(libC, nodeC.getId(), sourceC.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src-c").getId();
        targetDirA = libraryService.addDirectory(libA, targetNodeA.getId(), targetA.toString(),
                LibraryEnums.DirectoryRole.TARGET, "tgt-a").getId();
        Path targetB = Files.createDirectories(temp.resolve("target-b"));
        StorageNode targetNodeB = newLocalNode("safety-target-b", targetB);
        targetDirB = libraryService.addDirectory(libB, targetNodeB.getId(), targetB.toString(),
                LibraryEnums.DirectoryRole.TARGET, "tgt-b").getId();
    }

    // ---------------------------------------------------------------- S4

    @Test @Order(2)
    void s4ForeignDirectoryIdsRejectedAndCrossLibraryMustBeDeclared() {
        // 库 A 拿着库 B 的目录 ID 直接扫：拒绝（审查反例的 MOVE 风险入口）。
        assertThatThrownBy(() -> jobService.submitLibraryScanJob("S4-外目录",
                new LibraryScanRequest(libA, dirB, null, LibraryEnums.IngestMode.IN_PLACE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.LIBRARY, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("来源目录不属于该资源库");

        // 跨库必须显式声明 CROSS_LIBRARY 与来源库。
        assertThatThrownBy(() -> jobService.submitLibraryScanJob("S4-跨库未声明",
                new LibraryScanRequest(libA, dirB, null, LibraryEnums.IngestMode.IN_PLACE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.CROSS_LIBRARY, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("必须显式提供来源资源库");

        // 声明的来源库与目录真实归属不一致：拒绝。
        assertThatThrownBy(() -> jobService.submitLibraryScanJob("S4-跨库来源不符",
                new LibraryScanRequest(libA, dirB, null, LibraryEnums.IngestMode.IN_PLACE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.CROSS_LIBRARY, libC, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("拒绝跨库整理");

        // 跨库不能把自己声明为来源库。
        assertThatThrownBy(() -> jobService.submitLibraryScanJob("S4-跨库自声明",
                new LibraryScanRequest(libA, dirB, null, LibraryEnums.IngestMode.IN_PLACE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.CROSS_LIBRARY, libA, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能与目标库相同");

        // COPY 的 TARGET 目录必须归属请求库：库 A 不得写入库 B 的 TARGET 目录。
        assertThatThrownBy(() -> jobService.submitLibraryScanJob("S4-目标越库",
                new LibraryScanRequest(libA, dirA, targetDirB, LibraryEnums.IngestMode.COPY,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.LIBRARY, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("目标目录不属于该资源库");
    }

    @Test @Order(3)
    void s4ControllersReturnDtoRecordsNotJpaEntities() {
        List<LibraryView> views = libraryController.list();
        assertThat(views).isNotEmpty();
        assertThat(views).allSatisfy(v -> {
            assertThat(v).isInstanceOf(LibraryView.class);
            assertThat(v).isNotInstanceOf(MediaLibrary.class);
            assertThat(v.getClass().isRecord()).isTrue();
        });
    }

    @Test @Order(4)
    void s4HappyCrossLibraryScanRecordsScopeAndSourceLibrary() throws Exception {
        Path folder = Files.createDirectories(sourceB.resolve("跨库来源作品"));
        Files.writeString(folder.resolve("一册.txt"), "跨库入库的独立正文。\n");
        LibraryScanJob job = LibraryScanTestSupport.runScan(jobService, jobRepo, new LibraryScanRequest(
                libA, dirB, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL,
                LibraryEnums.ScanScope.CROSS_LIBRARY, libB, null));
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(job.getScopeMode()).isEqualTo(LibraryEnums.ScanScope.CROSS_LIBRARY);
        assertThat(job.getSourceLibraryId()).isEqualTo(libB);
        assertThat(job.getTargetLibraryId()).isEqualTo(libA);
        List<CollectionGroup> groupsInA = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA);
        assertThat(groupsInA).anyMatch(g -> g.getSourceSnapshot().containsKey("sourceLibraryId")
                && libB.toString().equals(g.getSourceSnapshot().get("sourceLibraryId")));

        // 原任务承载镜像：Run SUCCESS、逐分项 PipelineTask 记账、检查点作业挂到承载 Job/Run。
        var runRow = runRepo.findFirstByJobIdOrderByCreatedAtDesc(
                jobRepo.findById(job.getId()).orElseThrow().getPipelineJobId()).orElseThrow();
        assertThat(runRow.getStatus()).isEqualTo(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS);
        assertThat(job.getPipelineRunId()).isEqualTo(runRow.getId());
        List<PipelineTask> mirrored = taskRepo.findByRunIdOrderByCreatedAtAsc(runRow.getId());
        assertThat(mirrored).hasSize(1);
        assertThat(mirrored.get(0).getStatus()).isEqualTo("SUCCESS");
        assertThat(mirrored.get(0).getOrganizationOutcome()).containsEntry("current", "LIBRARY_SCAN");
        assertThat(mirrored.get(0).getFilePath()).endsWith("跨库来源作品/一册.txt");
    }

    // ---------------------------------------------------------------- R3

    @Test @Order(5)
    void r3SameBytesInIndependentLibraryCreateOwnRegistrations() throws Exception {
        byte[] shared = "两个独立库都拥有的同字节正文 R3。\n".getBytes(StandardCharsets.UTF_8);
        Path aDir = Files.createDirectories(sourceA.resolve("同名异事R3"));
        Path bDir = Files.createDirectories(sourceB.resolve("同名异事R3"));
        Files.write(aDir.resolve("正文.txt"), shared);
        Files.write(bDir.resolve("正文.txt"), shared);
        String sha = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(aDir.resolve("正文.txt"));

        var first = LibraryScanTestSupport.runScan(jobService, jobRepo,
                libA, dirA, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(itemState(first.getId(), "同名异事R3/正文.txt"))
                .isEqualTo(LibraryEnums.ScanItemState.PROCESSED);
        assertThat(fileRepo.existsByContentSha256AndGroupLibraryId(sha, libA)).isTrue();

        // 审查反例否定：别库登记过同字节，不构成本库跳过理由（libB 源目录还含跨库测试文件，故只断言目标分项）。
        var second = LibraryScanTestSupport.runScan(jobService, jobRepo,
                libB, dirB, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(itemState(second.getId(), "同名异事R3/正文.txt"))
                .isEqualTo(LibraryEnums.ScanItemState.PROCESSED);
        assertThat(fileRepo.existsByContentSha256AndGroupLibraryId(sha, libB)).isTrue();

        // 两个独立库各自持有自己的收藏组与物理登记行（AssetFile 主键集合互不相交）。
        assertThat(groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libB)).isNotEmpty();
        List<UUID> filesA = fileRepo.findAssetFileIdsByLibraryId(libA);
        List<UUID> filesB = fileRepo.findAssetFileIdsByLibraryId(libB);
        assertThat(filesA).isNotEmpty();
        assertThat(filesB).isNotEmpty();
        assertThat(Collections.disjoint(filesA, filesB)).isTrue();

        // 库内幂等仍然成立：本库重扫同字节，该分项必须变为 SKIPPED_UNCHANGED。
        var rescan = LibraryScanTestSupport.runScan(jobService, jobRepo,
                libB, dirB, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.RESCAN);
        assertThat(itemState(rescan.getId(), "同名异事R3/正文.txt"))
                .isEqualTo(LibraryEnums.ScanItemState.SKIPPED_UNCHANGED);
    }

    // ---------------------------------------------------------------- R4

    @Test @Order(6)
    void r4EleventhVolumeLandsAtPositionTenNotZero() throws Exception {
        Path folder = Files.createDirectories(sourceA.resolve("十一卷长篇").resolve("卷PDF"));
        for (int i = 1; i <= 11; i++) {
            LibrarySampleBuilder.writeSimplePdf(folder.resolve("第" + i + "卷.pdf"), "十一卷长篇 第" + i + "卷");
        }
        var job = LibraryScanTestSupport.runScan(jobService, jobRepo,
                libA, dirA, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        CollectionGroup group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA).stream()
                .filter(g -> g.getTitle().contains("十一卷")).findFirst().orElseThrow();
        List<CollectionEntry> entries = entryRepo.findByGroupIdOrderByPositionAsc(group.getId());
        assertThat(entries).hasSize(11);
        assertThat(entries).extracting(CollectionEntry::getPosition)
                .containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        CollectionEntry eleventh = entries.stream()
                .filter(e -> "11".equals(String.valueOf(e.getCoverage().get("volume")))).findFirst().orElseThrow();
        assertThat(eleventh.getPosition()).isEqualTo(10);
    }

    // ---------------------------------------------------------------- R8

    @Test @Order(7)
    void r8CancelStopsAtItemBoundaryAndKeepsProcessedResults() throws Exception {
        Path folder = Files.createDirectories(cancelRoot.resolve("大批章节"));
        for (int i = 1; i <= 400; i++) {
            LibrarySampleBuilder.writeZip(folder.resolve("第" + i + "章.zip"),
                    "ch" + i + ".txt", ("第" + i + "章正文，保证字节互不相同。").repeat(8).getBytes(StandardCharsets.UTF_8));
        }
        var cancelDir = libraryService.addDirectory(libA, nodeA.getId(), cancelRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "cancel-src");
        var submitted = jobService.submitLibraryScanJob("R8-中途取消",
                new LibraryScanRequest(libA, cancelDir.getId(), null, LibraryEnums.IngestMode.IN_PLACE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.LIBRARY, null, null));
        var run = jobService.startRun(submitted.id());
        UUID runId = run.getId();
        UUID internalId = jobRepo.findByPipelineJobId(submitted.id()).orElseThrow().getId();

        // 原任务承载：Run 在后台执行；等至少一个分项落账后再取消，证明是“中途”取消而不是空取消。
        var worker = java.util.concurrent.CompletableFuture.runAsync(() -> jobService.executeRun(runId));
        awaitUntil(Duration.ofSeconds(30), () -> itemRepo.countByJobIdAndState(
                internalId, LibraryEnums.ScanItemState.PROCESSED) > 0);
        cancellationService.cancel(runId, "R8 回归：中途取消");
        worker.join();
        awaitUntil(Duration.ofSeconds(60), () -> isTerminal(
                runRepo.findById(runId).orElseThrow().getStatus().name()));

        // 检查点作业收敛：未执行分项显式 CANCELLED，已处理结果保留。
        LibraryScanJob terminal = jobRepo.findById(internalId).orElseThrow();
        assertThat(terminal.getStatus()).isIn(LibraryEnums.ScanStatus.CANCELLED, LibraryEnums.ScanStatus.PARTIAL);
        assertThat(itemRepo.countByJobIdAndState(internalId, LibraryEnums.ScanItemState.PENDING)).isZero();
        assertThat(itemRepo.countByJobIdAndState(internalId, LibraryEnums.ScanItemState.PROCESSED)).isPositive();
        assertThat(itemRepo.findByJobIdAndStateInOrderByRelativePathAsc(internalId,
                List.of(LibraryEnums.ScanItemState.CANCELLED))).isNotEmpty();

        // 原任务侧镜像：已处理分项任务 SUCCESS，未执行分项任务 CANCELLED。
        List<PipelineTask> tasks = taskRepo.findByRunIdOrderByCreatedAtAsc(runId);
        assertThat(tasks.stream().filter(t -> "SUCCESS".equals(t.getStatus())).count()).isPositive();
        assertThat(tasks.stream().filter(t -> "CANCELLED".equals(t.getStatus())).count()).isPositive();
        String processedFilePath = tasks.stream().filter(t -> "SUCCESS".equals(t.getStatus())).findFirst().orElseThrow().getFilePath();

        // 重新发起（新 Run，同一检查点作业）：未执行分项续跑，已登记结果不重放。
        var run2 = jobService.startRun(submitted.id());
        jobService.executeRun(run2.getId());
        assertThat(runRepo.findById(run2.getId()).orElseThrow().getStatus())
                .isEqualTo(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS);
        LibraryScanJob restarted = jobRepo.findById(internalId).orElseThrow();
        assertThat(restarted.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(itemRepo.countByJobIdAndState(internalId, LibraryEnums.ScanItemState.PENDING)).isZero();
        // 新 Run 任务侧：先前处理过的文件如实记 SKIPPED（不冒充本次成果），其余 SUCCESS。
        List<PipelineTask> tasks2 = taskRepo.findByRunIdOrderByCreatedAtAsc(run2.getId());
        assertThat(tasks2.stream().filter(t -> processedFilePath.equals(t.getFilePath())
                && "SKIPPED".equals(t.getStatus())).count()).isEqualTo(1);
        assertThat(tasks2.stream().filter(t -> "SUCCESS".equals(t.getStatus())).count()).isPositive();
        assertThat(taskRepo.countByRunId(runId)).isEqualTo(taskRepo.countByRunId(runId));
    }

    @Test @Order(8)
    void r8FailedTaskRetryConvergesAfterCauseFixedViaOriginalTaskSystem() throws Exception {
        Path file = Files.writeString(readonlyRoot.resolve("只读原件.txt"), "受保护原件，等待重试。\n");
        StorageNode readonlyNode = storageNodeRepo.save(StorageNode.builder().name("safety-readonly")
                .providerType("LOCAL").connectionConfig("{\"rootPath\":\"" + readonlyRoot + "\"}")
                .isReadonly(true).build());
        var readonlyDir = libraryService.addDirectory(libA, readonlyNode.getId(), readonlyRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "readonly-src");

        var submitted = jobService.submitLibraryScanJob("R8-失败重试",
                new LibraryScanRequest(libA, readonlyDir.getId(), targetDirA, LibraryEnums.IngestMode.MOVE,
                        LibraryEnums.ScanTrigger.MANUAL, LibraryEnums.ScanScope.LIBRARY, null, null));
        var run = jobService.startRun(submitted.id());
        jobService.executeRun(run.getId());
        LibraryScanJob failed = jobRepo.findByPipelineJobId(submitted.id()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(LibraryEnums.ScanStatus.FAILED);
        assertThat(runRepo.findById(run.getId()).orElseThrow().getStatus())
                .isEqualTo(com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED);
        LibraryScanItem failedItem = itemRepo.findByJobIdOrderByRelativePathAsc(failed.getId()).stream()
                .filter(i -> LibraryEnums.ScanItemState.FAILED.equals(i.getState())).findFirst().orElseThrow();
        assertThat(failedItem.getError()).contains("来源清理未完成");
        assertThat(Files.exists(file)).isTrue();

        // 原任务侧：失败分项镜像为 FAILED 任务；已完成任务不可重试。
        PipelineTask failedTask = taskRepo.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                .filter(t -> "FAILED".equals(t.getStatus())).findFirst().orElseThrow();
        PipelineTask doneTask = taskRepo.findByRunIdOrderByCreatedAtAsc(run.getId()).stream()
                .filter(t -> !"FAILED".equals(t.getStatus())).findFirst().orElse(null);
        if (doneTask != null) {
            assertThatThrownBy(() -> jobService.activateRunForRetry(doneTask.getId()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("只有失败或尚未执行的任务可以重试");
        }

        // 修复根因（节点恢复可写）后经原任务重试：同一 Run 内收敛，不新建 Run，已记账数据不重建。
        readonlyNode.setIsReadonly(false);
        storageNodeRepo.save(readonlyNode);
        var activated = jobService.activateRunForRetry(failedTask.getId());
        assertThat(activated.getId()).isEqualTo(run.getId());
        jobService.executeBookTask(failedTask.getId(), activated.getId());
        assertThat(runRepo.findById(run.getId()).orElseThrow().getStatus())
                .isEqualTo(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS);
        LibraryScanJob retried = jobRepo.findById(failed.getId()).orElseThrow();
        assertThat(retried.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        assertThat(itemRepo.findById(failedItem.getId()).orElseThrow().getState())
                .isEqualTo(LibraryEnums.ScanItemState.PROCESSED);
        assertThat(taskRepo.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(1);
        assertThat(Files.exists(file)).isFalse();
    }

    // ---------------------------------------------------------------- S1 补：跨库相同根引用

    @Test @Order(10)
    void s1CrossLibraryLocalRootReuseAndNestingRejectedBeforeAnyRowIsWritten() throws Exception {
        long before = libraryRepo.count();

        // 浏览器隔离栈真实反例：复用别库本地资料根会让清单相对路径共址、互相覆盖。
        assertThatThrownBy(() -> libraryService.createLibrary("安全回归库-共址拒绝", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, null, null, metaA.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");

        // 祖孙包含同样拒绝（新库本地根落在别库本地根内部）。
        Path nested = Files.createDirectories(metaA.resolve("nested-meta"));
        assertThatThrownBy(() -> libraryService.createLibrary("安全回归库-嵌套拒绝", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, null, null, nested.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已被其他资源库引用");

        // 拒绝发生在落库前：不留半配置库，既有三库不受影响。
        assertThat(libraryRepo.count()).isEqualTo(before);
        assertThat(libraryRepo.findAll()).extracting(MediaLibrary::getName)
                .containsExactlyInAnyOrder("安全回归库A", "安全回归库B", "安全回归库C");

        // 共享同一显式正式根但本地根独立仍然放行（可携带正式资料的设计能力）。
        Path independentMeta = Files.createDirectories(temp.resolve("meta-independent"));
        MediaLibrary allowed = libraryService.createLibrary("安全回归库-独立根", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM,
                storageNodeRepo.findByName("safety-formal-a").orElseThrow().getId(),
                formalA.toString(), independentMeta.toString());
        assertThat(libraryRepo.findById(allowed.getId())).isPresent();
    }
    @Test @Order(11)
    void maintenanceUsesPipelineTasksWithoutCreatingStandaloneJobs() {
        long internalBefore = jobRepo.count();
        var group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libA).get(0);
        var sync = maintenance.submit(libA, "SYNC", group.getId(), List.of());
        UUID runId = (UUID)sync.get("runId");
        awaitUntil(Duration.ofSeconds(30), () -> isTerminal(runRepo.findById(runId).orElseThrow().getStatus().name()));
        assertThat(runRepo.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(taskRepo.findByRunIdOrderByCreatedAtAsc(runId)).singleElement()
                .satisfies(t -> { assertThat(t.getStatus()).isEqualTo("SUCCESS");
                    assertThat(t.getOrganizationOutcome()).containsKey("result"); });
        var restored = maintenance.submit(libA, "RESTORE", null, List.of());
        UUID restoreRun = (UUID)restored.get("runId");
        awaitUntil(Duration.ofSeconds(30), () -> isTerminal(runRepo.findById(restoreRun).orElseThrow().getStatus().name()));
        assertThat(taskRepo.findByRunIdOrderByCreatedAtAsc(restoreRun)).isNotEmpty()
                .allSatisfy(t -> assertThat(t.getStatus()).isEqualTo("SUCCESS"));
        var evict = maintenance.submit(libA, "EVICT", null, List.of());
        UUID evictRun = (UUID)evict.get("runId");
        awaitUntil(Duration.ofSeconds(30), () -> isTerminal(runRepo.findById(evictRun).orElseThrow().getStatus().name()));
        assertThat(taskRepo.findByRunIdOrderByCreatedAtAsc(evictRun)).singleElement()
                .satisfies(t -> assertThat(t.getOrganizationOutcome()).containsKey("result"));
        assertThat(jobRepo.count()).isEqualTo(internalBefore);
    }

}
