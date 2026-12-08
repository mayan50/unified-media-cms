package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.dto.NodeAttemptDTO;
import java.time.LocalDateTime;
import org.springframework.transaction.support.TransactionTemplate;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Old records remain readable and removable; no retired graph is ever executed to create test data. */
@SpringBootTest
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=HistoricalNodeRecordsIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class HistoricalNodeRecordsIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "history_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-plan-it-");
            plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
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
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository nodeLogs;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.unifiedmedia.cms.service.PipelineTaskService taskService;
    @Autowired org.springframework.context.ApplicationContext ctx;
    @Autowired com.unifiedmedia.cms.repository.AssetRepository assetRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository metaDecisionRepository;

    static UUID localNodeId;

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    private PipelineJob historyJob() {
        return jobRepository.saveAndFlush(PipelineJob.builder().name("只读历史")
                .status("FAILED").graphDefinition(Map.of("nodes",List.of(),"edges",List.of())).build());
    }
    private PipelineRun historyRun(UUID jobId) {
        return runRepository.saveAndFlush(PipelineRun.builder().jobId(jobId).status(PipelineRunStatus.FAILED)
                .triggerType(com.unifiedmedia.cms.entity.RunTriggerType.MANUAL)
                .finishedAt(LocalDateTime.now()).build());
    }
    private PipelineTask newTask(UUID jobId,UUID runId,String path,String status) {
        return taskRepository.saveAndFlush(PipelineTask.builder().jobId(jobId).runId(runId).filePath(path).status(status).build());
    }
    private List<PipelineTaskNodeLog> attemptsOf(UUID taskId) {
        return nodeLogRepository.findByTaskIdOrderByTaskAttemptNoAscSequenceNoAscIdAsc(taskId);
    }
    private PipelineTaskNodeLog attemptOf(UUID taskId,int round,String id) {
        return attemptsOf(taskId).stream().filter(a->a.getTaskAttemptNo()==round&&id.equals(a.getNodeId())).findFirst().orElseThrow();
    }
    private PipelineTaskNodeLog newAttempt(UUID runId,UUID taskId,int round,String nodeId,String status) {
        int seq=(int)attemptsOf(taskId).stream().filter(a->a.getTaskAttemptNo()==round).count()+1;
        var row=new PipelineTaskNodeLog();
        row.setRunId(runId);row.setTaskId(taskId);row.setTaskAttemptNo(round);row.setSequenceNo(seq);
        row.setNodeId(nodeId);row.setNodeName("Historical "+nodeId);row.setTriggerType("INITIAL");row.setStatus(status);
        row.setNodeAttemptNo(round);
        row.setStartTime(LocalDateTime.now().minusSeconds(1));
        if(!"RUNNING".equals(status)){row.setEndTime(LocalDateTime.now());row.setDurationMs(1000L);}
        return nodeLogRepository.saveAndFlush(row);
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> bodyOf(org.springframework.http.ResponseEntity<?> response) {
        return (Map<String,Object>)response.getBody();
    }
    @Test
    void emptyWorkingPlaceholdersAreNotLibraryResultsOrDuplicates() {
        String title = "placeholder-" + UUID.randomUUID();
        var placeholder = assetRepository.save(com.unifiedmedia.cms.entity.Asset.builder()
                .title(title).titleProvisional(true).mediaType("BOOK").build());
        var manual = assetRepository.save(com.unifiedmedia.cms.entity.Asset.builder()
                .title(title).titleProvisional(false).mediaType("BOOK").build());
        assertThat(assetRepository.findLibraryAssetIds()).contains(manual.getId()).doesNotContain(placeholder.getId());
        assertThat(assetRepository.findByTitleIgnoreCase(title, manual.getId())).isEmpty();
        assertThat(assetRepository.findById(placeholder.getId())).isPresent(); // processing history is retained
    }
    @Test
    void nodeAttemptsPaginationStableSort() throws Exception {
        PipelineJob job = historyJob();
        PipelineRun runPag = historyRun(job.getId());
        runPag.setStatus(PipelineRunStatus.FAILED);
        runPag.setFinishedAt(LocalDateTime.now());
        runRepository.save(runPag);
        PipelineTask task = newTask(job.getId(), runPag.getId(), "/paging.txt", PipelineTaskStatus.FAILED.name());
        // round1: seq1、seq2；round2: seq1、seq2、seq3
        newAttempt(null, task.getId(), 1, "p1", "FAILED");
        newAttempt(null, task.getId(), 1, "p2", "FAILED");
        newAttempt(null, task.getId(), 2, "p1", "FAILED");
        newAttempt(null, task.getId(), 2, "p2", "FAILED");
        newAttempt(null, task.getId(), 2, "p3", "FAILED");

        var controller = ctx.getBean(com.unifiedmedia.cms.controller.PipelineTaskController.class);

        org.springframework.http.ResponseEntity<?> resp1 = controller.getNodeAttempts(task.getId(), 1, 3);
        Map<String, Object> page1 = bodyOf(resp1);
        assertThat(page1.get("total")).isEqualTo(5L);
        assertThat(page1.get("page")).isEqualTo(1);
        assertThat(page1.get("size")).isEqualTo(3);
        @SuppressWarnings("unchecked")
        List<NodeAttemptDTO> items1 = (List<NodeAttemptDTO>) page1.get("items");
        assertThat(items1).hasSize(3);
        assertThat(items1).allMatch(a -> a.getTaskAttemptNo() == 2); // 最新轮次在前
        assertThat(items1).extracting(NodeAttemptDTO::getSequenceNo)
                .containsExactly(1, 2, 3);

        org.springframework.http.ResponseEntity<?> resp2 = controller.getNodeAttempts(task.getId(), 2, 3);
        @SuppressWarnings("unchecked")
        List<NodeAttemptDTO> items2 = (List<NodeAttemptDTO>) bodyOf(resp2).get("items");
        assertThat(items2).hasSize(2);
        assertThat(items2).allMatch(a -> a.getTaskAttemptNo() == 1);
        assertThat(items2).extracting(NodeAttemptDTO::getSequenceNo).containsExactly(1, 2);

        // 页码越界/非法值防护
        org.springframework.http.ResponseEntity<?> resp3 = controller.getNodeAttempts(task.getId(), 0, 0);
        Map<String, Object> page3 = bodyOf(resp3);
        assertThat(page3.get("page")).isEqualTo(1);
        assertThat(page3.get("size")).isEqualTo(1);

        // 不存在的 Task → 404
        org.springframework.http.ResponseEntity<?> resp4 =
                controller.getNodeAttempts(UUID.randomUUID(), 1, 10);
        assertThat(resp4.getStatusCode().value()).isEqualTo(404);
    }
    @Test
    void deleteSemantics() {
        // deleteTask：Attempt 一并删除
        PipelineJob jobA = historyJob();
        PipelineRun runA = historyRun(jobA.getId());
        runA.setStatus(PipelineRunStatus.FAILED);
        runA.setFinishedAt(LocalDateTime.now());
        runRepository.save(runA);
        PipelineTask taskA = newTask(jobA.getId(), runA.getId(), "/del-task.txt", PipelineTaskStatus.FAILED.name());
        newAttempt(null, taskA.getId(), 1, "x1", "FAILED");
        assertThat(attemptsOf(taskA.getId())).hasSize(1);
        taskService.deleteTask(taskA.getId(), false, false);
        assertThat(taskRepository.findById(taskA.getId())).isEmpty();
        assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskA.getId())).isEmpty();

        // deleteJob：按 节点日志 → Task → Run → Job 级联
        PipelineJob jobB = historyJob();
        PipelineRun runB = historyRun(jobB.getId());
        runB.setStatus(PipelineRunStatus.FAILED);
        runB.setFinishedAt(LocalDateTime.now());
        runRepository.save(runB);
        PipelineTask taskB = newTask(jobB.getId(), runB.getId(), "/del-job.txt", PipelineTaskStatus.FAILED.name());
        newAttempt(runB.getId(), taskB.getId(), 1, "x1", "FAILED");
        jobService.deleteJob(jobB.getId(), false, false);
        assertThat(nodeLogRepository.findByTaskIdOrderByStartTimeAsc(taskB.getId())).isEmpty();
        assertThat(taskRepository.findById(taskB.getId())).isEmpty();
        assertThat(runRepository.findById(runB.getId())).isEmpty();
        assertThat(jobRepository.findById(jobB.getId())).isEmpty();

        // Retired retry endpoint must refuse execution and retain history.
        PipelineJob jobC = historyJob();
        PipelineRun runC = historyRun(jobC.getId());
        runC.setStatus(PipelineRunStatus.FAILED);
        runC.setFinishedAt(LocalDateTime.now());
        runRepository.save(runC);
        PipelineTask taskC = newTask(jobC.getId(), runC.getId(), "/keep.txt", PipelineTaskStatus.FAILED.name());
        newAttempt(null, taskC.getId(), 1, "x1", "FAILED");
        // 触发 retry 校验（不会执行也不会删除）
        var controller = ctx.getBean(com.unifiedmedia.cms.controller.PipelineTaskController.class);
        controller.retryNodeAttempt(taskC.getId(), attemptOf(taskC.getId(), 1, "x1").getId());
        assertThat(attemptsOf(taskC.getId())).hasSize(1); // 无删除
    }
    @Test
    void startupRecoveryFailsRunningAttemptsIdempotently() {
        PipelineJob job = historyJob();
        PipelineRun run = historyRun(job.getId());
        run.setStatus(PipelineRunStatus.RUNNING);
        run.setStartedAt(LocalDateTime.now());
        runRepository.save(run);
        PipelineTask task = taskRepository.save(PipelineTask.builder()
                .jobId(job.getId()).runId(run.getId()).filePath("/recovery.txt")
                .status(PipelineTaskStatus.RUNNING.name()).build());
        PipelineTaskNodeLog running = newAttempt(run.getId(),task.getId(),1,"x1","RUNNING");
        assertThat(running.getStatus()).isEqualTo("RUNNING");

        var recovery = new com.unifiedmedia.cms.config.PipelineStartupRecovery(
                taskRepository, jobRepository, runRepository, nodeLogRepository,
                ctx.getBean(com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.class),
                ctx.getBean(TransactionTemplate.class));
        recovery.recoverOrphanedRuns();

        PipelineTaskNodeLog after = nodeLogRepository.findById(running.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo("FAILED");
        assertThat(after.getErrorMessage()).contains("服务重启导致执行中断");
        assertThat(after.getEndTime()).isNotNull();
        assertThat(after.getDurationMs()).isNotNull();
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.FAILED);

        // 幂等：再次恢复不抛异常、不改变终态、无新增 FAILED 覆盖
        recovery.recoverOrphanedRuns();
        PipelineTaskNodeLog after2 = nodeLogRepository.findById(running.getId()).orElseThrow();
        assertThat(after2.getStatus()).isEqualTo("FAILED");
        assertThat(after2.getEndTime()).isEqualTo(after.getEndTime());
        assertThat(nodeLogRepository.findByStatus("RUNNING"))
                .noneMatch(a -> a.getTaskId().equals(task.getId()));
    }

    @Test void logsRemainReadableButRetryReturnsGone() {
        var job=historyJob();var run=historyRun(job.getId());
        var task=newTask(job.getId(),run.getId(),"/historical.txt","FAILED");
        var attempt=newAttempt(run.getId(),task.getId(),1,"old-reader","FAILED");
        assertThat(taskService.getTaskNodeLogs(task.getId())).singleElement()
                .satisfies(row->assertThat(row.getId()).isEqualTo(attempt.getId()));
        var controller=ctx.getBean(com.unifiedmedia.cms.controller.PipelineTaskController.class);
        assertThat(controller.retryNodeAttempt(task.getId(),attempt.getId()).getStatusCode().value()).isEqualTo(410);
        assertThat(attemptsOf(task.getId())).hasSize(1);
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
    }
}
