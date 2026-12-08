package com.unifiedmedia.cms.pipeline.decision;

import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.repository.PipelineAssetDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.AssetDecisionService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PLUGIN-01C：通用资产裁决 — 真实 PostgreSQL 集成测试（要求 13.7）。
 * <p>
 * 完整 Spring 上下文 + 一次性数据库（{@code plugin01c_it_} 前缀，仅删除本测试创建的库，
 * 注册 shutdown hook + @AfterAll 双重清理）。不使用默认开发数据库，不使用 H2。
 * <p>
 * 覆盖：多 decision 持久化、唯一约束（ux_asset_decision）、幂等创建/resolve、
 * 乐观锁并发冲突（一方生效一方 409）、restart 后 PENDING 可恢复、
 * 取消与裁决竞态（取消优先 → 409）、表结构与索引真实存在。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=AssetDecisionIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class AssetDecisionIntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { cleanup(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "plugin01c_it_"
            + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    static {
        bootstrapDatabase();
        Runtime.getRuntime().addShutdownHook(new Thread(AssetDecisionIntegrationTest::dropDatabase));
    }

    private static void bootstrapDatabase() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库（需要本地 PostgreSQL）", e);
        }
    }

    private static void dropDatabase() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME + " WITH (FORCE)");
        } catch (Exception ignored) {
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.substring(0,ADMIN_URL.lastIndexOf('/')+1) + DB_NAME);
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    static void cleanup() {
        dropDatabase();
    }

    @Autowired AssetDecisionService decisionService;
    @Autowired PipelineAssetDecisionRepository decisionRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineJobRepository jobRepository;

    private static final String SECRET_URL = "https://img.example.com/cover?token=TOPSECRET999";

    private Map<String, Object> safeSummary(String candidateId) {
        // 安全摘要：只含脱敏形态（token 绝不进入）
        return Map.of("candidateId", candidateId, "source", "jjwxc",
                "sourceReferenceDisplay", "https://img.example.com/…");
    }

    private AssetDecisionService.ManualDecisionPayload payload(String decisionId, String slotKey,
                                                               boolean required) {
        List<PipelineAssetDecision.CandidateSummaryDto> summaries = List.of(
                new PipelineAssetDecision.CandidateSummaryDto("cand-1", "jjwxc", "cover", slotKey,
                        "jpg", "cand-1.jpg", 0.9, 0.9, "https://img.example.com/…"),
                new PipelineAssetDecision.CandidateSummaryDto("cand-2", "douban", "cover", slotKey,
                        "jpg", "cand-2.jpg", 0.8, 0.8, "https://img.example.com/…"));
        return new AssetDecisionService.ManualDecisionPayload(decisionId, slotKey, "cover",
                PipelineAssetDecision.RoleKind.STANDARD,
                PipelineAssetDecision.SlotCardinality.OPTIONAL_ONE, required, "cand-1", summaries);
    }

    private record Fixture(UUID jobId, UUID runId, UUID taskId) {
    }

    private Fixture saveTaskFixture() {
        // Decision state tests do not dispatch execution; still persist a valid fixed operation.
        Map<String,Object> operation=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                new com.unifiedmedia.cms.product.BookOperationPlan(UUID.randomUUID(),null,null,
                    new com.unifiedmedia.cms.product.BookOperationPlan.CoverRefresh(UUID.randomUUID(),
                        com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults().withRecipe(
                            new com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe("text-cover","1.2.0","TextCover",Map.of())),
                        false,UUID.randomUUID(),"/isolated-output","cover.png")),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        var job = com.unifiedmedia.cms.entity.PipelineJob.builder()
                .name("decision-it-" + UUID.randomUUID().toString().substring(0, 8))
                .status("PENDING")
                .bookOperation(operation)
                .build();
        var savedJob = jobRepository.save(job);
        var run = PipelineRun.builder()
                .jobId(savedJob.getId())
                .bookOperation(operation)
                .status(PipelineRunStatus.PENDING_ARBITRATION)
                .build();
        var savedRun = runRepository.save(run);
        var task = PipelineTask.builder()
                .jobId(savedJob.getId())
                .runId(savedRun.getId())
                .filePath("books/" + UUID.randomUUID() + ".txt")
                .status("PENDING_ARBITRATION")
                .build();
        var savedTask = taskRepository.save(task);
        return new Fixture(savedJob.getId(), savedRun.getId(), savedTask.getId());
    }

    @Test
    @Order(1)
    @DisplayName("多 decision 持久化：一个 Task 同时挂起多个槽位")
    void multipleDecisionsPersisted() {
        Fixture f = saveTaskFixture();
        decisionService.recordPending(f.runId(), taskRepository.findById(f.taskId()).orElseThrow(),
                List.of(payload("dec-cover", "cover", false), payload("dec-backdrop", "backdrop", false)));
        var all = decisionService.listByTask(f.taskId());
        assertThat(all).hasSize(2);
        assertThat(all).extracting(PipelineAssetDecision::getSlotKey)
                .containsExactlyInAnyOrder("cover", "backdrop");
        assertThat(decisionService.pendingCount(f.taskId())).isEqualTo(2);
        // 安全摘要落库：token 不出现
        for (PipelineAssetDecision d : all) {
            assertThat(d.getSafeSummariesJson()).doesNotContain("TOPSECRET999");
            assertThat(d.getSafeSummariesJson()).doesNotContain("token=");
        }
    }

    @Test
    @Order(2)
    @DisplayName("唯一约束 + 幂等创建：同 decisionId 重复创建 → 单行")
    void idempotentCreationUniqueConstraint() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-idem", "cover", false)));
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-idem", "cover", false)));
        assertThat(decisionService.listByTask(f.taskId())).hasSize(1);
        // 直接违反唯一约束也被兜底（DB 层约束真实存在）
        assertThatThrownBy(() -> {
            var dup = PipelineAssetDecision.builder()
                    .taskId(f.taskId()).runId(f.runId())
                    .decisionId("dec-idem").slotKey("cover").roleName("cover")
                    .roleKind(PipelineAssetDecision.RoleKind.STANDARD)
                    .slotCardinality(PipelineAssetDecision.SlotCardinality.OPTIONAL_ONE)
                    .status(PipelineAssetDecision.DecisionStatus.PENDING)
                    .safeSummariesJson("[]").build();
            decisionRepository.saveAndFlush(dup);
        }).isInstanceOf(Exception.class);
    }

    @Test
    @Order(3)
    @DisplayName("批量 resolve：部分提交后仍 PENDING；全部提交后归零")
    void batchResolvePartialThenAll() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(
                payload("dec-a", "cover", false), payload("dec-b", "backdrop", false)));
        // 部分提交
        var r1 = decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("dec-a", List.of("cand-1"), false)));
        assertThat(r1.remainingPending()).isEqualTo(1);
        assertThat(decisionService.pendingCount(f.taskId())).isEqualTo(1);
        // 全部提交
        var r2 = decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("dec-b", List.of("cand-2"), false)));
        assertThat(r2.allResolved()).isTrue();
        assertThat(decisionService.pendingCount(f.taskId())).isZero();
    }

    @Test
    @Order(4)
    @DisplayName("幂等 resolve：重复提交相同决定成功；冲突决定 → 409 异常")
    void resolveIdempotentAndConflict() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-idem2", "cover", false)));
        var req = new AssetDecisionService.ResolveRequest("dec-idem2", List.of("cand-1"), false);
        decisionService.resolveBatch(f.taskId(), List.of(req));
        // 幂等：相同决定再次提交 → 无异常
        decisionService.resolveBatch(f.taskId(), List.of(req));
        // 冲突：不同决定 → DecisionConflictException
        assertThatThrownBy(() -> decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("dec-idem2", List.of("cand-2"), false))))
                .isInstanceOf(AssetDecisionService.DecisionConflictException.class);
    }

    @Test
    @Order(5)
    @DisplayName("无效候选 ID → 400（InvalidDecisionRequestException）")
    void invalidCandidateIdRejected() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-valid", "cover", false)));
        assertThatThrownBy(() -> decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("dec-valid", List.of("ghost-id"), false))))
                .isInstanceOf(AssetDecisionService.InvalidDecisionRequestException.class);
    }

    @Test
    @Order(6)
    @DisplayName("乐观锁并发：同一裁决并发冲突决定 → 一方生效另一方 409")
    void concurrentResolveConflict() throws Exception {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-race", "cover", false)));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> pick1 = () -> {
                try {
                    decisionService.resolveBatch(f.taskId(), List.of(
                            new AssetDecisionService.ResolveRequest("dec-race", List.of("cand-1"), false)));
                    return true;
                } catch (AssetDecisionService.DecisionConflictException e) {
                    return false;
                }
            };
            Callable<Boolean> pick2 = () -> {
                try {
                    decisionService.resolveBatch(f.taskId(), List.of(
                            new AssetDecisionService.ResolveRequest("dec-race", List.of("cand-2"), false)));
                    return true;
                } catch (AssetDecisionService.DecisionConflictException e) {
                    return false;
                }
            };
            var f1 = pool.submit(pick1);
            var f2 = pool.submit(pick2);
            boolean win1 = f1.get(10, TimeUnit.SECONDS);
            boolean win2 = f2.get(10, TimeUnit.SECONDS);
            // 恰好一方生效
            assertThat(win1 ^ win2).as("并发冲突裁决恰好一方生效").isTrue();
            var saved = decisionRepository.findByTaskIdAndDecisionId(f.taskId(), "dec-race").orElseThrow();
            assertThat(saved.getSelectedCandidateIdsJson()).contains(win1 ? "cand-1" : "cand-2");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Order(7)
    @DisplayName("取消优先：Run 已 CANCELLED/CANCELLING → resolve 409，裁决不受理")
    void cancelledRunRejectsResolve() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-cancel", "cover", false)));
        var run = runRepository.findById(f.runId()).orElseThrow();
        run.setStatus(PipelineRunStatus.CANCELLING);
        runRepository.save(run);
        assertThatThrownBy(() -> decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("dec-cancel", List.of("cand-1"), false))))
                .isInstanceOf(AssetDecisionService.DecisionConflictException.class)
                .hasMessageContaining("取消");
    }

    @Test
    @Order(8)
    @DisplayName("restart 后 PENDING 可恢复：新事务重新读取 → 状态仍在")
    void pendingSurvivesRestart() {
        Fixture f = saveTaskFixture();
        var task = taskRepository.findById(f.taskId()).orElseThrow();
        decisionService.recordPending(f.runId(), task, List.of(payload("dec-restart", "cover", false)));
        // 模拟 restart：清空持久化上下文后重新读取（新事务）
        taskRepository.flush();
        decisionRepository.flush();
        assertThat(decisionService.pendingCount(f.taskId())).isEqualTo(1);
        assertThat(decisionService.listByTask(f.taskId()).get(0).getStatus())
                .isEqualTo(PipelineAssetDecision.DecisionStatus.PENDING);
    }

    @Test
    @Order(9)
    @DisplayName("表结构与索引真实存在（Flyway V1 + Hibernate validate）")
    void schemaAndIndexesExist() throws Exception {
        try (Connection c = DriverManager.getConnection(
                ADMIN_URL.substring(0,ADMIN_URL.lastIndexOf('/')+1) + DB_NAME, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            var rs = st.executeQuery("SELECT to_regclass('pipeline_asset_decisions')");
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("pipeline_asset_decisions");
            var uk = st.executeQuery("SELECT i.indisunique, pg_get_expr(i.indpred,i.indrelid) FROM pg_index i " +
                    "WHERE i.indexrelid = 'ux_asset_decision'::regclass AND i.indrelid = 'pipeline_asset_decisions'::regclass");
            assertThat(uk.next()).as("当前输入的唯一索引 ux_asset_decision 存在").isTrue();
            assertThat(uk.getBoolean(1)).isTrue();
            assertThat(uk.getString(2)).isEqualTo("(NOT input_retired)");
            var col = st.executeQuery("SELECT column_name FROM information_schema.columns " +
                    "WHERE table_name = 'pipeline_asset_decisions' AND column_name = 'version'");
            assertThat(col.next()).as("乐观锁列 version 存在").isTrue();
        }
    }

    @Test
    @Order(10)
    @DisplayName("404：resolve 不存在的 Task / decision → DecisionNotFoundException")
    void notFoundSemantics() {
        assertThatThrownBy(() -> decisionService.resolveBatch(UUID.randomUUID(), List.of(
                new AssetDecisionService.ResolveRequest("dec-x", List.of("cand-1"), false))))
                .isInstanceOf(AssetDecisionService.DecisionNotFoundException.class);
        Fixture f = saveTaskFixture();
        assertThatThrownBy(() -> decisionService.resolveBatch(f.taskId(), List.of(
                new AssetDecisionService.ResolveRequest("ghost-decision", List.of("cand-1"), false))))
                .isInstanceOf(AssetDecisionService.DecisionNotFoundException.class);
    }
}
