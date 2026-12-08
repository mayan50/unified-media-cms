package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import org.junit.jupiter.api.AfterAll;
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
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-06B.1A 真实 PostgreSQL 定向并发测试 — 取消 vs 执行权领取竞态的数据库级证明。
 * <p>
 * 完整 Spring 上下文 + 一次性数据库（dev06b_it_ 前缀，只删除自己创建的库），
 * 复用 PipelineRunIntegrationTest 的建库/销毁方式（IT_ADMIN_URL/USERNAME/PASSWORD，
 * 测试完成 DROP DATABASE，JVM shutdown hook 兜底）。不引入 Testcontainers。
 * <p>
 * 覆盖五类场景：
 * <ol>
 *   <li>QUEUED 真实领取：返回对象必须是数据库更新后的权威实体
 *       （RUNNING + startedAt 非空）——未修复一级缓存陈旧实体问题时本测试失败；</li>
 *   <li>取消先提交、worker 后领取：领取失败，Run 保持 CANCELLED，投影 CANCELLED；</li>
 *   <li>worker 先领取、取消后执行：最终 CANCELLING，投影保持 RUNNING；</li>
 *   <li>两个独立事务真实竞争（latch 控制起点，禁止 sleep 猜顺序）：
 *       只允许"取消获胜→CANCELLED+claim=false"或"worker 获胜→CANCELLING+claim=true"，
 *       重复 3 次确认稳定；</li>
 *   <li>RUNNING 重入：startedAt 不被覆盖（freshlyClaimed=false）。</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
        listeners=PipelineRunCancellationConcurrencyTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class PipelineRunCancellationConcurrencyTest {

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "dev06b_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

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

    @Autowired PipelineRunService runService;
    @Autowired PipelineRunCancellationService cancellationService;
    @Autowired PipelineJobRepository jobRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired TransactionTemplate transactionTemplate;

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) {dropTestDatabase();}
    }

    static void dropTestDatabase() {
        // 显式清理：即使测试异常退出，JVM shutdown hook 也会兜底删除
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    // ==================== 测试数据构造（不经过执行链路，纯状态竞态验证） ====================

    private PipelineJob newJob() {
        return jobRepository.save(PipelineJob.builder()
                .name("IT-Job-" + UUID.randomUUID().toString().substring(0, 8))
                .status(PipelineTaskStatus.PENDING.name())
                .bookOperation(new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                        new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(),null,null,
                            new com.unifiedmedia.cms.product.BookOperationPlan.CoverRefresh(UUID.randomUUID(),
                                com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults().withRecipe(
                                    new com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe("text-cover","1.2.0","TextCover",java.util.Map.of())),
                                false,UUID.randomUUID(),"/isolated-output","cover.png")),
                        new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String,Object>>(){}))
                .sourceFileAction("NONE")
                .build());
    }

    /** 经领域入口创建 QUEUED Run（真实持久化，含活跃 Run 唯一约束校验） */
    private PipelineRun newQueuedRun(PipelineJob job) {
        return runService.createRun(job.getId(), RunTriggerType.MANUAL);
    }

    /** 独立事务中的全新读取（绕开调用方持久化上下文，验证数据库真实状态） */
    private PipelineRun freshRun(UUID runId) {
        return transactionTemplate.execute(tx ->
                runRepository.findById(runId).orElseThrow());
    }

    // ==================== 场景 1：QUEUED 真实领取 ====================

    @Test
    @DisplayName("场景1：QUEUED 真实领取 — 返回权威 RUNNING 实体（startedAt 非空），数据库一致")
    void queuedClaimReturnsAuthoritativeRunningEntity() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);
        assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);
        assertThat(run.getStartedAt()).isNull(); // QUEUED 时不填 startedAt

        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        PipelineRunService.RunExecutionClaim claim = runService.claimForExecution(run.getId());
        LocalDateTime after = LocalDateTime.now().plusSeconds(1);

        // ★ DEV-06B.1A 核心断言：返回对象必须是数据库更新后的权威状态
        // （未修复一级缓存问题时，findById 返回缓存中的旧 QUEUED 实体 → 此处失败）
        assertThat(claim.claimed()).isTrue();
        assertThat(claim.freshlyClaimed()).isTrue();
        assertThat(claim.run()).isNotNull();
        assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        assertThat(claim.run().getStartedAt()).isNotNull();
        assertThat(claim.run().getStartedAt()).isAfterOrEqualTo(before);
        assertThat(claim.run().getStartedAt()).isBeforeOrEqualTo(after);

        // 新事务重新查询数据库：状态与 startedAt 一致
        PipelineRun dbRun = freshRun(run.getId());
        assertThat(dbRun.getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        assertThat(dbRun.getStartedAt()).isNotNull();
        assertThat(dbRun.getStartedAt()).isEqualTo(claim.run().getStartedAt());
    }

    // ==================== 场景 2：取消先提交，worker 后领取 ====================

    @Test
    @DisplayName("场景2：取消先提交 → 后到 worker 领取失败，Run 保持 CANCELLED，投影 CANCELLED")
    void cancelCommitsFirstThenLateWorkerCannotClaim() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);

        // 1. 取消并提交（claim 之前）
        var result = cancellationService.cancel(run.getId(), "先取消");
        assertThat(result.isTransitioned()).isTrue();

        // 2. worker 后领取
        PipelineRunService.RunExecutionClaim claim = runService.claimForExecution(run.getId());

        assertThat(claim.claimed()).isFalse();
        PipelineRun dbRun = freshRun(run.getId());
        assertThat(dbRun.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED); // 不会回到 RUNNING
        assertThat(dbRun.getCancelRequestedAt()).isNotNull();
        assertThat(dbRun.getFinishedAt()).isNotNull();
        // Job 最新投影为 CANCELLED（目标 Run 是最新 Run，允许覆盖）
        PipelineJob dbJob = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(dbJob.getStatus()).isEqualTo(PipelineTaskStatus.CANCELLED.name());
        assertThat(dbJob.getErrorMessage()).isNull(); // 取消不是错误
    }

    // ==================== 场景 3：worker 先领取，取消后执行 ====================

    @Test
    @DisplayName("场景3：worker 先领取（QUEUED→RUNNING）→ 取消进入 CANCELLING，投影保持 RUNNING")
    void workerClaimsFirstThenCancelEntersCancelling() {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);

        // 1. worker 领取：QUEUED 原子变为 RUNNING 并提交
        PipelineRunService.RunExecutionClaim claim = runService.claimForExecution(run.getId());
        assertThat(claim.claimed()).isTrue();
        assertThat(claim.freshlyClaimed()).isTrue();
        assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);

        // 2. 用户取消 RUNNING Run
        var result = cancellationService.cancel(run.getId(), "领取后取消");

        assertThat(result.isTransitioned()).isTrue();
        assertThat(result.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        PipelineRun dbRun = freshRun(run.getId());
        assertThat(dbRun.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        assertThat(dbRun.getCancelRequestedAt()).isNotNull();
        assertThat(dbRun.getFinishedAt()).isNull(); // 尚未结束（DEV-06C 检查点收敛）
        // Job 兼容投影保持 RUNNING（CANCELLING 投影为 RUNNING，前端无需改造）
        PipelineJob dbJob = jobRepository.findById(job.getId()).orElseThrow();
        assertThat(dbJob.getStatus()).isEqualTo(PipelineTaskStatus.RUNNING.name());
    }

    // ==================== 场景 4：两个事务真实竞争（重复 3 次） ====================

    @Test
    @DisplayName("场景4：取消 vs 领取双事务真实竞争 ×3 — 只允许两种合法终态，禁止 FAILED/RUNNING/QUEUED")
    void concurrentCancelVsClaimOnlyTwoLegalOutcomes() throws Exception {
        for (int round = 1; round <= 3; round++) {
            assertOneRaceRound(round);
        }
    }

    private void assertOneRaceRound(int round) throws Exception {
        PipelineJob job = newJob();
        PipelineRun run = newQueuedRun(job);
        assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // worker 线程：独立事务领取执行权
            Future<PipelineRunService.RunExecutionClaim> claimFuture = pool.submit(() -> {
                start.await();
                try {
                    return transactionTemplate.execute(tx ->
                            runService.claimForExecution(run.getId()));
                } finally {
                    done.countDown();
                }
            });
            // 取消线程：独立事务取消
            Future<PipelineRunCancellationService.CancellationResult> cancelFuture = pool.submit(() -> {
                start.await();
                try {
                    return transactionTemplate.execute(tx ->
                            cancellationService.cancel(run.getId(), "并发取消-" + round));
                } finally {
                    done.countDown();
                }
            });

            start.countDown(); // 同时放开两个事务
            // 合理超时，绝不永久阻塞；不吞并发异常（get 直接传播 ExecutionException）
            PipelineRunService.RunExecutionClaim claim = claimFuture.get(30, TimeUnit.SECONDS);
            PipelineRunCancellationService.CancellationResult cancel = cancelFuture.get(30, TimeUnit.SECONDS);
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();

            // 两个合法终态之一（行锁 + 条件更新串行化，必居其一）：
            // A. 取消先获得行锁：Run=CANCELLED，worker claim=false
            // B. worker 先领取：claim=true（QUEUED→RUNNING），随后 Run=CANCELLING
            PipelineRun finalRun = freshRun(run.getId());
            if (claim.claimed()) {
                // B：worker 获胜
                assertThat(claim.freshlyClaimed()).isTrue();
                assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
                assertThat(cancel.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
                assertThat(cancel.isTransitioned()).isTrue();
                assertThat(finalRun.getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
                assertThat(finalRun.getFinishedAt()).isNull();
                assertThat(finalRun.getCancelRequestedAt()).isNotNull();
            } else {
                // A：取消获胜
                assertThat(finalRun.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
                assertThat(finalRun.getCancelRequestedAt()).isNotNull();
                assertThat(finalRun.getFinishedAt()).isNotNull();
            }

            // 通用不变量：禁止出现的结果
            assertThat(finalRun.getStatus()).isNotEqualTo(PipelineRunStatus.RUNNING);   // cancel 成功后不得残留 RUNNING
            assertThat(finalRun.getStatus()).isNotEqualTo(PipelineRunStatus.FAILED);    // 取消态不得被误判 FAILED
            assertThat(finalRun.getStatus()).isNotEqualTo(PipelineRunStatus.QUEUED);    // 不得永久 QUEUED
            if (!claim.claimed()) {
                assertThat(finalRun.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED); // CANCELLED 不得被覆盖为 RUNNING
            }
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void concurrentWorkersHaveOneOwnerAndStaleReleaseCannotStealOwnership() throws Exception {
        var run = newQueuedRun(newJob());
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var one = pool.submit(() -> { start.await(); return runService.claimForExecution(run.getId()); });
            var two = pool.submit(() -> { start.await(); return runService.claimForExecution(run.getId()); });
            start.countDown();
            var claims = java.util.List.of(one.get(10, TimeUnit.SECONDS),two.get(10, TimeUnit.SECONDS));
            assertThat(claims.stream().filter(PipelineRunService.RunExecutionClaim::claimed)).hasSize(1);
            var owner = claims.stream().filter(PipelineRunService.RunExecutionClaim::claimed).findFirst().orElseThrow();
            assertThat(freshRun(run.getId()).getExecutionOwner()).isEqualTo(owner.owner());
            assertThat(runRepository.releaseExecution(run.getId(), UUID.randomUUID())).isZero();
            assertThat(runService.claimForExecution(run.getId()).claimed()).isFalse();
            runService.releaseExecution(owner);
            var next = runService.claimForExecution(run.getId());
            assertThat(next.claimed()).isTrue();
            assertThat(next.owner()).isNotEqualTo(owner.owner());
            runService.releaseExecution(owner);
            assertThat(freshRun(run.getId()).getExecutionOwner()).isEqualTo(next.owner());
            runService.releaseExecution(next);
            assertThat(freshRun(run.getId()).getExecutionOwner()).isNull();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    // ==================== 场景 5：尚未领取的恢复运行不改 startedAt ====================

    @Test
    @DisplayName("场景5：RUNNING 重入领取 — startedAt 保持原值，freshlyClaimed=false")
    void runningReentryPreservesStartedAt() {
        PipelineJob job = newJob();
        LocalDateTime originalStartedAt = LocalDateTime.now().minusMinutes(5).withNano(0);
        PipelineRun run = runRepository.save(PipelineRun.builder()
                .jobId(job.getId())
                .status(PipelineRunStatus.RUNNING)
                .startedAt(originalStartedAt)
                .graphDefinitionSnapshot(new java.util.LinkedHashMap<>(java.util.Map.of(
                        "schemaVersion", 2, "nodes", java.util.List.of(), "edges", java.util.List.of())))
                .compiledPlanSnapshot(new java.util.LinkedHashMap<>(java.util.Map.of(
                        "schemaVersion", 1, "planVersion", 2, "topoOrder", java.util.List.of(),
                        "nodes", java.util.List.of(), "edges", java.util.List.of(),
                        "compiledAtEpochMs", 0L)))
                .build());

        PipelineRunService.RunExecutionClaim claim = runService.claimForExecution(run.getId());

        assertThat(claim.claimed()).isTrue();
        assertThat(claim.freshlyClaimed()).isFalse();
        // ★ 权威实体的 startedAt 与原值一致（条件更新 CASE 分支不覆盖）
        assertThat(claim.run().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);
        assertThat(claim.run().getStartedAt()).isEqualTo(originalStartedAt);

        // 数据库侧确认
        PipelineRun dbRun = freshRun(run.getId());
        assertThat(dbRun.getStartedAt()).isEqualTo(originalStartedAt);
    }
}
