package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-06C.1 返工：markRunFailed / failAttemptedTask 失败收口的真实 PostgreSQL
 * 双事务交错证明（2026-11-06 审查 P1/P2 项）。
 * <p>
 * 与 {@link PipelineRunCancellationConcurrencyTest} 同一套一次性建库/销毁设施，
 * 完整 Spring 上下文 + 随机 scratch 库（mrfit_it_ 前缀），不使用 Testcontainers、
 * 不使用 Mockito 伪造持久化上下文 —— 所有一级缓存陈旧性结论都来自真实 Hibernate + PG。
 * <p>
 * 证明目标：
 * <ol>
 *   <li>取消先提交（CANCELLING 与 CANCELLED 两种状态）后，迟到的 markRunFailed
 *       绝不覆盖取消态、不动任务、不把 Job 投影打成 FAILED；</li>
 *   <li>取消与失败收口并发：统一 Job→Run 锁序下双事务有界完成，无死锁/锁超时，
 *       终态只允许合法组合（取消胜=CANCELLING/CANCELLED；失败胜=FAILED 且取消被 409 拒绝）；</li>
 *   <li>失败收口只把同 Run 的 PENDING/QUEUED 孤儿收敛为 CANCELLED，
 *       SUCCESS/WARN 兄弟与其他 Run 一律不触碰；</li>
 *   <li>真实持久化上下文探针：同一事务先 findById 水合 RUNNING、并发取消提交后，
 *       lockById 仍返回一级缓存中的陈旧 RUNNING —— 证明失败收口不能信任预读实体，
 *       服务必须以锁内标量权威状态决策（旧实现此用例 deterministically 失败）；</li>
 *   <li>failAttemptedTask 遵循 Job→Run→Task 锁序且取消意图优先。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners = MarkRunFailedConcurrencyIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MarkRunFailedConcurrencyIntegrationTest {

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "mrfit_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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
        registry.add("cms.organizer.automation-enabled", () -> "false");
        registry.add("cms.conversions.refresh.enabled", () -> "false");
        registry.add("cms.covers.refresh.enabled", () -> "false");
    }

    @Autowired PipelineRunService runService;
    @Autowired PipelineRunCancellationService cancellationService;
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired TransactionTemplate transactionTemplate;

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropTestDatabase(); }
    }

    static void dropTestDatabase() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    // ==================== 测试数据构造 ====================

    private PipelineJob newJob() {
        return jobRepository.save(PipelineJob.builder()
                .name("IT-MRF-Job-" + UUID.randomUUID().toString().substring(0, 8))
                .status(PipelineTaskStatus.PENDING.name())
                .bookOperation(new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                        new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(), null, null,
                            new com.unifiedmedia.cms.product.BookOperationPlan.CoverRefresh(UUID.randomUUID(),
                                com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults().withRecipe(
                                    new com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe("text-cover", "1.2.0", "TextCover", Map.of())),
                                false, UUID.randomUUID(), "/isolated-output", "cover.png")),
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}))
                .sourceFileAction("NONE")
                .build());
    }

    private PipelineRun newQueuedRun(PipelineJob job) {
        return runService.createRun(job.getId(), RunTriggerType.MANUAL);
    }

    private PipelineRun claimRunning(PipelineJob job) {
        PipelineRun run = newQueuedRun(job);
        PipelineRunService.RunExecutionClaim claim = runService.claimForExecution(run.getId());
        assertThat(claim.claimed()).isTrue();
        return claim.run();
    }

    private PipelineTask seedTask(PipelineRun run, String status, String file) {
        return taskRepository.save(PipelineTask.builder()
                .jobId(run.getJobId()).runId(run.getId())
                .filePath("/it-fixtures/" + file)
                // ck_task_input_hash：NULL 或 64 位小写十六进制
                .inputContentHash(shaLikeHash(run.getId() + "/" + file))
                .currentAttemptNo(1).status(status).build());
    }

    private static String shaLikeHash(String seed) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private PipelineRun freshRun(UUID runId) {
        return transactionTemplate.execute(tx -> runRepository.findById(runId).orElseThrow());
    }

    private PipelineTask freshTask(UUID taskId) {
        return transactionTemplate.execute(tx -> taskRepository.findById(taskId).orElseThrow());
    }

    private PipelineJob freshJob(UUID jobId) {
        return transactionTemplate.execute(tx -> jobRepository.findById(jobId).orElseThrow());
    }

    // ==================== 场景 1：取消先提交，迟到失败收口不得覆盖 ====================

    @Test
    @DisplayName("场景1：取消先提交（CANCELLING→CANCELLED 与 QUEUED→CANCELLED），迟到 markRunFailed 不覆盖、不动任务、不打 FAILED 投影")
    void cancelCommitsFirstThenLateFailureClosureKeepsCancellation() {
        PipelineJob job = newJob();
        PipelineRun run = claimRunning(job);
        PipelineTask pending = seedTask(run, "PENDING", "pending.txt");
        PipelineTask queued = seedTask(run, "QUEUED", "queued.txt");
        PipelineTask success = seedTask(run, "SUCCESS", "success.txt");

        // 1a. RUNNING → CANCELLING 先提交
        var cancelling = cancellationService.cancel(run.getId(), "用户先取消");
        assertThat(cancelling.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);

        // 1b. 迟到的执行器失败收口（独立新事务，干净持久化上下文）
        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(run.getId(), "迟到的执行器异常"));

        PipelineRun afterLateFailure = freshRun(run.getId());
        assertThat(afterLateFailure.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        assertThat(afterLateFailure.getErrorMessage()).isNull();
        assertThat(afterLateFailure.getCancelRequestedAt()).isNotNull();
        // 任务一律未被失败收口触碰
        assertThat(freshTask(pending.getId()).getStatus()).isEqualTo("PENDING");
        assertThat(freshTask(queued.getId()).getStatus()).isEqualTo("QUEUED");
        assertThat(freshTask(success.getId()).getStatus()).isEqualTo("SUCCESS");
        // Job 投影保持 CANCELLING 的兼容态 RUNNING，不是 FAILED
        PipelineJob jobAfter = freshJob(job.getId());
        assertThat(jobAfter.getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
        assertThat(jobAfter.getErrorMessage()).isNull();

        // 1c. 取消收敛到 CANCELLED 后，失败收口依然不能覆盖
        var completion = cancellationService.tryCompleteCancellation(run.getId());
        assertThat(completion.isCompleted()).isTrue();
        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(run.getId(), "又一次迟到失败"));
        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(freshRun(run.getId()).getErrorMessage()).isNull();
        assertThat(freshJob(job.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());

        // 1d. QUEUED 同步取消（直接 CANCELLED）同样免疫
        PipelineJob job2 = newJob();
        PipelineRun queuedRun = newQueuedRun(job2);
        cancellationService.cancel(queuedRun.getId(), "排队即取消");
        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(queuedRun.getId(), "排队期失败"));
        assertThat(freshRun(queuedRun.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        assertThat(freshJob(job2.getId()).getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
    }

    // ==================== 场景 2：取消 vs 失败收口并发，有界完成、无相反锁顺序 ====================

    @Test
    @DisplayName("场景2：取消 vs markRunFailed 双事务真实竞争 ×3 — 有界完成、无死锁，终态只允许合法组合")
    void concurrentCancelVsFailureClosureBoundedAndLegal() throws Exception {
        for (int round = 1; round <= 3; round++) {
            assertOneFailureRaceRound(round);
        }
    }

    private void assertOneFailureRaceRound(int round) throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = claimRunning(job);
        PipelineTask orphan = seedTask(run, "PENDING", "race-" + round + ".txt");

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        AtomicReference<Throwable> failureError = new AtomicReference<>();
        AtomicReference<Throwable> cancelError = new AtomicReference<>();
        try {
            Future<?> failureFuture = pool.submit(() -> {
                start.await();
                transactionTemplate.executeWithoutResult(tx ->
                        runService.markRunFailed(run.getId(), "并发失败收口-" + round));
                return null;
            });
            Future<?> cancelFuture = pool.submit(() -> {
                start.await();
                try {
                    transactionTemplate.executeWithoutResult(tx ->
                            cancellationService.cancel(run.getId(), "并发取消-" + round));
                } catch (RuntimeException e) {
                    cancelError.set(e);
                }
                return null;
            });

            start.countDown();
            // 有界完成：死锁/相反锁顺序会以锁超时或 future 超时暴露（禁止用重试掩盖）
            failureFuture.get(30, TimeUnit.SECONDS);
            cancelFuture.get(30, TimeUnit.SECONDS);
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

            PipelineRun finalRun = freshRun(run.getId());
            PipelineTask finalTask = freshTask(orphan.getId());
            PipelineJob finalJob = freshJob(job.getId());

            if (finalRun.getStatus() == PipelineRunStatus.FAILED) {
                // 失败收口先获 Job 锁：Run=FAILED，随后取消必须被终态守卫拒绝（409 语义）
                assertThat(cancelError.get()).isInstanceOf(RunCancellationRejectedException.class);
                assertThat(finalRun.getErrorMessage()).isNotBlank();
                // 同 Run 孤儿随失败收口进入 CANCELLED（绝不 FAILED），不带 errorMessage
                assertThat(finalTask.getStatus()).isEqualTo("CANCELLED");
                assertThat(finalTask.getErrorMessage()).isNull();
                assertThat(finalJob.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
            } else {
                // 取消先获 Job 锁：CANCELLING 或已收敛 CANCELLED，失败收口静默让位
                assertThat(finalRun.getStatus()).isIn(PipelineRunStatus.CANCELLING, PipelineRunStatus.CANCELLED);
                assertThat(cancelError.get()).isNull();
                assertThat(finalRun.getErrorMessage()).isNull();
                assertThat(finalTask.getStatus()).isIn("PENDING", "CANCELLED");
                assertThat(finalJob.getStatus()).isIn(
                        PipelineTaskStatus.RUNNING.name(), PipelineTaskStatus.CANCELLED.name());
            }
            // 通用不变量：任何分支都不允许出现的非法结果
            assertThat(finalRun.getStatus()).isNotEqualTo(PipelineRunStatus.RUNNING);
            assertThat(finalTask.getStatus()).isNotEqualTo("FAILED");
            assertThat(finalTask.getStatus()).isNotEqualTo("RUNNING");
            assertThat(failureError.get()).isNull();
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================== 场景 3：孤儿收敛隔离 ====================

    @Test
    @DisplayName("场景3：失败收口只收敛本 Run 的 PENDING/QUEUED 孤儿；SUCCESS/WARN 兄弟与其他 Run 不触碰")
    void orphanConvergenceIsScopedToSameRun() {
        PipelineJob job1 = newJob();
        PipelineRun run1 = claimRunning(job1);
        PipelineTask p1 = seedTask(run1, "PENDING", "r1-pending.txt");
        PipelineTask q1 = seedTask(run1, "QUEUED", "r1-queued.txt");
        PipelineTask ok = seedTask(run1, "SUCCESS", "r1-success.txt");
        PipelineTask warn = seedTask(run1, "WARN", "r1-warn.txt");

        PipelineJob job2 = newJob();
        PipelineRun run2 = newQueuedRun(job2);
        PipelineTask otherPending = seedTask(run2, "PENDING", "r2-pending.txt");

        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(run1.getId(), "调度边界异常"));

        // 本 Run：Run FAILED + 安全原因 + finishedAt
        PipelineRun failedRun = freshRun(run1.getId());
        assertThat(failedRun.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(failedRun.getErrorMessage()).isEqualTo("调度边界异常");
        assertThat(failedRun.getFinishedAt()).isNotNull();

        for (PipelineTask converged : List.of(freshTask(p1.getId()), freshTask(q1.getId()))) {
            assertThat(converged.getStatus()).isEqualTo("CANCELLED");
            assertThat(converged.getErrorMessage()).isNull(); // 孤儿收口不是任务错误
            @SuppressWarnings("unchecked")
            Map<String, Object> termination = (Map<String, Object>)
                    converged.getOrganizationOutcome().get("termination");
            assertThat(termination).containsEntry(
                    "origin", PipelineRunCancellationService.ORIGIN_RUN_FAILURE);
            assertThat(termination.get("reason").toString()).contains("调度边界异常");
        }
        // 终态兄弟不动
        assertThat(freshTask(ok.getId()).getStatus()).isEqualTo("SUCCESS");
        assertThat(freshTask(warn.getId()).getStatus()).isEqualTo("WARN");

        // 其他 Run 及其任务、Job 投影一律不动
        assertThat(freshRun(run2.getId()).getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
        assertThat(freshTask(otherPending.getId()).getStatus()).isEqualTo("PENDING");
        assertThat(freshJob(job2.getId()).getStatus()).isEqualTo(PipelineTaskStatus.QUEUED.name());

        // 本 Run Job 投影 FAILED + 原因
        PipelineJob failedJob = freshJob(job1.getId());
        assertThat(failedJob.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(failedJob.getErrorMessage()).isEqualTo("调度边界异常");

        // 幂等：再次收口不改写、不重复产生副作用
        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(run1.getId(), "重复失败信号"));
        assertThat(freshRun(run1.getId()).getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(freshTask(p1.getId()).getStatus()).isEqualTo("CANCELLED");
    }

    // ==================== 场景 4：真实持久化上下文陈旧探针（旧实现确定性失败） ====================

    @Test
    @DisplayName("场景4：同事务预读 RUNNING 后并发取消提交 — lockById 仍给陈旧实体；失败收口以锁内标量权威状态决策，不覆盖 CANCELLING")
    void stalePersistenceContextCannotTurnCancellingIntoFailed() throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = claimRunning(job);
        seedTask(run, "PENDING", "stale.txt");

        CountDownLatch hydrated = new CountDownLatch(1);
        CountDownLatch cancelCommitted = new CountDownLatch(1);
        AtomicReference<PipelineRunStatus> staleLockView = new AtomicReference<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // 事务 A：先水合 Run，等待取消提交后，在【同一持久化上下文】内执行失败收口
            Future<?> txA = pool.submit(() -> transactionTemplate.executeWithoutResult(tx -> {
                PipelineRun preloaded = runRepository.findById(run.getId()).orElseThrow();
                assertThat(preloaded.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
                hydrated.countDown();
                // 确定性交错（不使用 sleep）：等待取消事务提交后再继续本事务
                try {
                    cancelCommitted.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                // ★ 真实一级缓存语义：FOR UPDATE 拿到行锁，但返回的仍是缓存中的陈旧 RUNNING
                PipelineRun locked = runRepository.lockById(run.getId()).orElseThrow();
                staleLockView.set(locked.getStatus());
                // 服务调用加入本事务（PROPAGATION_REQUIRED），面对同一个被污染的持久化上下文
                runService.markRunFailed(run.getId(), "污染上下文里的失败信号");
            }));

            assertThat(hydrated.await(10, TimeUnit.SECONDS)).isTrue();
            // 事务 B：取消在 A 持锁等待期间完整提交 RUNNING → CANCELLING
            var cancelled = cancellationService.cancel(run.getId(), "交错取消");
            assertThat(cancelled.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
            cancelCommitted.countDown();

            txA.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        // 探针事实：lockById 在预读污染下确实返回陈旧 RUNNING（证明为何不能信任预读实体）
        assertThat(staleLockView.get()).isEqualTo(PipelineRunStatus.RUNNING);
        // 权威结果：失败收口不得把已提交的 CANCELLING 改写成 FAILED
        PipelineRun authoritative = freshRun(run.getId());
        assertThat(authoritative.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        assertThat(authoritative.getErrorMessage()).isNull();
        assertThat(freshJob(job.getId()).getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
    }

    // ==================== 场景 5：failAttemptedTask 锁序与取消优先 ====================

    @Test
    @DisplayName("场景5：failAttemptedTask 正常落 FAILED+原因；CANCELLING 后静默让位；并发取消有界无死锁")
    void failAttemptedTaskRespectsLockOrderAndCancellation() throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = claimRunning(job);
        PipelineTask target = seedTask(run, "PENDING", "pre-begin.txt");

        // 5a. 正常 pre-begin 失败：Task FAILED + 安全原因 + EXECUTION_PRE_BEGIN 事实；Run 保持 RUNNING
        transactionTemplate.executeWithoutResult(tx ->
                runService.failAttemptedTask(run.getId(), target.getId(), "所选本地路径不存在或无法访问"));
        PipelineTask failed = freshTask(target.getId());
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorMessage()).isEqualTo("所选本地路径不存在或无法访问");
        @SuppressWarnings("unchecked")
        Map<String, Object> failure = (Map<String, Object>)
                failed.getOrganizationOutcome().get("executionFailure");
        assertThat(failure).containsEntry(
                "origin", PipelineRunCancellationService.ORIGIN_PRE_BEGIN_FAILURE);
        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.RUNNING);

        // 5b. 取消先提交后，另一目标任务的 pre-begin 失败静默让位
        PipelineTask sibling = seedTask(run, "PENDING", "sibling.txt");
        cancellationService.cancel(run.getId(), "取消优先");
        assertThat(freshRun(run.getId()).getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        transactionTemplate.executeWithoutResult(tx ->
                runService.failAttemptedTask(run.getId(), sibling.getId(), "迟到的来源缺失"));
        PipelineTask untouched = freshTask(sibling.getId());
        assertThat(untouched.getStatus()).isEqualTo("PENDING");
        assertThat(untouched.getErrorMessage()).isNull();
        if (untouched.getOrganizationOutcome() != null) {
            assertThat(untouched.getOrganizationOutcome()).doesNotContainKey("executionFailure");
        }

        // 5c. 并发：取消 vs failAttemptedTask ×3，有界完成、无死锁、终态合法
        for (int round = 1; round <= 3; round++) {
            PipelineJob raceJob = newJob();
            PipelineRun raceRun = claimRunning(raceJob);
            PipelineTask raceTask = seedTask(raceRun, "PENDING", "race-task-" + round + ".txt");
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            AtomicReference<Throwable> cancelError = new AtomicReference<>();
            try {
                Future<?> failureFuture = pool.submit(() -> {
                    start.await();
                    transactionTemplate.executeWithoutResult(tx ->
                            runService.failAttemptedTask(raceRun.getId(), raceTask.getId(), "并发 pre-begin 失败"));
                    return null;
                });
                Future<?> cancelFuture = pool.submit(() -> {
                    start.await();
                    try {
                        transactionTemplate.executeWithoutResult(tx ->
                                cancellationService.cancel(raceRun.getId(), "并发取消"));
                    } catch (RuntimeException e) {
                        cancelError.set(e);
                    }
                    return null;
                });
                start.countDown();
                failureFuture.get(30, TimeUnit.SECONDS);
                cancelFuture.get(30, TimeUnit.SECONDS);
                pool.shutdown();
                assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

                PipelineRunStatus finalStatus = freshRun(raceRun.getId()).getStatus();
                String finalTaskStatus = freshTask(raceTask.getId()).getStatus();
                if (finalStatus == PipelineRunStatus.FAILED) {
                    // failAttemptedTask 本身不改 Run；Run 变 FAILED 只会出现在失败收口路径，
                    // 本场景两个入口仅 cancel/pre-begin，因此 Run 不允许是 FAILED
                    throw new AssertionError("pre-begin 竞争不应把 Run 置为 FAILED: " + finalStatus);
                }
                assertThat(finalStatus).isIn(PipelineRunStatus.CANCELLING, PipelineRunStatus.CANCELLED);
                assertThat(finalTaskStatus).isIn("PENDING", "FAILED", "CANCELLED");
                assertThat(cancelError.get()).isNull();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ==================== 场景 6：不存在 Run 的防御性静默 ====================

    @Test
    @DisplayName("场景6：Run 不存在时两个失败收口均静默返回，不抛异常、无写入")
    void unknownRunIsNoOp() {
        UUID ghost = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(tx ->
                runService.markRunFailed(ghost, "x"));
        transactionTemplate.executeWithoutResult(tx ->
                runService.failAttemptedTask(ghost, UUID.randomUUID(), "x"));
        assertThat(runRepository.findById(ghost)).isEmpty();
    }
}
