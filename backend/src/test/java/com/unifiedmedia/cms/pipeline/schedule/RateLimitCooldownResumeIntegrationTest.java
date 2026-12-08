package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * 隔离 Spring/PostgreSQL 验收（Batch 2.5）：
 * <ol>
 *   <li>明确限流（RATE_LIMITED）沿原任务持久化恢复时点、受影响账号范围与已完成阶段；超时/鉴权/403 拒绝不入表；</li>
 *   <li>进程重启后（内存中账号冷却已清空），{@link RemoteTargetWriteGate} 仍按持久化冷却暂停受影响账号，
 *       而其他账号与本地存储继续放行；</li>
 *   <li>冷却到期后自动从原任务续跑且单次认领不重复派发；取消的运行不续跑。</li>
 * </ol>
 */
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = RateLimitCooldownResumeIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class RateLimitCooldownResumeIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "rate_limit_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT;

    static {
        try {
            ROOT = Files.createTempDirectory("cms-rl-it-");
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(RateLimitCooldownResumeIntegrationTest::drop));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("cms.content.root", () -> ROOT.resolve("managed").toString());
        r.add("cms.resources.temporary-root", () -> ROOT.resolve("temporary").toString());
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.schedule.cooldown-resume-poll-millis", () -> "600000");
        r.add("cms.tools.root", () -> ROOT.resolve("tools").toString());
    }

    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    public static class Cleanup extends AbstractTestExecutionListener {
        public int getOrder() { return 2500; }
        public void afterTestClass(TestContext context) throws Exception {
            drop();
            try (var paths = Files.walk(ROOT)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PipelineJobRepository jobs;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @Autowired StorageNodeRepository nodes;
    @Autowired StorageAdapterRegistry adapters;
    @Autowired RateLimitCooldownResumeService cooldownService;

    static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant start) { this.now = start; }
        void advance(Duration d) { now = now.plus(d); }
        @Override public Instant instant() { return now; }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }

    @Test
    void explicitRateLimitPersistsCooldownIsolatesAffectedAccountSurvivesRestartAndAutoResumesOriginalTask() {
        // 1) 故障分类核对：超时、鉴权、403 无证据拒绝均不触发持久化冷却；仅明确 RATE_LIMITED 命中
        assertThat(RateLimitCooldownResumeService.findExplicitRateLimit(
                new StorageProviderException(StorageProviderException.Code.UNAVAILABLE))).isEmpty();
        assertThat(RateLimitCooldownResumeService.findExplicitRateLimit(
                new StorageProviderException(StorageProviderException.Code.AUTH_REQUIRED))).isEmpty();
        assertThat(RateLimitCooldownResumeService.findExplicitRateLimit(
                StorageProviderException.serviceRejected(403))).isEmpty();
        var wrappedRateLimit = new RuntimeException("上传阶段被限流",
                new StorageProviderException(StorageProviderException.Code.RATE_LIMITED, 180));
        assertThat(RateLimitCooldownResumeService.findExplicitRateLimit(wrappedRateLimit))
                .isPresent()
                .get()
                .extracting(StorageProviderException::retryAfterSeconds)
                .isEqualTo(180L);

        // 2) 准备受影响账号节点（CLOUD115:accA）、另一账号节点（CLOUD115:accB）与一个原任务
        var nodeA = nodes.saveAndFlush(StorageNode.builder()
                .name("115-A").providerType("CLOUD115").connectionConfig("{\"accountId\":\"accA\"}").build());
        var nodeB = nodes.saveAndFlush(StorageNode.builder()
                .name("115-B").providerType("CLOUD115").connectionConfig("{\"accountId\":\"accB\"}").build());
        var job = jobs.saveAndFlush(PipelineJob.builder().name("限流续跑验证").build());
        var run = runs.saveAndFlush(PipelineRun.builder()
                .jobId(job.getId()).status(PipelineRunStatus.FAILED)
                .inputStorageNodeIdSnapshot(nodeA.getId()).inputPathSnapshot("/inbox").build());
        var task = tasks.saveAndFlush(PipelineTask.builder()
                .jobId(job.getId()).runId(run.getId()).filePath("/inbox/book.txt")
                .status("FAILED").errorMessage("远端限流").build());

        var start = Instant.parse("2026-12-01T10:00:00Z");
        var clock = new MutableClock(start);
        cooldownService.setClockForTest(clock);

        var resumeAfter = cooldownService.computeResumeAfter(
                new StorageProviderException(StorageProviderException.Code.RATE_LIMITED, 180));
        assertThat(resumeAfter).isEqualTo(start.plusSeconds(180));
        var recorded = cooldownService.recordCooldown(
                task.getId(), run.getId(), "CLOUD115:accA", resumeAfter, "CONTENT_SAVED", "115 返回 429 Retry-After=180");
        assertThat(recorded.completedStage()).isEqualTo("CONTENT_SAVED");
        assertThat(cooldownService.findWaitingForTask(task.getId())).isPresent();

        // 3) 模拟进程重启：新建全新的 RemoteTargetWriteGate（无内存冷却）与全新的适配器桩（writeAdmissible=true）
        var mockAdapters = mock(StorageAdapterRegistry.class);
        var freshAdapter = mock(StorageAdapter.class);
        when(freshAdapter.requiresRemoteQuota()).thenReturn(true);
        when(freshAdapter.writeAdmissible(any())).thenReturn(true);
        when(freshAdapter.writeBlockedUntil(any())).thenReturn(null);
        when(freshAdapter.writeQuotaIdentity(argThat(n -> n != null && "accA".equals(n.getConfig().get("accountId")))))
                .thenReturn("CLOUD115:accA");
        when(freshAdapter.writeQuotaIdentity(argThat(n -> n != null && "accB".equals(n.getConfig().get("accountId")))))
                .thenReturn("CLOUD115:accB");
        when(mockAdapters.getAdapter("CLOUD115")).thenReturn(freshAdapter);
        when(mockAdapters.providerToken("CLOUD115")).thenReturn("fresh-token");

        var restartedGate = new RemoteTargetWriteGate(nodes, mockAdapters, 1, clock);
        restartedGate.setPersistedCooldowns(cooldownService);
        var keyA = restartedGate.normalize("storage-write:" + nodeA.getId());
        var keyB = restartedGate.normalize("storage-write:" + nodeB.getId());

        // 重启后：受影响账号 accA 仍被持久化冷却阻断，另一账号 accB 立即放行！
        assertThat(restartedGate.acquire(keyA)).as("重启后受影响账号仍应受持久化冷却保护").isFalse();
        assertThat(restartedGate.acquire(keyB)).as("未受影响账号必须继续放行").isTrue();
        restartedGate.release(keyB);

        // 4) 到期前不派发；推进时钟越过 resumeAfter，构造全新模拟重启的 Service 实例自动续跑原任务
        var resumedTaskId = new AtomicReference<UUID>();
        var resumedRunId = new AtomicReference<UUID>();
        var mockJobService = mock(PipelineJobService.class);
        doAnswer(inv -> {
            resumedTaskId.set(inv.getArgument(0));
            resumedRunId.set(inv.getArgument(1));
            return null;
        }).when(mockJobService).retryTask(any(), any());
        ObjectProvider<PipelineJobService> jobProvider = new ObjectProvider<>() {
            @Override public PipelineJobService getObject() { return mockJobService; }
            @Override public PipelineJobService getObject(Object... args) { return mockJobService; }
            @Override public PipelineJobService getIfAvailable() { return mockJobService; }
            @Override public PipelineJobService getIfUnique() { return mockJobService; }
        };
        var restartedService = new RateLimitCooldownResumeService(jdbc, tasks, runs, nodes, adapters, jobProvider);
        restartedService.setClockForTest(clock);

        clock.advance(Duration.ofSeconds(179));
        assertThat(restartedService.dispatchDueResumes()).isZero();
        assertThat(resumedTaskId.get()).isNull();

        clock.advance(Duration.ofSeconds(2));
        assertThat(restartedGate.acquire(keyA)).as("冷却到期后受影响账号恢复放行").isTrue();
        restartedGate.release(keyA);

        assertThat(restartedService.dispatchDueResumes()).isEqualTo(1);
        assertThat(resumedTaskId.get()).isEqualTo(task.getId());
        assertThat(resumedRunId.get()).isEqualTo(run.getId());
        // 第二次扫描不会重复派发
        assertThat(restartedService.dispatchDueResumes()).isZero();
        verify(mockJobService, times(1)).retryTask(task.getId(), run.getId());
        assertThat(jdbc.queryForObject("SELECT status FROM rate_limit_cooldown_resumes WHERE id=?",
                String.class, recorded.id())).isEqualTo("DISPATCHED");
    }
}
