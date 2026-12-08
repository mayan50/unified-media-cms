package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.NodeKind;
import com.unifiedmedia.cms.pipeline.core.NodeType;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-06D.1 真实 PostgreSQL 集成测试 — 取消状态的启动恢复（Run 生命周期验证）。
 * <p>
 * 完整 Spring 上下文 + 一次性数据库（dev06d1_it_ 前缀，只删除自己创建的库），
 * 复用 NodeAttemptIntegrationTest 的建库/销毁方式（IT_ADMIN_URL/USERNAME/PASSWORD，
 * 测试完成 DROP DATABASE，JVM shutdown hook 兜底）。不引入 Testcontainers。
 * <p>
 * 覆盖 12 个恢复场景：
 * <ol>
 *   <li>CANCELLING Run + RUNNING Task/Attempt → 全部 CANCELLED（取消语义，非 FAILED）；</li>
 *   <li>CANCELLING Run + PENDING/QUEUED Task + PENDING Attempt → 全部 CANCELLED；</li>
 *   <li>CANCELLING Run 的终态 Attempt（SUCCESS/FAILED）绝不触碰；</li>
 *   <li>已 CANCELLED Run 残留活动子项 → 幂等清理，Run 终态字段不改写；</li>
 *   <li>双重恢复完全幂等（第二次不改动任何字段/时间戳）；</li>
 *   <li>普通 RUNNING Run → FAILED（"服务重启导致执行中断"，不伪装 CANCELLED）；</li>
 *   <li>普通 QUEUED Run → FAILED；</li>
 *   <li>同一库混合 CANCELLING + 普通 RUNNING Run → 各自恢复、互不误伤；</li>
 *   <li>LEGACY（runId 为空的遗留 Task/Attempt）→ FAILED（不伪装取消）；</li>
 *   <li>Job 兼容投影一致性（CANCELLED/FAILED 各归其位，终态 Job 不触碰）；</li>
 *   <li>取消 vs 恢复竞态（latch 同步起跑）：最终只允许 CANCELLED，绝不 FAILED；</li>
 *   <li>双重恢复并发竞态：不死锁、只收敛一次、状态一致。</li>
 * </ol>
 * <p>
 * ⚠️ LEGACY Task 场景说明：pipeline_tasks.run_id 现为 NOT NULL（DEV-03 起），
 * JPA 无法直接插入 NULL。本测试在自己的一次性库上执行
 * {@code ALTER TABLE pipeline_tasks ALTER COLUMN run_id DROP NOT NULL}
 * （仅影响该测试库，不修改任何迁移脚本）以构造真实的 LEGACY 行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners=PipelineCancellationRecoveryIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class PipelineCancellationRecoveryIntegrationTest {

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "dev06d1_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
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
    }

    @TempDir
    static Path mediaDir;

    // ── 测试节点（非 LLM，绝不触发网络） ──

    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineTaskNodeLogRepository nodeLogRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired org.springframework.context.ApplicationContext ctx;

    static UUID localNodeId;

    /** 固定的"首次取消时间"，用于断言恢复不覆盖 cancelRequestedAt */
    private LocalDateTime cancelRequestedAt;

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) {dropTestDatabase();}
    }

    static void dropTestDatabase() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seed() throws Exception {
        cancelRequestedAt = LocalDateTime.now().minusMinutes(1).withNano(0);
        if (localNodeId == null) {
            Files.writeString(mediaDir.resolve("book-one.txt"), "第一章 测试\n这是合成文本。\n");
            StorageNode node = StorageNode.builder()
                    .name("IT-本地存储").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }

    }

    // ── 公共 helper ──

    private PipelineJob newJob() {
        return jobRepository.save(PipelineJob.builder()
                .name("IT-Job-" + UUID.randomUUID().toString().substring(0, 8))
                .status(PipelineTaskStatus.PENDING.name())
                .graphDefinition(new LinkedHashMap<>(Map.of(
                        "schemaVersion", 2,
                        "nodes", List.of(
                                Map.of("id", "x1", "typeId", "OkTestNode", "config", Map.of()),
                                Map.of("id", "x2", "typeId", "RecoverySinkNode", "config", Map.of())),
                        "edges", List.of(Map.of("id", "e1", "sourceNodeId", "x1",
                                "sourcePortId", "out_done", "targetNodeId", "x2",
                                "targetPortId", "in_opt")))))
                .inputStorageNodeId(localNodeId)
                .inputPathText(mediaDir.toString())
                .sourceFileAction("NONE")
                .build());
    }

    private PipelineRun newQueuedRun(PipelineJob job) {
        // 模拟重启前已经存在的历史记录；旧图不允许再通过启动接口创建运行。
        return runRepository.saveAndFlush(PipelineRun.builder().jobId(job.getId())
                .status(PipelineRunStatus.QUEUED).triggerType(RunTriggerType.MANUAL)
                .graphDefinitionSnapshot(job.getGraphDefinition())
                .inputStorageNodeIdSnapshot(localNodeId).inputPathSnapshot(mediaDir.toString())
                .sourceFileActionSnapshot("NONE").build());
    }

    /** 构造"历史真实状态"：终态 Run 对应的 Job 兼容投影（恢复绝不触碰终态投影） */
    private void setJobStatus(UUID jobId, String status) {
        PipelineJob job = jobRepository.findById(jobId).orElseThrow();
        job.setStatus(status);
        jobRepository.save(job);
    }

    private PipelineRunService runService() {
        return ctx.getBean(PipelineRunService.class);
    }

    private com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellationService() {
        return ctx.getBean(com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService.class);
    }

    /** 把 QUEUED Run 置为 CANCELLING（模拟"取消请求已提交、尚未收敛即崩溃"） */
    private PipelineRun toCancelling(PipelineRun run) {
        PipelineRun managed = runRepository.findById(run.getId()).orElseThrow();
        managed.setStatus(PipelineRunStatus.CANCELLING);
        managed.setStartedAt(LocalDateTime.now().minusMinutes(5).withNano(0));
        managed.setCancelRequestedAt(cancelRequestedAt);
        managed.setStatusMessage("用户请求取消");
        return runRepository.save(managed);
    }

    private PipelineTask newTask(UUID jobId, UUID runId, String path, String status) {
        return taskRepository.save(PipelineTask.builder()
                .jobId(jobId).runId(runId).filePath(path).status(status).build());
    }

    /** 历史记录夹具直接落库，不启动已退役的节点执行器。 */
    private final java.util.Map<UUID, java.util.concurrent.atomic.AtomicInteger> taskSeq = new java.util.concurrent.ConcurrentHashMap<>();

    private PipelineTaskNodeLog newRunningAttempt(UUID runId, UUID taskId, String nodeId, String logOutput) {
        int sequence = taskSeq.computeIfAbsent(taskId, k -> new java.util.concurrent.atomic.AtomicInteger())
                .incrementAndGet();
        return nodeLogRepository.saveAndFlush(PipelineTaskNodeLog.builder()
                .runId(runId).taskId(taskId).taskAttemptNo(1).triggerType("INITIAL")
                .nodeId(nodeId).nodeName("N-" + nodeId).nodeLabel("节点" + nodeId)
                .nodeAttemptNo(1).sequenceNo(sequence).status("RUNNING")
                .startTime(LocalDateTime.now().minusSeconds(10)).logOutput(logOutput).build());
    }

    /** PENDING Attempt（恢复语义要求 PENDING 也能被取消） */
    private PipelineTaskNodeLog newPendingAttempt(UUID runId, UUID taskId, String nodeId) {
        return nodeLogRepository.save(PipelineTaskNodeLog.builder()
                .runId(runId).taskId(taskId).nodeId(nodeId)
                .nodeName("N-" + nodeId).nodeLabel("节点" + nodeId)
                .status("PENDING").build());
    }

    private PipelineTaskNodeLog newFinishedAttempt(UUID runId, UUID taskId, String nodeId, String terminalStatus) {
        PipelineTaskNodeLog a = newRunningAttempt(runId, taskId, nodeId, "synthetic log");
        a.setStatus(terminalStatus);a.setEndTime(LocalDateTime.now());a.setDurationMs(5L);
        a.setErrorMessage(terminalStatus.equals("FAILED") ? "历史失败" : null);
        return nodeLogRepository.saveAndFlush(a);
    }

    /** 独立事务全新读取（验证数据库真实状态） */
    private PipelineRun freshRun(UUID runId) {
        return transactionTemplate.execute(tx -> runRepository.findById(runId).orElseThrow());
    }

    private PipelineTask freshTask(UUID taskId) {
        return transactionTemplate.execute(tx -> taskRepository.findById(taskId).orElseThrow());
    }

    private PipelineTaskNodeLog freshAttempt(UUID attemptId) {
        return transactionTemplate.execute(tx -> nodeLogRepository.findById(attemptId).orElseThrow());
    }

    /** Order-22 同款恢复入口：真实 bean、真实事务（非 Mockito） */
    private void runRecovery() {
        var recovery = new com.unifiedmedia.cms.config.PipelineStartupRecovery(
                taskRepository, jobRepository, runRepository, nodeLogRepository,
                cancellationService(), transactionTemplate);
        recovery.recoverOrphanedRuns();
    }

    // ==================== 场景 1：CANCELLING + RUNNING Task/Attempt ====================

    @Test
    @DisplayName("场景1：CANCELLING Run 重启恢复 → Run/Task/Attempt 全 CANCELLED（取消语义，errorMessage 空）")
    void cancellingRunWithRunningChildrenRecoversToCancelled() {
        PipelineJob job = newJob();
        PipelineRun run = toCancelling(newQueuedRun(job));
        PipelineTask task = newTask(job.getId(), run.getId(), "/c1.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog attempt = newRunningAttempt(run.getId(), task.getId(), "x1", "节点执行中日志");

        runRecovery();

        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getCancelRequestedAt()).isEqualTo(cancelRequestedAt); // 保留首次取消时间
        assertThat(after.getStatusMessage()).isEqualTo("用户请求取消");          // 保留取消语义
        assertThat(after.getErrorMessage()).isNull();                          // 取消不是错误

        PipelineTask afterTask = freshTask(task.getId());
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(afterTask.getErrorMessage()).isNull(); // Task 取消不写错误信息
        assertThat(afterTask.getCurrentAttemptNo()).isEqualTo(1); // attemptNo 不递增

        PipelineTaskNodeLog afterAttempt = freshAttempt(attempt.getId());
        assertThat(afterAttempt.getStatus()).isEqualTo("CANCELLED");
        assertThat(afterAttempt.getEndTime()).isNotNull();
        assertThat(afterAttempt.getDurationMs()).isNotNull(); // 按 startTime 补齐
        assertThat(afterAttempt.getLogOutput()).isEqualTo("节点执行中日志"); // 历史字段保留
        assertThat(afterAttempt.getNodeAttemptNo()).isEqualTo(1); // 不递增

        // Job 兼容投影 → CANCELLED
        PipelineJob afterJob = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(afterJob.getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(afterJob.getErrorMessage()).isNull();
    }

    // ==================== 场景 2：CANCELLING + PENDING/QUEUED Task + PENDING Attempt ====================

    @Test
    @DisplayName("场景2：CANCELLING Run 的 PENDING/QUEUED Task 与 PENDING Attempt → CANCELLED")
    void cancellingRunWithUnstartedChildrenRecoversToCancelled() {
        PipelineJob job = newJob();
        PipelineRun run = toCancelling(newQueuedRun(job));
        PipelineTask pending = newTask(job.getId(), run.getId(), "/c2-p.txt", PipelineTaskStatus.PENDING.name());
        PipelineTask queued = newTask(job.getId(), run.getId(), "/c2-q.txt", PipelineTaskStatus.QUEUED.name());
        PipelineTaskNodeLog pendingAttempt = newPendingAttempt(run.getId(), pending.getId(), "x1");

        runRecovery();

        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(freshTask(pending.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(freshTask(queued.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(freshAttempt(pendingAttempt.getId()).getStatus()).isEqualTo("CANCELLED");
    }

    // ==================== 场景 3：CANCELLING Run 的终态 Attempt 不触碰 ====================

    @Test
    @DisplayName("场景3：CANCELLING Run 恢复时，已 SUCCESS/FAILED 的 Attempt 历史保留、绝不覆盖")
    void cancellingRunPreservesTerminalAttempts() {
        PipelineJob job = newJob();
        PipelineRun run = toCancelling(newQueuedRun(job));
        PipelineTask task = newTask(job.getId(), run.getId(), "/c3.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog successAttempt = newFinishedAttempt(run.getId(), task.getId(), "s1", "SUCCESS");
        PipelineTaskNodeLog failedAttempt = newFinishedAttempt(run.getId(), task.getId(), "f1", "FAILED");
        PipelineTaskNodeLog runningAttempt = newRunningAttempt(run.getId(), task.getId(), "x1", "进行中");

        runRecovery();

        // 终态 Attempt 原样保留
        PipelineTaskNodeLog s1 = freshAttempt(successAttempt.getId());
        assertThat(s1.getStatus()).isEqualTo("SUCCESS");
        assertThat(s1.getEndTime()).isEqualTo(successAttempt.getEndTime());
        assertThat(s1.getDurationMs()).isEqualTo(successAttempt.getDurationMs());
        PipelineTaskNodeLog f1 = freshAttempt(failedAttempt.getId());
        assertThat(f1.getStatus()).isEqualTo("FAILED");
        assertThat(f1.getErrorMessage()).isEqualTo("历史失败");
        // 只有 RUNNING Attempt 被取消
        assertThat(freshAttempt(runningAttempt.getId()).getStatus()).isEqualTo("CANCELLED");
        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
    }

    // ==================== 场景 4：已 CANCELLED Run 残留清理 ====================

    @Test
    @DisplayName("场景4：已 CANCELLED Run 残留活动子项 → 子项清理，Run 终态字段不改写")
    void cancelledRunResidueCleanedWithoutTouchingRunFields() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);
        // 模拟历史：Run 已 CANCELLED（含真实终态字段），但崩溃留下了活动子项
        LocalDateTime finishedAt = LocalDateTime.now().minusMinutes(3).withNano(0);
        PipelineRun managed = runRepository.findById(run.getId()).orElseThrow();
        managed.setStatus(PipelineRunStatus.CANCELLED);
        managed.setStartedAt(LocalDateTime.now().minusMinutes(10).withNano(0));
        managed.setCancelRequestedAt(cancelRequestedAt);
        managed.setFinishedAt(finishedAt);
        managed.setStatusMessage("早前取消原因");
        runRepository.save(managed);
        PipelineTask task = newTask(job.getId(), run.getId(), "/c4.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog attempt = newRunningAttempt(run.getId(), task.getId(), "x1", "崩溃时日志");

        runRecovery();

        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(after.getFinishedAt()).isEqualTo(finishedAt);           // 不覆盖
        assertThat(after.getCancelRequestedAt()).isEqualTo(cancelRequestedAt); // 不覆盖
        assertThat(after.getStatusMessage()).isEqualTo("早前取消原因");       // 不覆盖
        assertThat(after.getErrorMessage()).isNull();

        assertThat(freshTask(task.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        PipelineTaskNodeLog afterAttempt = freshAttempt(attempt.getId());
        assertThat(afterAttempt.getStatus()).isEqualTo("CANCELLED");
        assertThat(afterAttempt.getLogOutput()).isEqualTo("崩溃时日志");
    }

    // ==================== 场景 5：双重恢复完全幂等 ====================

    @Test
    @DisplayName("场景5：二次恢复完全幂等 — 时间戳/状态/字段零改动、不抛异常")
    void doubleRecoveryIsFullyIdempotent() {
        PipelineJob job = newJob();
        PipelineRun cancelling = toCancelling(newQueuedRun(job));
        PipelineTask cancellingTask = newTask(job.getId(), cancelling.getId(), "/c5a.txt",
                PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog cancellingAttempt = newRunningAttempt(cancelling.getId(), cancellingTask.getId(), "x1", null);

        PipelineRun residue = newQueuedRun(newJob());
        LocalDateTime residueFinishedAt = LocalDateTime.now().minusMinutes(2).withNano(0);
        PipelineRun residueManaged = runRepository.findById(residue.getId()).orElseThrow();
        residueManaged.setStatus(PipelineRunStatus.CANCELLED);
        residueManaged.setCancelRequestedAt(cancelRequestedAt);
        residueManaged.setFinishedAt(residueFinishedAt);
        residueManaged.setStatusMessage("第一次取消");
        runRepository.save(residueManaged);
        PipelineTask residueTask = newTask(residue.getJobId(), residue.getId(), "/c5b.txt",
                PipelineTaskStatus.RUNNING.name());

        runRecovery();
        PipelineRun afterFirst = freshRun(cancelling.getId());
        PipelineTaskNodeLog attemptAfterFirst = freshAttempt(cancellingAttempt.getId());
        PipelineRun residueAfterFirst = freshRun(residue.getId());

        runRecovery(); // 第二次

        // CANCELLING 恢复结果不变
        PipelineRun afterSecond = freshRun(cancelling.getId());
        assertThat(afterSecond.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(afterSecond.getFinishedAt()).isEqualTo(afterFirst.getFinishedAt());
        PipelineTaskNodeLog attemptAfterSecond = freshAttempt(cancellingAttempt.getId());
        assertThat(attemptAfterSecond.getStatus()).isEqualTo("CANCELLED");
        assertThat(attemptAfterSecond.getEndTime()).isEqualTo(attemptAfterFirst.getEndTime());
        assertThat(attemptAfterSecond.getDurationMs()).isEqualTo(attemptAfterFirst.getDurationMs());

        // 残留清理后二次恢复不再改动
        PipelineRun residueAfterSecond = freshRun(residue.getId());
        assertThat(residueAfterSecond.getFinishedAt()).isEqualTo(residueAfterFirst.getFinishedAt());
        assertThat(residueAfterSecond.getCancelRequestedAt()).isEqualTo(residueAfterFirst.getCancelRequestedAt());
        assertThat(residueAfterSecond.getStatusMessage()).isEqualTo("第一次取消");
        assertThat(freshTask(residueTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
    }

    // ==================== 场景 6：普通 RUNNING Run → FAILED ====================

    @Test
    @DisplayName("场景6：普通 RUNNING Run 重启 → FAILED（服务重启导致执行中断），不伪装 CANCELLED")
    void plainRunningRunRecoversToFailed() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);
        PipelineRun managed = runRepository.findById(run.getId()).orElseThrow();
        managed.setStatus(PipelineRunStatus.RUNNING);
        managed.setStartedAt(LocalDateTime.now().minusMinutes(5).withNano(0));
        runRepository.save(managed);
        PipelineTask task = newTask(job.getId(), run.getId(), "/c6.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog attempt = newRunningAttempt(run.getId(), task.getId(), "x1", "中断前日志");

        runRecovery();

        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getErrorMessage()).contains("服务重启导致执行中断");
        assertThat(after.getStatusMessage()).contains("服务重启导致执行中断");
        assertThat(after.getCancelRequestedAt()).isNull(); // 无取消请求

        PipelineTask afterTask = freshTask(task.getId());
        assertThat(afterTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(afterTask.getErrorMessage()).contains("服务重启导致执行中断");

        PipelineTaskNodeLog afterAttempt = freshAttempt(attempt.getId());
        assertThat(afterAttempt.getStatus()).isEqualTo("FAILED"); // 不伪装成 CANCELLED
        assertThat(afterAttempt.getErrorMessage()).contains("服务重启导致执行中断");
        assertThat(afterAttempt.getEndTime()).isNotNull();
        assertThat(afterAttempt.getDurationMs()).isNotNull();
        assertThat(afterAttempt.getLogOutput()).isEqualTo("中断前日志"); // 历史字段保留

        PipelineJob afterJob = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(afterJob.getStatus()).isEqualTo(PipelineRunStatus.FAILED.name());
    }

    // ==================== 场景 7：普通 QUEUED Run → FAILED ====================

    @Test
    @DisplayName("场景7：普通 QUEUED Run 重启 → FAILED（未启动也按中断处理）")
    void plainQueuedRunRecoversToFailed() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job); // 保持 QUEUED
        PipelineTask task = newTask(job.getId(), run.getId(), "/c7.txt", PipelineTaskStatus.QUEUED.name());

        runRecovery();

        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getErrorMessage()).contains("服务重启导致执行中断");
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(freshTask(task.getId()).getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(freshRun(run.getId()).getCancelRequestedAt()).isNull();
    }

    // ==================== 场景 8：混合状态同库恢复、互不误伤 ====================

    @Test
    @DisplayName("场景8：同库 CANCELLING/CANCELLED/RUNNING/SUCCESS/FAILED/PENDING_ARBITRATION 一次恢复 — 各自语义、零交叉污染")
    void mixedRunsRecoverIndependently() {
        PipelineJob cancellingJob = newJob();
        PipelineRun cancellingRun = toCancelling(newQueuedRun(cancellingJob));
        PipelineTask cancellingTask = newTask(cancellingJob.getId(), cancellingRun.getId(),
                "/c8a.txt", PipelineTaskStatus.RUNNING.name());

        PipelineJob plainJob = newJob();
        PipelineRun plainRun = newQueuedRun(plainJob);
        PipelineRun plainManaged = runRepository.findById(plainRun.getId()).orElseThrow();
        plainManaged.setStatus(PipelineRunStatus.RUNNING);
        plainManaged.setStartedAt(LocalDateTime.now().minusMinutes(1).withNano(0));
        runRepository.save(plainManaged);
        PipelineTask plainTask = newTask(plainJob.getId(), plainRun.getId(),
                "/c8b.txt", PipelineTaskStatus.RUNNING.name());

        // 终态 FAILED Run + 残留 RUNNING Task（历史数据 — 恢复绝不触碰）
        PipelineJob failedJob = newJob();
        PipelineRun failedRun = newQueuedRun(failedJob);
        PipelineRun failedManaged = runRepository.findById(failedRun.getId()).orElseThrow();
        failedManaged.setStatus(PipelineRunStatus.FAILED);
        failedManaged.setStartedAt(LocalDateTime.now().minusMinutes(8).withNano(0));
        failedManaged.setFinishedAt(LocalDateTime.now().minusMinutes(7).withNano(0));
        failedManaged.setErrorMessage("历史失败原因");
        runRepository.save(failedManaged);
        setJobStatus(failedJob.getId(), PipelineRunStatus.FAILED.name());
        PipelineTask failedRunTask = newTask(failedJob.getId(), failedRun.getId(),
                "/c8c.txt", PipelineTaskStatus.RUNNING.name());
        LocalDateTime failedFinishedBefore = freshRun(failedRun.getId()).getFinishedAt();

        // 终态 PENDING_ARBITRATION Run + 待裁决 Task（恢复绝不触碰）
        PipelineJob arbJob = newJob();
        PipelineRun arbRun = newQueuedRun(arbJob);
        PipelineRun arbManaged = runRepository.findById(arbRun.getId()).orElseThrow();
        arbManaged.setStatus(PipelineRunStatus.PENDING_ARBITRATION);
        arbManaged.setStartedAt(LocalDateTime.now().minusMinutes(6).withNano(0));
        arbManaged.setFinishedAt(LocalDateTime.now().minusMinutes(5).withNano(0));
        runRepository.save(arbManaged);
        setJobStatus(arbJob.getId(), PipelineRunStatus.PENDING_ARBITRATION.name());
        PipelineTask arbTask = newTask(arbJob.getId(), arbRun.getId(),
                "/c8d.txt", PipelineTaskStatus.PENDING_ARBITRATION.name());
        LocalDateTime arbFinishedBefore = freshRun(arbRun.getId()).getFinishedAt();

        // 已 CANCELLED 且无残留的 Run（二次恢复不得重复改动）
        PipelineJob cancelledJob = newJob();
        PipelineRun cancelledRun = newQueuedRun(cancelledJob);
        PipelineRun cancelledManaged = runRepository.findById(cancelledRun.getId()).orElseThrow();
        cancelledManaged.setStatus(PipelineRunStatus.CANCELLED);
        cancelledManaged.setStartedAt(LocalDateTime.now().minusMinutes(4).withNano(0));
        LocalDateTime cancelledFinishedAt = LocalDateTime.now().minusMinutes(3).withNano(0);
        cancelledManaged.setFinishedAt(cancelledFinishedAt);
        cancelledManaged.setCancelRequestedAt(cancelRequestedAt);
        cancelledManaged.setStatusMessage("更早的取消");
        runRepository.save(cancelledManaged);
        setJobStatus(cancelledJob.getId(), PipelineTaskStatus.CANCELLED.name());

        runRecovery();

        // CANCELLING → CANCELLED（取消语义）
        PipelineRun afterCancelling = freshRun(cancellingRun.getId());
        assertThat(afterCancelling.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(afterCancelling.getErrorMessage()).isNull();
        assertThat(freshTask(cancellingTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(freshTask(cancellingTask.getId()).getErrorMessage()).isNull();

        // 普通 RUNNING → FAILED（中断语义）
        PipelineRun afterPlain = freshRun(plainRun.getId());
        assertThat(afterPlain.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(afterPlain.getErrorMessage()).contains("服务重启导致执行中断");
        PipelineTask afterPlainTask = freshTask(plainTask.getId());
        assertThat(afterPlainTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(afterPlainTask.getErrorMessage()).contains("服务重启导致执行中断");

        // 终态 FAILED Run 与其子项完全不动（不写取消、不写中断）
        PipelineRun afterFailed = freshRun(failedRun.getId());
        assertThat(afterFailed.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(afterFailed.getFinishedAt()).isEqualTo(failedFinishedBefore);
        assertThat(afterFailed.getErrorMessage()).isEqualTo("历史失败原因");
        assertThat(freshTask(failedRunTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());

        // 终态 PENDING_ARBITRATION Run 与其子项完全不动
        PipelineRun afterArb = freshRun(arbRun.getId());
        assertThat(afterArb.getStatus()).isEqualTo(PipelineRunStatus.PENDING_ARBITRATION);
        assertThat(afterArb.getFinishedAt()).isEqualTo(arbFinishedBefore);
        assertThat(freshTask(arbTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        // 已 CANCELLED 无残留 Run：字段不改写
        PipelineRun afterCancelled = freshRun(cancelledRun.getId());
        assertThat(afterCancelled.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(afterCancelled.getFinishedAt()).isEqualTo(cancelledFinishedAt);
        assertThat(afterCancelled.getStatusMessage()).isEqualTo("更早的取消");

        // Job 投影各归其位
        assertThat(jobRepository.findById(cancellingJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(jobRepository.findById(plainJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.FAILED.name());
        assertThat(jobRepository.findById(failedJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineRunStatus.FAILED.name());
        assertThat(jobRepository.findById(arbJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());
        assertThat(jobRepository.findById(cancelledJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.CANCELLED.name());
    }

    // ==================== PLUGIN-03A.1：WARN 终态 Run 残留诊断 ====================

    @Test
    @DisplayName("PLUGIN-03A.1：WARN 终态 Run 名下残留活动 Task/Attempt 被恢复诊断计数（unconvergedRecords=true）")
    void warnTerminalRunResidualsCountedAsUnconverged() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);
        PipelineRun managed = runRepository.findById(run.getId()).orElseThrow();
        managed.setStatus(PipelineRunStatus.WARN);
        managed.setStartedAt(LocalDateTime.now().minusMinutes(2).withNano(0));
        managed.setFinishedAt(LocalDateTime.now().minusMinutes(1).withNano(0));
        runRepository.save(managed);
        setJobStatus(job.getId(), PipelineRunStatus.WARN.name());
        PipelineTask task = newTask(job.getId(), run.getId(), "/warn-residual.txt",
                PipelineTaskStatus.RUNNING.name());
        newRunningAttempt(run.getId(), task.getId(), "x1", "残留执行日志");

        // 恢复前：WARN 属于终态诊断范围（恢复查询已补 WARN）
        long beforeTasks = taskRepository.countActiveTasksOfTerminalRuns();
        long beforeAttempts = nodeLogRepository.countActiveAttemptsOfTerminalRuns();
        assertThat(beforeTasks).isGreaterThanOrEqualTo(1);
        assertThat(beforeAttempts).isGreaterThanOrEqualTo(1);

        runRecovery();

        // 恢复绝不触碰终态 Run 及其子项 —— 残留仍在，且仍被诊断计数（不误开放 retry）
        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.WARN);
        assertThat(freshTask(task.getId()).getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
        assertThat(taskRepository.countActiveTasksOfTerminalRuns()).isGreaterThanOrEqualTo(1);
        assertThat(nodeLogRepository.countActiveAttemptsOfTerminalRuns()).isGreaterThanOrEqualTo(1);
    }

    // ==================== 场景 9：LEGACY 数据 → FAILED（不伪装取消） ====================

    @Test
    @DisplayName("场景9：LEGACY（runId 为空）Task/Attempt → FAILED（中断语义），同库 CANCELLING Run 互不影响")
    void legacyRecordsFailWithoutFakeCancellation() throws Exception {
        // 仅在本测试的一次性库上放开 run_id 非空约束以构造真实 LEGACY 行
        // （不修改任何迁移脚本；该库测试结束后整体删除）
        String testDbUrl = ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME);
        try (Connection c = DriverManager.getConnection(testDbUrl, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("ALTER TABLE pipeline_tasks ALTER COLUMN run_id DROP NOT NULL");
        }

        PipelineJob legacyJob = newJob();
        PipelineTask legacyTask = taskRepository.save(PipelineTask.builder()
                .jobId(legacyJob.getId()).runId(null).filePath("/legacy.txt")
                .status(PipelineTaskStatus.RUNNING.name()).build());
        assertThat(legacyTask.getRunId()).isNull();
        PipelineTaskNodeLog legacyAttempt = newRunningAttempt(null, legacyTask.getId(), null, null);

        // 同库放入一个 CANCELLING Run，证明 LEGACY 恢复与 Run 恢复互不干扰
        PipelineJob runJob = newJob();
        PipelineRun cancellingRun = toCancelling(newQueuedRun(runJob));
        PipelineTask runTask = newTask(runJob.getId(), cancellingRun.getId(), "/c9.txt",
                PipelineTaskStatus.RUNNING.name());

        runRecovery();

        // LEGACY → FAILED（不伪装取消）
        PipelineTask afterLegacyTask = freshTask(legacyTask.getId());
        assertThat(afterLegacyTask.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(afterLegacyTask.getStatus()).isNotEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(afterLegacyTask.getErrorMessage()).contains("服务重启导致执行中断");
        PipelineTaskNodeLog afterLegacyAttempt = freshAttempt(legacyAttempt.getId());
        assertThat(afterLegacyAttempt.getStatus()).isEqualTo("FAILED");
        assertThat(afterLegacyAttempt.getErrorMessage()).contains("服务重启导致执行中断");
        assertThat(afterLegacyAttempt.getEndTime()).isNotNull();

        // CANCELLING Run 正常走取消恢复
        assertThat(freshRun(cancellingRun.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(freshTask(runTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
    }

    // ==================== 场景 10：Job 投影一致性与终态 Run 保护 ====================

    @Test
    @DisplayName("场景10：Job 投影一致 — CANCELLED/FAILED 各归其位；SUCCESS 终态 Run 及子项零触碰")
    void jobProjectionConsistencyAndTerminalRunsUntouched() {
        PipelineJob cancellingJob = newJob();
        PipelineRun cancellingRun = toCancelling(newQueuedRun(cancellingJob));
        newTask(cancellingJob.getId(), cancellingRun.getId(), "/c10a.txt", PipelineTaskStatus.RUNNING.name());

        // 终态 SUCCESS Run + SUCCESS Task（恢复绝不触碰）
        PipelineJob successJob = newJob();
        PipelineRun successRun = newQueuedRun(successJob);
        PipelineRun successManaged = runRepository.findById(successRun.getId()).orElseThrow();
        successManaged.setStatus(PipelineRunStatus.SUCCESS);
        successManaged.setStartedAt(LocalDateTime.now().minusMinutes(10).withNano(0));
        successManaged.setFinishedAt(LocalDateTime.now().minusMinutes(9).withNano(0));
        runRepository.save(successManaged);
        setJobStatus(successJob.getId(), PipelineTaskStatus.SUCCESS.name());
        PipelineTask successTask = newTask(successJob.getId(), successRun.getId(),
                "/c10b.txt", PipelineTaskStatus.SUCCESS.name());
        LocalDateTime successFinishedBefore = freshRun(successRun.getId()).getFinishedAt();

        runRecovery();

        assertThat(freshRun(cancellingRun.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(jobRepository.findById(cancellingJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(jobRepository.findById(cancellingJob.getId()).orElseThrow().getErrorMessage()).isNull();

        // SUCCESS 终态完全不动
        PipelineRun afterSuccess = freshRun(successRun.getId());
        assertThat(afterSuccess.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(afterSuccess.getFinishedAt()).isEqualTo(successFinishedBefore);
        assertThat(freshTask(successTask.getId()).getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        assertThat(jobRepository.findById(successJob.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    // ==================== 场景 11：取消 vs 恢复竞态（真实 Controller + 真实恢复并发） ====================

    @Test
    @DisplayName("场景11：取消 API 与启动恢复并发 — 最终只允许 CANCELLED，绝不 FAILED/振荡")
    void cancelVersusRecoveryRaceOnlyCancelled() throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = toCancelling(newQueuedRun(job)); // 取消请求已提交、尚未收敛
        PipelineTask task = newTask(job.getId(), run.getId(), "/c11.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog attempt = newRunningAttempt(run.getId(), task.getId(), "x1", null);

        var controller = ctx.getBean(com.unifiedmedia.cms.controller.PipelineRunController.class);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 线程A：真实 Controller 取消（对 CANCELLING/CANCELLED 都是幂等 200）
            Future<org.springframework.http.ResponseEntity<?>> cancelFuture = pool.submit(() -> {
                start.await();
                try {
                    return controller.cancelRun(run.getId(), new CancelRunRequest("竞态取消"));
                } finally {
                    done.countDown();
                }
            });
            // 线程B：启动恢复
            Future<?> recoveryFuture = pool.submit(() -> {
                start.await();
                try {
                    runRecovery();
                    return null;
                } finally {
                    done.countDown();
                }
            });

            start.countDown(); // 同时起跑
            org.springframework.http.ResponseEntity<?> resp = cancelFuture.get(30, TimeUnit.SECONDS);
            recoveryFuture.get(30, TimeUnit.SECONDS);
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(resp.getStatusCode().value()).isEqualTo(200); // 任何顺序都不该被拒
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        // 唯一合法终态：CANCELLED（绝不 FAILED、绝不残留 CANCELLING）
        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(after.getStatus()).isNotEqualTo(PipelineRunStatus.FAILED);
        assertThat(after.getErrorMessage()).isNull();
        assertThat(after.getCancelRequestedAt()).isNotNull();
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(freshTask(task.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(freshAttempt(attempt.getId()).getStatus()).isEqualTo("CANCELLED");
    }

    // ==================== 场景 12：双重恢复并发竞态（不死锁、只收敛一次） ====================

    @Test
    @DisplayName("场景12：两个恢复事务并发同一 CANCELLING Run — 无死锁、状态一致、幂等收敛")
    void concurrentDoubleRecoveryNoDeadlock() throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = toCancelling(newQueuedRun(job));
        PipelineTask task = newTask(job.getId(), run.getId(), "/c12.txt", PipelineTaskStatus.RUNNING.name());
        PipelineTaskNodeLog attempt = newRunningAttempt(run.getId(), task.getId(), "x1", null);

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> r1 = pool.submit(() -> {
                start.await();
                try {
                    runRecovery();
                    return null;
                } finally {
                    done.countDown();
                }
            });
            Future<?> r2 = pool.submit(() -> {
                start.await();
                try {
                    runRecovery();
                    return null;
                } finally {
                    done.countDown();
                }
            });

            start.countDown();
            r1.get(30, TimeUnit.SECONDS); // 不死锁：合理超时内完成，异常直接传播
            r2.get(30, TimeUnit.SECONDS);
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        PipelineRun after = freshRun(run.getId());
        assertThat(after.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(after.getFinishedAt()).isNotNull();
        assertThat(after.getCancelRequestedAt()).isEqualTo(cancelRequestedAt);
        assertThat(after.getStatusMessage()).isEqualTo("用户请求取消");
        assertThat(freshTask(task.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        PipelineTaskNodeLog afterAttempt = freshAttempt(attempt.getId());
        assertThat(afterAttempt.getStatus()).isEqualTo("CANCELLED");
        assertThat(afterAttempt.getEndTime()).isNotNull();
    }
}
