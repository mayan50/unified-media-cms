package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.document.pdf.PdfBookPackage;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.organizer.spi.BookPluginSettings;
import com.unifiedmedia.cms.organizer.spi.BookReaderCatalog;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.BookPackageReference;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.product.BookDocumentPurposeReview;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.ResumeCredential;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FIX-01 第七轮：OCR 页级进度与运行中用途裁决（DOCUMENT_PURPOSE）真实 PostgreSQL + HTTP 集成验收。
 * 覆盖实时页进度展示、取消与重试恢复边界，以及运行中用途裁决 202 排队、收割自动续跑、取消优先与崩溃恢复。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = OcrProgressAndInFlightPurposeArbitrationIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class OcrProgressAndInFlightPurposeArbitrationIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "fix01_r7_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("fix01-r7-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("cms.plugin.dir", () -> plugins.toString());
        registry.add("cms.content.root", () -> fixtureRoot.resolve("content").toString());
        registry.add("cms.resources.temporary-root", () -> fixtureRoot.resolve("resources").toString());
        registry.add("cms.organizer.automation-enabled", () -> "false");
        registry.add("cms.conversions.refresh.enabled", () -> "false");
        registry.add("cms.covers.refresh.enabled", () -> "false");
    }

    @TempDir static Path mediaDir;

    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired PipelineJobRepository jobRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired ProductService products;
    @Autowired BookDocumentPurposeReview purposeReview;
    @Autowired TestRestTemplate http;
    @SpyBean Pf4jPluginManager pluginManager;

    private static UUID localNodeId;
    private final Map<String, Pf4jPluginManager.MetadataCapability> sourcePlugins = new LinkedHashMap<>();
    private volatile BookReaderPlugin pdfReaderOverride;

    @BeforeEach
    void setUp() {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地-R7").providerType("LOCAL")
                    .isReadonly(false).connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
        sourcePlugins.clear();
        pdfReaderOverride = null;

        Mockito.doAnswer(invocation -> Map.copyOf(sourcePlugins))
                .when(pluginManager).captureBookMetadata();
        Mockito.doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            var settings = new LinkedHashMap<String, Pf4jPluginManager.SettingsCapability>(
                    (Map<String, Pf4jPluginManager.SettingsCapability>) invocation.callRealMethod());
            sourcePlugins.values().forEach(capability -> {
                var declaration = capability.plugin().declaration();
                settings.put(declaration.configurationId(), new Pf4jPluginManager.SettingsCapability(
                        capability.pluginId(), capability.version(),
                        new BookPluginSettings(declaration.configurationId(), declaration.globalConfiguration())));
            });
            return Map.copyOf(settings);
        }).when(pluginManager).captureBookSettings();
        Mockito.doAnswer(invocation -> {
            BookReaderCatalog real = (BookReaderCatalog) invocation.callRealMethod();
            BookReaderPlugin override = pdfReaderOverride;
            if (override == null) return real;
            List<BookReaderCatalog.Entry> entries = new ArrayList<>();
            boolean replacedPdf = false;
            for (MediaFormat format : real.formats()) {
                var entry = real.require(format);
                if (format == MediaFormat.PDF) {
                    entries.add(new BookReaderCatalog.Entry(entry.pluginId(), entry.version(), override));
                    replacedPdf = true;
                } else {
                    entries.add(entry);
                }
            }
            if (!replacedPdf) {
                entries.add(new BookReaderCatalog.Entry("format-converter", "1.2.0", override));
            }
            return new BookReaderCatalog(entries);
        }).when(pluginManager).captureBookReaders();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ocrPageProgressUpdatesLiveViaTaskApiAndClearsOnCompletion() throws Exception {
        var ocr = new ControlledOcrPdfReader(false, false);
        pdfReaderOverride = ocr;
        Path dir = Files.createDirectory(mediaDir.toRealPath().resolve("ocr-live"));
        Path pdf = Files.writeString(dir.resolve("scan-live.pdf"), "%PDF-1.4\n%fake-pdf-body\n", StandardCharsets.UTF_8);
        UUID jobId = createFixedJob(dir, List.of(pdf.toString()), List.of());
        var run = jobService.startRun(jobId);
        var worker = CompletableFuture.runAsync(() -> jobService.executeRun(run.getId()));
        try {
            assertThat(ocr.reachedPage1.await(15, TimeUnit.SECONDS)).isTrue();
            PipelineTask runningTask = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
            assertThat(runningTask.getStatus()).isEqualTo("RUNNING");
            var detailResp = http.getForEntity("/api/pipeline/tasks/" + runningTask.getId() + "/detail", Map.class);
            assertThat(detailResp.getStatusCode().value()).isEqualTo(200);
            Map<String, Object> taskDto = (Map<String, Object>) detailResp.getBody().get("task");
            Map<String, Object> outcome = (Map<String, Object>) taskDto.get("organizationOutcome");
            Map<String, Object> progress = (Map<String, Object>) outcome.get("readingProgress");
            assertThat(progress)
                    .containsEntry("stage", "OCR")
                    .containsEntry("completedPages", 1)
                    .containsEntry("totalPages", 3);
        } finally {
            ocr.releasePage2.countDown();
            worker.get(30, TimeUnit.SECONDS);
        }

        PipelineTask finished = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(finished.getStatus()).isEqualTo("SUCCESS");
        assertThat(finished.getOrganizationOutcome()).doesNotContainKey("readingProgress");
        assertThat(finished.getOrganizationOutcome()).containsKey("information");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test
    void ocrPageProgressCancellationStopsMidRunAndIgnoresLateProgress() throws Exception {
        var ocr = new ControlledOcrPdfReader(false, true);
        pdfReaderOverride = ocr;
        Path dir = Files.createDirectory(mediaDir.toRealPath().resolve("ocr-cancel"));
        Path pdf = Files.writeString(dir.resolve("scan-cancel.pdf"), "%PDF-1.4\n%cancel-pdf-body\n", StandardCharsets.UTF_8);
        UUID jobId = createFixedJob(dir, List.of(pdf.toString()), List.of());
        var run = jobService.startRun(jobId);
        var worker = CompletableFuture.runAsync(() -> jobService.executeRun(run.getId()));
        try {
            assertThat(ocr.reachedPage1.await(15, TimeUnit.SECONDS)).isTrue();
            var cancelResp = http.postForEntity("/api/pipeline/runs/" + run.getId() + "/cancel",
                    Map.of("reason", "取消OCR测试"), Map.class);
            assertThat(cancelResp.getStatusCode().value()).isEqualTo(200);
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.CANCELLING);
        } finally {
            ocr.releasePage2.countDown();
            worker.get(30, TimeUnit.SECONDS);
        }

        PipelineTask cancelled = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        assertThat(cancelled.getOrganizationOutcome()).doesNotContainKey("readingProgress");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
    }

    @Test
    void ocrPageProgressRecoveryAfterMidOcrFailureRestartsCleanlyOnRetry() throws Exception {
        var ocr = new ControlledOcrPdfReader(true, false);
        ocr.releasePage2.countDown();
        pdfReaderOverride = ocr;
        Path dir = Files.createDirectory(mediaDir.toRealPath().resolve("ocr-recover"));
        Path pdf = Files.writeString(dir.resolve("scan-recover.pdf"), "%PDF-1.4\n%recover-pdf-body\n", StandardCharsets.UTF_8);
        UUID jobId = createFixedJob(dir, List.of(pdf.toString()), List.of());
        var run = jobService.startRun(jobId);
        jobService.executeRun(run.getId());

        PipelineTask failed = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorMessage()).contains("模拟第2页OCR失败");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);

        // 重试恢复：第二次尝试从 0/3→3/3 重新完成并清空 readingProgress
        var reactivated = jobService.activateRunForRetry(failed.getId());
        jobService.executeBookTask(failed.getId(), reactivated.getId());

        PipelineTask recovered = taskRepository.findById(failed.getId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo("SUCCESS");
        assertThat(recovered.getCurrentAttemptNo()).isGreaterThanOrEqualTo(2);
        assertThat(recovered.getOrganizationOutcome()).doesNotContainKey("readingProgress");
        assertThat(recovered.getOrganizationOutcome()).containsKey("information");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(ocr.attempts.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @SuppressWarnings("unchecked")
    void inFlightDocumentPurposeQueuesBehindActiveRunAndHandoverCompletesAutomatically(boolean include) throws Exception {
        var gated = new GatedMetadataSource();
        install(gated);
        Path dir = Files.createDirectory(mediaDir.toRealPath().resolve("purpose-active-" + include));
        Path purposeFile = Files.writeString(dir.resolve("书源导入-" + include + ".txt"), "https://example.org/source-" + include + ".json\n", StandardCharsets.UTF_8);
        Path bookFile = Files.writeString(dir.resolve("active-book-" + include + ".txt"),
                "书名：运行中并行正文-" + include + "\n作者：测试作者\n第一章 开始\n这是一本正常的测试小说正文（" + include + "），用来保持本次运行处于活跃状态。\n",
                StandardCharsets.UTF_8);

        UUID jobId = createFixedJob(dir, List.of(purposeFile.toString(), bookFile.toString()), List.of(gated.sourceId()));
        var run = jobService.startRun(jobId);
        var worker = CompletableFuture.runAsync(() -> jobService.executeRun(run.getId()));
        PipelineTask pendingPurpose;
        String inputHash;
        try {
            assertThat(gated.entered.await(20, TimeUnit.SECONDS)).as("sibling book must hold the run active").isTrue();
            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                    assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId()))
                            .anySatisfy(t -> assertThat(t.getStatus()).isEqualTo("PENDING_ARBITRATION")));

            var tasks = taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
            pendingPurpose = tasks.stream().filter(t -> "PENDING_ARBITRATION".equals(t.getStatus())).findFirst().orElseThrow();
            assertThat(ResumeCredential.waitingKind(pendingPurpose)).isEqualTo("DOCUMENT_PURPOSE");
            Map<String, Object> review = (Map<String, Object>) pendingPurpose.getOrganizationOutcome().get("purposeReview");
            inputHash = String.valueOf(review.get("inputHash"));
            assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.RUNNING);

            // 运行活跃时提交用途裁决：返回 202 排队续跑，决策落库并授予续跑凭据
            var resp = http.postForEntity("/api/pipeline/tasks/" + pendingPurpose.getId() + "/purpose",
                    Map.of("inputHash", inputHash, "include", include), Map.class);
            assertThat(resp.getStatusCode().value()).as("response=%s", resp.getBody()).isEqualTo(202);
            assertThat(resp.getBody())
                    .containsEntry("dispatchAccepted", true)
                    .containsEntry("queued", true)
                    .containsEntry("decision", include ? "INCLUDE" : "SKIP");

            PipelineTask afterSave = taskRepository.findById(pendingPurpose.getId()).orElseThrow();
            assertThat(afterSave.getStatus()).isEqualTo("PENDING_ARBITRATION");
            assertThat(ResumeCredential.holds(afterSave)).isTrue();
            assertThat(((Map<String, Object>) afterSave.getOrganizationOutcome().get("purposeReview")).get("decision"))
                    .isEqualTo(include ? "INCLUDE" : "SKIP");

            // 排队期重复提交必须返回 409，防止覆盖或重复授凭
            var duplicate = http.postForEntity("/api/pipeline/tasks/" + pendingPurpose.getId() + "/purpose",
                    Map.of("inputHash", inputHash, "include", !include), Map.class);
            assertThat(duplicate.getStatusCode().value()).isEqualTo(409);
        } finally {
            gated.release.countDown();
            worker.get(40, TimeUnit.SECONDS);
        }

        // 兄弟件完成后释放执行权，RunResumeHandover 自动接手并收敛到 INCLUDE→SUCCESS / SKIP→SKIPPED
        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            var current = taskRepository.findById(pendingPurpose.getId()).orElseThrow();
            assertThat(current.getStatus()).isEqualTo(include ? "SUCCESS" : "SKIPPED");
        });
        PipelineTask finalPurpose = taskRepository.findById(pendingPurpose.getId()).orElseThrow();
        assertThat(ResumeCredential.idOf(finalPurpose)).isNull();
        assertThat(finalPurpose.getOrganizationOutcome()).doesNotContainKey("waiting");
        assertThat(runRepository.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test
    @SuppressWarnings("unchecked")
    void inFlightDocumentPurposeCancellationBlocksHandoverAndRecoveryResumesDurableDecision() throws Exception {
        // 1. 取消边界：运行中排队用途裁决后取消 Run，收割必须让位、不得继续入库，取消后迟到 POST 返回 409
        var gated = new GatedMetadataSource();
        install(gated);
        Path cancelDir = Files.createDirectory(mediaDir.toRealPath().resolve("purpose-cancel"));
        Path purposeFile = Files.writeString(cancelDir.resolve("书源导入.txt"), "https://example.org/cancel-source.json\n", StandardCharsets.UTF_8);
        Path bookFile = Files.writeString(cancelDir.resolve("cancel-sibling.txt"),
                "书名：取消边界兄弟书\n作者：测试作者\n第一章\n等待取消收敛。\n", StandardCharsets.UTF_8);

        UUID cancelJobId = createFixedJob(cancelDir, List.of(purposeFile.toString(), bookFile.toString()), List.of(gated.sourceId()));
        var cancelRun = jobService.startRun(cancelJobId);
        var worker = CompletableFuture.runAsync(() -> jobService.executeRun(cancelRun.getId()));
        UUID cancelPurposeTaskId;
        String cancelHash;
        try {
            assertThat(gated.entered.await(20, TimeUnit.SECONDS)).isTrue();
            Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                    assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(cancelRun.getId()))
                            .anySatisfy(t -> assertThat(t.getStatus()).isEqualTo("PENDING_ARBITRATION")));
            var pending = taskRepository.findByRunIdOrderByCreatedAtAsc(cancelRun.getId()).stream()
                    .filter(t -> "PENDING_ARBITRATION".equals(t.getStatus())).findFirst().orElseThrow();
            cancelPurposeTaskId = pending.getId();
            cancelHash = String.valueOf(((Map<String, Object>) pending.getOrganizationOutcome().get("purposeReview")).get("inputHash"));

            var queuedResp = http.postForEntity("/api/pipeline/tasks/" + cancelPurposeTaskId + "/purpose",
                    Map.of("inputHash", cancelHash, "include", true), Map.class);
            assertThat(queuedResp.getStatusCode().value()).isEqualTo(202);

            var cancelResp = http.postForEntity("/api/pipeline/runs/" + cancelRun.getId() + "/cancel",
                    Map.of("reason", "取消优先验收"), Map.class);
            assertThat(cancelResp.getStatusCode().value()).isEqualTo(200);
        } finally {
            gated.release.countDown();
            worker.get(40, TimeUnit.SECONDS);
        }

        assertThat(runRepository.findById(cancelRun.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
        PipelineTask unresumed = taskRepository.findById(cancelPurposeTaskId).orElseThrow();
        assertThat(unresumed.getStatus()).isNotEqualTo("SUCCESS");
        assertThat(unresumed.getAssetId()).isNull();
        var latePost = http.postForEntity("/api/pipeline/tasks/" + cancelPurposeTaskId + "/purpose",
                Map.of("inputHash", cancelHash, "include", false), Map.class);
        assertThat(latePost.getStatusCode().value()).isEqualTo(409);

        // 2. 恢复边界：决策已持久化并授凭但即时派发未发生（模拟重启/派发中断），继续运行由收割自动完成
        Path recoverDir = Files.createDirectory(mediaDir.toRealPath().resolve("purpose-recover"));
        Path recoverFile = Files.writeString(recoverDir.resolve("书源导入.txt"), "https://example.org/recover-source.json\n", StandardCharsets.UTF_8);
        UUID recoverJobId = createFixedJob(recoverDir, List.of(recoverFile.toString()), List.of());
        var recoverRun = jobService.startRun(recoverJobId);
        jobService.executeRun(recoverRun.getId());

        PipelineTask awaiting = taskRepository.findByRunIdOrderByCreatedAtAsc(recoverRun.getId()).get(0);
        assertThat(awaiting.getStatus()).isEqualTo("PENDING_ARBITRATION");
        String recoverHash = String.valueOf(((Map<String, Object>) awaiting.getOrganizationOutcome().get("purposeReview")).get("inputHash"));
        // 仅提交持久裁决，不派发 resume —— 模拟提交后进程中断
        var saved = purposeReview.decide(awaiting.getId(), recoverHash, false);
        assertThat(saved.decision()).isEqualTo("SKIP");
        assertThat(ResumeCredential.holds(taskRepository.findById(awaiting.getId()).orElseThrow())).isTrue();

        // 通过既有任务恢复 HTTP 入口恢复：消费持久凭据、移除 waiting 并收敛为 SKIPPED
        var resumeResp = http.postForEntity("/api/scrape/tasks/" + awaiting.getId() + "/resume", null, Map.class);
        assertThat(resumeResp.getStatusCode().value()).as("resumeResp=%s", resumeResp.getBody()).isEqualTo(200);
        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(taskRepository.findById(awaiting.getId()).orElseThrow().getStatus()).isEqualTo("SKIPPED"));

        PipelineTask recovered = taskRepository.findById(awaiting.getId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo("SKIPPED");
        assertThat(ResumeCredential.idOf(recovered)).isNull();
        assertThat(recovered.getOrganizationOutcome()).doesNotContainKey("waiting");
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(runRepository.findById(recoverRun.getId()).orElseThrow().getStatus())
                        .isEqualTo(PipelineRunStatus.SKIPPED));
    }

    private UUID createFixedJob(Path directory, List<String> files, List<String> sources) {
        products.saveOrganizerSettings(Map.of(
                "capabilities", Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false),
                "retries", 0, "exhausted", "continue"));
        var created = products.createJob("novel-organizer", new ProductJobRequest(
                null, new ProductJobRequest.StoragePath(localNodeId, directory.toString()),
                Map.of(), Map.of(), files));
        var job = jobRepository.findById(created.id()).orElseThrow();
        var request = new LinkedHashMap<String, Object>(job.getBookRequest());
        request.put("requiredFields", List.of());
        request.put("sources", sources);
        job.setBookRequest(request);
        jobRepository.saveAndFlush(job);
        return job.getId();
    }

    private void install(BookMetadataPlugin plugin) {
        sourcePlugins.put(plugin.sourceId(),
                new Pf4jPluginManager.MetadataCapability("fixture-" + plugin.sourceId(), "1.0", plugin));
    }

    private static final class ControlledOcrPdfReader implements BookReaderPlugin {
        final CountDownLatch reachedPage1 = new CountDownLatch(1);
        final CountDownLatch releasePage2 = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        private final boolean failFirstAttempt;
        private final boolean reportLateAfterCancel;

        ControlledOcrPdfReader(boolean failFirstAttempt, boolean reportLateAfterCancel) {
            this.failFirstAttempt = failFirstAttempt;
            this.reportLateAfterCancel = reportLateAfterCancel;
        }

        @Override public Set<MediaFormat> formats() { return Set.of(MediaFormat.PDF); }
        @Override public BookPluginSettings settings() {
            return new BookPluginSettings("PdfBookReader", new PluginConfigurationSpec(List.of(), Set.of()));
        }

        @Override
        public Result readBook(Input input) throws IOException {
            int attempt = attempts.incrementAndGet();
            input.cancellation().run();
            input.progress().report("OCR", 0, 3);
            input.progress().report("OCR", 1, 3);
            reachedPage1.countDown();
            try {
                if (!releasePage2.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("OCR test gate not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("OCR interrupted", interrupted);
            }
            if (reportLateAfterCancel) {
                // 即使在取消已落地时有迟到进度上报，也不得污染终态，随后在取消检查点中止。
                input.progress().report("OCR", 2, 3);
            }
            input.cancellation().run();
            if (failFirstAttempt && attempt == 1) {
                throw new IOException("模拟第2页OCR失败");
            }
            input.progress().report("OCR", 2, 3);
            input.progress().report("OCR", 3, 3);
            String hash = DigestUtil.computeContentHash(input.source());
            String body = "书名：受控OCR测试书\n作者：测试作者\n第一章 起始\n三页扫描识别完成。\n";
            Path archive = input.workspace().allocate("controlled-ocr-" + UUID.randomUUID() + ".pdfbook");
            PdfBookPackage.write(input.source(), body, archive);
            var ref = new BookPackageReference(DigestUtil.computeContentHash(archive), Files.size(archive),
                    () -> Files.newInputStream(archive));
            return new Result(BookDocument.packaged(MediaFormat.PDF, input.fileName(), body, ref),
                    hash, Files.size(input.source()), null,
                    Map.of("pages", FieldValue.of(3, Confidence.HIGH),
                            "title", FieldValue.of("受控OCR测试书", Confidence.HIGH)),
                    null, List.of());
        }
    }

    private static final class GatedMetadataSource implements BookMetadataPlugin {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override public String sourceId() { return "source-gated-r7"; }
        @Override public Declaration declaration() {
            return new Declaration("Fixture-Gated-R7", sourceId(), false,
                    new PluginConfigurationSpec(List.of(), Set.of()), Set.of());
        }
        @Override public Result lookup(Input input) {
            entered.countDown();
            try {
                if (!release.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("gated source not released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return new Result(Status.FOUND, Map.of("summary", FieldValue.of("受控门闩简介", Confidence.HIGH)),
                    null, true, List.of(), null);
        }
    }
}
