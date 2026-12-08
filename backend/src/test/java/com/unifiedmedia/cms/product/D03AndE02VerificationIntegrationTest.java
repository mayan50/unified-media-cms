package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

/**
 * 隔离 Spring/PostgreSQL 专项实测：
 * <ul>
 *   <li>D03：真实规模（50 / 155 混合）逐项删除任务耗时、并发死锁检查与部分失败保留；</li>
 *   <li>E02：多卷书（第1/2/3卷、上/下册）与夹带说明文件（阅读说明.txt、README.txt）在逐本预演中的路径与同批冲突行为。</li>
 * </ul>
 */
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = D03AndE02VerificationIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class D03AndE02VerificationIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "d03_e02_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT;

    static {
        try {
            ROOT = Files.createTempDirectory("cms-d03-e02-it-");
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(D03AndE02VerificationIntegrationTest::drop));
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

    @Autowired MockMvc mvc;
    @Autowired PipelineJobRepository jobs;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @Autowired StorageNodeRepository nodes;
    @Autowired BookArchivePreviewService previewService;

    @Test
    void d03_measurePerItemTaskDeletionAt50And155ScaleWithPartialFailureRetention() throws Exception {
        var node = nodes.saveAndFlush(StorageNode.builder()
                .name("D03本地").providerType("LOCAL").connectionConfig("{}").build());
        var doneJob = jobs.saveAndFlush(PipelineJob.builder().name("D03已完成批次").build());
        var doneRun = runs.saveAndFlush(PipelineRun.builder()
                .jobId(doneJob.getId()).status(PipelineRunStatus.SUCCESS)
                .inputStorageNodeIdSnapshot(node.getId()).inputPathSnapshot("/inbox").build());
        var activeJob = jobs.saveAndFlush(PipelineJob.builder().name("D03活跃批次").build());
        var activeRun = runs.saveAndFlush(PipelineRun.builder()
                .jobId(activeJob.getId()).status(PipelineRunStatus.RUNNING)
                .inputStorageNodeIdSnapshot(node.getId()).inputPathSnapshot("/inbox").build());

        var batch50 = new ArrayList<UUID>(50);
        for (int i = 0; i < 50; i++) {
            batch50.add(tasks.save(PipelineTask.builder()
                    .jobId(doneJob.getId()).runId(doneRun.getId())
                    .filePath("/inbox/done-50-" + i + ".txt").status("SUCCESS").build()).getId());
        }
        var batch150 = new ArrayList<UUID>(150);
        for (int i = 0; i < 150; i++) {
            batch150.add(tasks.save(PipelineTask.builder()
                    .jobId(doneJob.getId()).runId(doneRun.getId())
                    .filePath("/inbox/done-150-" + i + ".txt").status("SUCCESS").build()).getId());
        }
        var active5 = new ArrayList<UUID>(5);
        for (int i = 0; i < 5; i++) {
            active5.add(tasks.save(PipelineTask.builder()
                    .jobId(activeJob.getId()).runId(activeRun.getId())
                    .filePath("/inbox/running-" + i + ".txt").status("RUNNING").build()).getId());
        }
        tasks.flush();

        // 模拟浏览器 HTTP/1.1 同源 6 并发池逐项 DELETE（与 TaskListView.vue Promise.allSettled 对齐）
        var pool = Executors.newFixedThreadPool(6);
        try {
            long t50Start = System.nanoTime();
            var ok50 = new AtomicInteger();
            var err50 = new AtomicInteger();
            var f50 = batch50.stream().map(id -> pool.submit((Callable<Void>) () -> {
                int code = mvc.perform(delete("/api/pipeline/tasks/{id}", id)
                                .param("deleteAsset", "false").param("deleteSourceFiles", "false"))
                        .andReturn().getResponse().getStatus();
                if (code >= 200 && code < 300) ok50.incrementAndGet(); else err50.incrementAndGet();
                return null;
            })).toList();
            for (var f : f50) f.get(30, TimeUnit.SECONDS);
            long ms50 = (System.nanoTime() - t50Start) / 1_000_000L;

            assertThat(ok50.get()).isEqualTo(50);
            assertThat(err50.get()).isZero();

            // 155 条混合（150 已完成 + 5 活跃任务）：验证耗时、零 500/死锁、活跃项拒绝保留
            var mixed = new ArrayList<UUID>(155);
            mixed.addAll(batch150);
            mixed.addAll(active5);
            long t155Start = System.nanoTime();
            var ok155 = new AtomicInteger();
            var rejected155 = new AtomicInteger();
            var serverErr155 = new AtomicInteger();
            var f155 = mixed.stream().map(id -> pool.submit((Callable<Void>) () -> {
                int code = mvc.perform(delete("/api/pipeline/tasks/{id}", id)
                                .param("deleteAsset", "false").param("deleteSourceFiles", "false"))
                        .andReturn().getResponse().getStatus();
                if (code >= 200 && code < 300) ok155.incrementAndGet();
                else if (code >= 400 && code < 500) rejected155.incrementAndGet();
                else serverErr155.incrementAndGet();
                return null;
            })).toList();
            for (var f : f155) f.get(60, TimeUnit.SECONDS);
            long ms155 = (System.nanoTime() - t155Start) / 1_000_000L;

            System.out.printf("D03_BENCHMARK: 50_tasks=%dms (%.1fms/task), 155_mixed=%dms (%.1fms/task, ok=%d, rejected=%d, 5xx=%d)%n",
                    ms50, ms50 / 50.0, ms155, ms155 / 155.0, ok155.get(), rejected155.get(), serverErr155.get());

            assertThat(serverErr155.get()).as("高并发逐项删除不得产生 500 或数据库死锁").isZero();
            assertThat(ok155.get()).isEqualTo(150);
            assertThat(rejected155.get()).isEqualTo(5);
            for (UUID activeId : active5) {
                assertThat(tasks.existsById(activeId)).as("拒绝删除的活跃任务必须完整保留").isTrue();
            }
            for (UUID doneId : batch150) {
                assertThat(tasks.existsById(doneId)).isFalse();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void e02_previewBatchHandlesMultiVolumeBooksAndInstructionsSamplesDistinctly() throws Exception {
        Path outDir = Files.createTempDirectory(ROOT, "e02-out-").toRealPath();
        var node = nodes.saveAndFlush(StorageNode.builder()
                .name("E02本地").providerType("LOCAL").connectionConfig("{}").build());

        var sampleNames = List.of(
                "《三体》第1卷.txt",
                "《三体》第2卷.txt",
                "《三体》第3卷.txt",
                "《长河（上）》作者甲.txt",
                "《长河（下）》作者甲.txt",
                "《星海》作者乙.txt",
                "阅读说明.txt",
                "README.txt"
        );
        var resp = previewService.previewBatch(new BookArchivePreviewService.BatchPreviewRequest(
                node.getId(), node.getId(), outDir.toString(), "COPY", sampleNames));

        assertThat(resp.unavailableReason()).isNull();
        assertThat(resp.files()).hasSize(sampleNames.size());
        for (int i = 0; i < sampleNames.size(); i++) {
            var fp = resp.files().get(i);
            System.out.printf("E02_PREVIEW[%d] %s -> relativePath=%s, estimated=%s, sameBatchConflict=%s%n",
                    i, sampleNames.get(i), fp.relativePath(), fp.estimated(), fp.sameBatchConflict());
        }
        // 核验多卷书与上下册各自保留独立相对路径，不会在同批内互相撞车覆盖
        var paths = resp.files().stream().map(BookArchivePreviewService.FilePreview::relativePath).toList();
        assertThat(paths).doesNotContainNull();
        assertThat(new HashSet<>(paths)).as("多卷/上下册/说明文件在逐本预演中路径互不撞车").hasSize(sampleNames.size());
        assertThat(resp.files()).noneMatch(BookArchivePreviewService.FilePreview::sameBatchConflict);

        // 反例：若两份文件会落到完全相同的目标路径，sameBatchConflict 必须准确标出 true
        var dupResp = previewService.previewBatch(new BookArchivePreviewService.BatchPreviewRequest(
                node.getId(), node.getId(), outDir.toString(), "COPY",
                List.of("《重名样本》.txt", "《重名样本》.txt")));
        assertThat(dupResp.files()).allMatch(BookArchivePreviewService.FilePreview::sameBatchConflict);
    }
}
