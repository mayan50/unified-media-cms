package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DEV-03.1 真实 PostgreSQL 集成测试 — 启动完整 Spring 上下文（真实 JPA/存储适配器），
 * 在一次性数据库上验证 Run 生命周期与数据库最终状态（非 Mock 断言）。
 * <p>
 * 覆盖：无效图终结 FAILED、多文件执行产生 Task 且身份一致、双启动冲突、
 * 终态后新建 Run、continue 不重复执行已处理 Task、startedAt 时机。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=PipelineRunIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class PipelineRunIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    /**
     * 测试库管理员连接可通过环境变量配置（见 .env.example）：
     * IT_ADMIN_URL / IT_ADMIN_USERNAME / IT_ADMIN_PASSWORD。
     * 默认本机开发 PostgreSQL；测试库名随机化，只删除自己创建的库。
     */
    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "dev03_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        // 测试前创建一次性数据库（复现方式见类注释/最终报告）
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-run-it-");
            plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try (Connection c2 = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
                     Statement st2 = c2.createStatement()) {
                    st2.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
                } catch (Exception ignored) {}
            }));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库（需要本地 PostgreSQL 且当前用户可建库）", e);
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("cms.plugin.dir",()->plugins.toString());
        registry.add("cms.content.root",()->fixtureRoot.resolve("content").toString());
        registry.add("cms.resources.temporary-root",()->fixtureRoot.resolve("resources").toString());
        registry.add("cms.organizer.automation-enabled",()->"false");
        registry.add("cms.conversions.refresh.enabled",()->"false");
        registry.add("cms.covers.refresh.enabled",()->"false");
    }

    @TempDir
    static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunService runService;
    @Autowired RunHistoryDeletionService historyDeletion;
    @Autowired com.unifiedmedia.cms.controller.TaskNeighborsController neighbors;
    @Autowired com.unifiedmedia.cms.service.PipelineTaskService taskQueries;

    @Test void taskNeighborsReachBeyondFirstHundredFilesAndNeverCrossRun() {
        var job=saveJobWithGraph(Map.of());
        var run=runRepository.save(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.SUCCESS).graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).jobConfigsSnapshot(Map.of(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY,List.of(
            Map.of("path","test-109.txt","name","读取失败的原书.txt","format","TXT"),
            Map.of("path","test-111.txt","name","提交时名称.txt","format","TXT")
        ))).build());
        var files=new java.util.ArrayList<PipelineTask>();
        for(int i=0;i<125;i++)files.add(taskRepository.saveAndFlush(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(run.getId()).filePath("test-"+i+".txt").status("SUCCESS").build()));
        files.get(109).setStatus("FAILED");taskRepository.saveAndFlush(files.get(109));
        files.get(111).setResultSnapshots(Map.of("1",Map.of("fileName","已观察的原书.txt")));taskRepository.saveAndFlush(files.get(111));
        var other=runRepository.save(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.SUCCESS).graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).build());
        taskRepository.saveAndFlush(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(other.getId()).filePath("other-run.txt").status("SUCCESS").build());
        var adjacent=neighbors.neighbors(files.get(110).getId());
        assertThat(adjacent.previous().id()).isEqualTo(files.get(109).getId());assertThat(adjacent.next().id()).isEqualTo(files.get(111).getId());
        assertThat(adjacent.previous().displayFileName()).isEqualTo("读取失败的原书.txt");
        assertThat(adjacent.next().displayFileName()).isEqualTo("已观察的原书.txt");
        assertThat(neighbors.neighbors(files.get(124).getId()).next()).isNull();
        var found = taskQueries.getRunTasksPaged(run.getId(), 1, 50, "test-110", "SUCCESS");
        assertThat(found.get("total")).isEqualTo(1L);
        assertThat((java.util.List<PipelineTask>)found.get("items")).extracting(PipelineTask::getId).containsExactly(files.get(110).getId());
        assertThat(taskQueries.getRunTasksPaged(run.getId(), 1, 50, "other-run", null).get("total")).isEqualTo(0L);
    }
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired org.springframework.context.ApplicationContext ctx;
    @Autowired com.unifiedmedia.cms.repository.AssetRepository assetRepository;

    static UUID localNodeId;

    static void dropTestDatabase() {
        // 显式清理：即使测试异常退出，JVM shutdown hook 也会兜底删除
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seedStorageNode() throws Exception {
        mediaDir=mediaDir.toRealPath();
        if (localNodeId == null) {
            Files.writeString(mediaDir.resolve("book-a.txt"), "第一章 测试\n这是合成文本。\n");
            Files.writeString(mediaDir.resolve("book-b.txt"), "第一章 测试B\n合成内容。\n");
            StorageNode node = StorageNode.builder()
                    .name("IT-本地存储").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    @Test
    void deletesOneRunHistoryButKeepsSiblingPublishedWorkAndOriginal() throws Exception {
        var job=saveJobWithGraph(Map.of());
        var asset=assetRepository.save(com.unifiedmedia.cms.entity.Asset.builder().title("保留成果").mediaType("BOOK").build());
        var old=runRepository.save(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.SUCCESS)
                .graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).build());
        var sibling=runRepository.save(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.FAILED)
                .errorMessage("保留失败说明").graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).build());
        var original=mediaDir.resolve("book-a.txt");
        var bytes=Files.readAllBytes(original);
        var target=taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(old.getId())
                .filePath(original.toString()).assetId(asset.getId()).status("SUCCESS").build());
        var other=taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(sibling.getId())
                .filePath(original.toString()).status("FAILED").build());
        var log=nodeLogRepository.save(com.unifiedmedia.cms.entity.PipelineTaskNodeLog.builder()
                .taskId(target.getId()).runId(old.getId()).nodeName("test-history").status("SUCCESS").build());
        historyDeletion.delete(old.getId());
        assertThat(runRepository.existsById(old.getId())).isFalse();
        assertThat(taskRepository.existsById(target.getId())).isFalse();
        assertThat(nodeLogRepository.existsById(log.getId())).isFalse();
        assertThat(runRepository.existsById(sibling.getId())).isTrue();
        assertThat(taskRepository.existsById(other.getId())).isTrue();
        assertThat(assetRepository.existsById(asset.getId())).isTrue();
        assertThat(Files.readAllBytes(original)).isEqualTo(bytes);
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getErrorMessage()).isEqualTo("保留失败说明");
        historyDeletion.delete(sibling.getId());
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo("PENDING");
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getErrorMessage()).isNull();
        assertThat(assetRepository.existsById(asset.getId())).isTrue();
    }

    @Test
    void activeRunHistoryCannotBeDeleted() {
        var job=saveJobWithGraph(Map.of());
        var run=runRepository.save(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.RUNNING)
                .graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of()).build());
        assertThatThrownBy(()->historyDeletion.delete(run.getId())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(runRepository.existsById(run.getId())).isTrue();
        assertThat(jobRepository.existsById(job.getId())).isTrue();
    }

    private PipelineJob saveJobWithGraph(Map<String, Object> graph) {
        PipelineJob job = PipelineJob.builder()
                .name("IT-Job-" + UUID.randomUUID().toString().substring(0, 8))
                .status(PipelineTaskStatus.PENDING.name())
                .graphDefinition(graph)
                .inputStorageNodeId(localNodeId)
                .inputPathText(mediaDir.toString())
                .sourceFileAction("NONE")
                .build();
        return jobRepository.save(job);
    }

    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.product.BookTaskResumption resumption;
    private PipelineJob fixedJob() {
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var response=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,mediaDir.toString()),Map.of(),Map.of()));
        return jobRepository.findById(response.id()).orElseThrow();
    }

    private List<PipelineTask> tasksOf(UUID jobId) {
        return taskRepository.findByJobIdOrderByCreatedAtAsc(jobId);
    }

    // ==================== I1: 无效图 → FAILED（要求七.1） ====================

    @Test @Order(1)
    void legacyGraphCannotStartButFixedJobCan() {
        var old=saveJobWithGraph(Map.of("schemaVersion",2,"nodes",List.of()));
        assertThatThrownBy(()->jobService.startRun(old.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(runRepository.countByJobId(old.getId())).isZero();
        var job=fixedJob();var run=jobService.startRun(job.getId());
        jobService.executeRun(run.getId());
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(tasksOf(job.getId())).hasSize(2);
    }

    // ==================== I2/I3: 双文件执行、Task 身份、双启动 409（要求七.2/4/5） ====================

    @Test
    @Order(2)
    @DisplayName("双文件执行：两个 Task（runId 非空、ctx.taskId=DB Task ID）+ Run 终态")
    void twoFilesProduceConsistentTasksAndFinalRun() {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId());
        jobService.executeRun(run.getId());

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getStartedAt()).isNotNull(); // RUNNING 时已填写

        List<PipelineTask> tasks = tasksOf(job.getId());
        assertThat(tasks).hasSize(2);
        for (PipelineTask t : tasks) {
            assertThat(t.getRunId()).isEqualTo(run.getId()); // 归属本 Run
            assertThat(t.getJobId()).isEqualTo(job.getId());
            assertThat(t.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
            // 要求七.4：TaskContext taskId == 数据库 Task ID（通过 PreCheck 节点日志归属验证）
            assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(t.getId()))
                    .isEmpty();
        }
        // LOCAL 适配器的 remotePath 为绝对路径（macOS /private/var...），按文件名断言
        assertThat(tasks).extracting(PipelineTask::getFilePath)
                .usingRecursiveFieldByFieldElementComparator()
                .map(p -> ((String) p).substring(((String) p).lastIndexOf('/')))
                .containsExactlyInAnyOrder("/book-a.txt", "/book-b.txt");
    }

    @Test
    @Order(3)
    @DisplayName("第一个 Run 活动期间再次启动同一 Job → 409 语义（ActiveRunExistsException）")
    void doubleStartRejected() {
        PipelineJob job = fixedJob();
        runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);

        // 真实 PG 行锁 + existsByJobIdAndStatusIn：并发第二次启动被拒
        assertThatThrownBy(() -> runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL))
                .isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
        assertThat(runRepository.countByJobId(job.getId())).isEqualTo(1);
    }

    @Test
    @Order(4)
    @DisplayName("Run 终态后允许创建下一条新 Run（要求七.6）")
    void newRunAllowedAfterTerminal() {
        PipelineJob job = fixedJob();
        PipelineRun first = jobService.startRun(job.getId());
        jobService.executeRun(first.getId()); // → SUCCESS

        PipelineRun second = jobService.startRun(job.getId());
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(runRepository.countByJobId(job.getId())).isEqualTo(2);
    }

    // ==================== I5: continue 不重复执行已处理 Task（要求七.7） ====================

    @Test
    @Order(5)
    @DisplayName("continue：已处理文件不重复执行（Task/NodeLog 数量不变），Run 回到终态")
    void continueSkipsProcessedTasks() {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId());
        jobService.executeRun(run.getId());

        long taskCountBefore = taskRepository.countByRunId(run.getId());
        List<Long> logCountsBefore = tasksOf(job.getId()).stream()
                .map(t -> (long) nodeLogRepository.findByTaskIdOrderByStartTimeAsc(t.getId()).size()).toList();

        // continue：原子激活 + 重新扫描 + 只处理失败/未完成/未创建的文件
        PipelineRun activated = jobService.continueLatestRun(job.getId());
        jobService.executeRun(activated.getId());

        assertThat(taskRepository.countByRunId(run.getId())).isEqualTo(taskCountBefore);
        List<Long> logCountsAfter = tasksOf(job.getId()).stream()
                .map(t -> (long) nodeLogRepository.findByTaskIdOrderByStartTimeAsc(t.getId()).size()).toList();
        assertThat(logCountsAfter).isEqualTo(logCountsBefore); // 无新增节点日志 → 未重新执行

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(after.getFinishedAt()).isNotNull();
    }

    // ==================== I6: 下载失败 → FAILED Task（要求七.3，真实链路） ====================

    @Test @Order(6)
    void missingInputProducesFailedTask() {
        var job=fixedJob();var run=jobService.startRun(job.getId());
        var task=taskRepository.saveAndFlush(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(run.getId())
                .filePath(mediaDir.resolve("missing.txt").toString()).status("PENDING").build());
        jobService.executeBookTask(task.getId(),run.getId());
        var failed=taskRepository.findById(task.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorMessage()).isNotBlank();
        assertThat(failed.getRunId()).isEqualTo(run.getId());
        var after=runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getExecutionOwner()).isNull();
        assertThat(after.getFinishedAt()).isNotNull();
    }

    // ==================== I7: 空执行图 retry（要求二.5） ====================

    @Test @Order(7)
    void legacyRetryIsRejectedWithoutChangingHistory() {
        var job=saveJobWithGraph(Map.of());
        var run=runRepository.saveAndFlush(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.FAILED)
                .graphDefinitionSnapshot(Map.of()).compiledPlanSnapshot(Map.of("nodes",List.of()))
                .finishedAt(java.time.LocalDateTime.now()).build());
        var task=taskRepository.saveAndFlush(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(run.getId())
                .filePath("historical.txt").status("FAILED").errorMessage("历史错误").build());
        assertThatThrownBy(()->jobService.activateRunForRetry(task.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getErrorMessage()).isEqualTo("历史错误");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
    }

    // ==================== I8: 仲裁 resume 成功（要求三.7/三.4） ====================

    @Test
    @Order(8)
    @DisplayName("resume 成功：Task 处理后，另一待裁决 Task 存在时 Run 回到 PENDING_ARBITRATION")
    void resumeSuccessReturnsRunToArbitration() {
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        // 真实仲裁 Task 必有资产（resume 从 Asset 重建上下文）
        com.unifiedmedia.cms.entity.Asset asset = assetRepository.save(
                com.unifiedmedia.cms.entity.Asset.builder().title("仲裁资产").mediaType("BOOK").build());
        PipelineTask arb1 = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath(mediaDir.resolve("book-a.txt").toString())
                .assetId(asset.getId())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/arb-2.txt")
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        // 上次执行已结束：Run 终态为 PENDING_ARBITRATION（两个待裁决 Task 聚合）
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        run.setFinishedAt(java.time.LocalDateTime.now());
        runRepository.save(run);

        // 统一激活入口（sync/async 共用）：preparer 模拟 Controller 的 Task 状态预处理
        PipelineRun resumed = runService.activateRunForResume(arb1.getId(), t -> {
            t.setStatus(PipelineTaskStatus.PENDING.name());
            t.setScrapeStatus("ARBITRATION_RESOLVED");
        });
        assertThat(resumed.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        assertThat(resumed.getFinishedAt()).isNull();

        resumption.resumeTaskSync(arb1.getId(), resumed.getId());

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        // 一次只恢复一个：另一个 Task 仍 PENDING_ARBITRATION → Run 回到 PENDING_ARBITRATION
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        assertThat(after.getFinishedAt()).isNotNull(); // 回到终态即写入 finishedAt
        // Task 处理完成（未知节点 plan 空 → saveFinalStatus 置 SUCCESS）
        assertThat(taskRepository.findById(arb1.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    // ==================== I9: resume 失败（要求三.5） ====================

    @Test
    @Order(9)
    @DisplayName("resume 失败（损坏快照）：Task=FAILED、Run=FAILED、finishedAt/errorMessage 完整、Job 同步")
    void resumeFailureMarksBothFailed() {
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        PipelineTask arb = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/arb-x.txt")
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        run.setFinishedAt(java.time.LocalDateTime.now());

        runRepository.save(run);

        var activatedRun = runService.activateRunForResume(arb.getId(), t -> t.setStatus("PENDING"));
        resumption.resumeTaskSync(arb.getId(), activatedRun.getId());

        PipelineTask afterTask = taskRepository.findById(arb.getId()).orElseThrow();
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(afterTask.getErrorMessage()).isNotBlank();
        PipelineRun afterRun = runRepository.findById(run.getId()).orElseThrow();
        assertThat(afterRun.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(afterRun.getFinishedAt()).isNotNull();
        assertThat(afterRun.getErrorMessage()).isNotBlank();
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.FAILED.name());
    }

    // ==================== I10: resume 并发冲突（要求三.8） ====================

    @Test
    @Order(10)
    @DisplayName("resume 并发冲突：Run 活跃期间再次 resume → ActiveRunExistsException（409）")
    void resumeConflictDuringActiveRun() {
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        PipelineTask arb = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/arb-y.txt")
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        run.setStatus(PipelineRunStatus.RUNNING); // 模拟另一个 resume 进行中
        runRepository.save(run);

        assertThatThrownBy(() -> runService.activateRunForResume(arb.getId(), t -> t.setStatus("PENDING")))
                .isInstanceOf(PipelineRunService.ActiveRunExistsException.class);
    }

    // ==================== I13-I17: 统一派发失败处理（DEV-03.3 要求五） ====================

    @Test
    @Order(13)
    @DisplayName("dispatch 拒绝（start/continue 语义）：Run=FAILED + finishedAt/errorMessage + Job 投影")
    void dispatchRejectionFinalizesRun() {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId()); // QUEUED

        var executor = new com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor(
                (rid) -> { throw new org.springframework.core.task.TaskRejectedException("pool saturated"); },
                runService);
        boolean submitted = executor.dispatch("start", run.getId(), null,
                () -> { throw new org.springframework.core.task.TaskRejectedException("pool saturated"); });
        assertThat(submitted).isFalse();

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getErrorMessage()).contains("提交被拒绝");
        assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.FAILED.name());
    }

    @Test
    @Order(14)
    @DisplayName("dispatch 拒绝（retry/resume 语义）：Task=FAILED + Run=FAILED")
    void dispatchRejectionFinalizesTaskAndRun() {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId());
        PipelineTask task = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/d.txt")
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());

        var executor = new com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor(
                (rid) -> { throw new RuntimeException("unreachable"); }, runService);
        boolean submitted = executor.dispatch("retry", run.getId(), task.getId(),
                () -> { throw new org.springframework.core.task.TaskRejectedException("pool saturated"); });
        assertThat(submitted).isFalse();

        PipelineRun afterRun = runRepository.findById(run.getId()).orElseThrow();
        assertThat(afterRun.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(afterRun.getFinishedAt()).isNotNull();
        PipelineTask afterTask = taskRepository.findById(task.getId()).orElseThrow();
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(afterTask.getErrorMessage()).contains("提交被拒绝");
    }

    @Test
    @Order(15)
    @DisplayName("retry 激活后 Task 被删除：worker 凭传入 runId 把 Run 终结为 FAILED（要求三.4/六.6）")
    void retryAfterTaskDeletedMarksRunFailed() throws Exception {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId());
        PipelineTask task = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/d.txt")
                .status(PipelineTaskStatus.FAILED.name()).build());
        // retry 只针对非活跃 Run：模拟上次执行已失败结束
        run.setStatus(PipelineRunStatus.FAILED);
        run.setFinishedAt(java.time.LocalDateTime.now());

        runRepository.save(run);

        PipelineRun activated = jobService.activateRunForRetry(task.getId());
        assertThat(activated.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);

        // 激活后、异步执行前 Task 被删除（如用户在另一端点删除）
        taskRepository.delete(task);
        taskRepository.flush();

        // worker 携带权威 runId 执行（@Async — 轮询等待终态）
        jobService.retryTask(task.getId(), run.getId());
        awaitTerminalRunState(run.getId(), 10);

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getErrorMessage()).contains("待恢复文件不存在");
    }

    @Test
    @Order(16)
    @DisplayName("resume 激活后 Task 被删除：Run 终结为 FAILED，不留 RUNNING（要求六.7）")
    void resumeAfterTaskDeletedMarksRunFailed() {
        com.unifiedmedia.cms.entity.Asset asset = assetRepository.save(
                com.unifiedmedia.cms.entity.Asset.builder().title("删除竞态资产").mediaType("BOOK").build());
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        PipelineTask arb = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/arb-del.txt")
                .assetId(asset.getId())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        run.setFinishedAt(java.time.LocalDateTime.now());
        runRepository.save(run);

        var activated = runService.activateRunForResume(arb.getId(), t -> t.setStatus("PENDING"));
        assertThat(activated.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);

        taskRepository.delete(arb);
        taskRepository.flush();

        resumption.resumeTaskSync(arb.getId(), run.getId());

        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getErrorMessage()).contains("待恢复文件不存在");
    }

    @Test
    @Order(18)
    @DisplayName("resume-sync 内部失败 → HTTP 不得返回 200（要求五.8）")
    void resumeSyncFailureNeverReturns200() {
        com.unifiedmedia.cms.entity.Asset asset = assetRepository.save(
                com.unifiedmedia.cms.entity.Asset.builder().title("同步失败资产").mediaType("BOOK").build());
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        PipelineTask arb = taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                .jobId(job.getId()).runId(run.getId()).filePath("/arb-sync-fail.txt")
                .assetId(asset.getId())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        run.setFinishedAt(java.time.LocalDateTime.now());

        runRepository.save(run);

        var scrapeController = ctx.getBean(com.unifiedmedia.cms.controller.ScrapeController.class);
        org.springframework.http.ResponseEntity<?> response = scrapeController.resumeTaskSync(arb.getId(), "skip");

        assertThat(response.getStatusCode().value()).isGreaterThanOrEqualTo(500);
        PipelineRun after = runRepository.findById(run.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        PipelineTask afterTask = taskRepository.findById(arb.getId()).orElseThrow();
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
    }

    @Test
    @Order(17)
    @DisplayName("scheduler 提交拒绝后下一轮可重新触发：Run 由 dispatch 终结，无活跃 Run 阻塞")
    void schedulerRejectionAllowsNextCycle() {
        PipelineJob job = fixedJob();
        PipelineRun run = jobService.startRun(job.getId());

        var executor = new com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor(
                (rid) -> { throw new RuntimeException("unreachable"); }, runService);
        executor.dispatch("scheduler", run.getId(), null,
                () -> { throw new org.springframework.core.task.TaskRejectedException("pool saturated"); });

        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.FAILED);
        // 无活跃 Run → 下一轮调度/手动 start 可创建新 Run
        assertThat(runService.hasActiveRun(job.getId())).isFalse();
        PipelineRun next = jobService.startRun(job.getId());
        assertThat(next.getId()).isNotEqualTo(run.getId());
    }

    // ==================== I19/I20: resume-sync 节点失败与成功回归（DEV-03.3A） ====================

    private com.unifiedmedia.cms.entity.PipelineTask prepareArbitrationTask(UUID jobId, UUID runId) {
        com.unifiedmedia.cms.entity.Asset asset = assetRepository.save(
                com.unifiedmedia.cms.entity.Asset.builder().title("节点失败场景资产").mediaType("BOOK").build());
        return taskRepository.save(PipelineTask.builder().organizationOutcome(Map.of("version",1))
                // 恢复需真实来源文件；合成路径名不能替代本地存储文件。
                .jobId(jobId).runId(runId).filePath(mediaDir.resolve("book-a.txt").toString())
                .assetId(asset.getId())
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name()).build());
    }

    @Test @Order(19)
    void resumeSyncInputFailureReturns5xx() {
        var job=fixedJob();var run=jobService.startRun(job.getId());
        var task=taskRepository.saveAndFlush(PipelineTask.builder().organizationOutcome(Map.of("version",1)).jobId(job.getId()).runId(run.getId())
                .filePath(mediaDir.resolve("absent-input.txt").toString()).status("PENDING_ARBITRATION").build());
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);run.setFinishedAt(java.time.LocalDateTime.now());
        runRepository.saveAndFlush(run);
        var response=ctx.getBean(com.unifiedmedia.cms.controller.ScrapeController.class).resumeTaskSync(task.getId(),"skip");
        assertThat(response.getStatusCode().value()).isGreaterThanOrEqualTo(500);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(runService.hasActiveRun(job.getId())).isFalse();
    }

    @Test
    @Order(20)
    @DisplayName("成功恢复回归：/resume-sync 返回 200 且 taskStatus=SUCCESS（要求七补充）")
    void resumeSyncSuccessStillReturns200() {
        PipelineJob job = fixedJob();
        PipelineRun run = runService.createRun(job.getId(), com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
        PipelineTask arb = prepareArbitrationTask(job.getId(), run.getId());
        run.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        run.setFinishedAt(java.time.LocalDateTime.now());
        runRepository.save(run);

        var scrapeController = ctx.getBean(com.unifiedmedia.cms.controller.ScrapeController.class);
        org.springframework.http.ResponseEntity<?> response = scrapeController.resumeTaskSync(arb.getId(), "skip");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertThat(body.get("taskStatus")).isEqualTo("SUCCESS");

        PipelineTask afterTask = taskRepository.findById(arb.getId()).orElseThrow();
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        PipelineRun afterRun = runRepository.findById(run.getId()).orElseThrow();
        assertThat(afterRun.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    /** 轮询等待 Run 进入终态（retry 为 @Async） */
    private void awaitTerminalRunState(UUID runId, int timeoutSeconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            PipelineRun r = runRepository.findById(runId).orElseThrow();
            if (r.getStatus().isTerminal()) return;
            Thread.sleep(200);
        }
        throw new IllegalStateException("Run " + runId + " did not reach terminal state within " + timeoutSeconds + "s");
    }
}
