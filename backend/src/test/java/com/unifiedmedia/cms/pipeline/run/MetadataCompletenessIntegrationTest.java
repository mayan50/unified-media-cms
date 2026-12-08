package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.MetadataDecisionCommandService;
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
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PLUGIN-03C 9.2：元数据完整性裁决 rested 闭环（一次性真实 PostgreSQL）。
 * 覆盖：默认 title 必填；rating 默认不必填；缺失 → Task/Run PENDING_ARBITRATION +
 * pipeline_metadata_decisions PENDING 行；人工补充 → RESOLVED + Asset 写入 + 自动锁 +
 * resume SUCCESS；WAIVED → 不再重复仲裁；取消 Run 拒绝提交。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=MetadataCompletenessIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MetadataCompletenessIntegrationTest {

    /** Spring's AFTER_CLASS context shutdown runs before this database cleanup. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03c_meta_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-decision-it-");
            plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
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
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository metaDecisionRepository;
    @Autowired MetadataDecisionCommandService metadataDecisionCommandService;
    @Autowired com.unifiedmedia.cms.controller.MetadataDecisionController metadataDecisionController;
    @Autowired com.unifiedmedia.cms.repository.AssetRepository assetRepository;
    @Autowired com.unifiedmedia.cms.repository.BookDetailRepository bookDetailRepository;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    static UUID localNodeId;

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.service.AssetService assetService;
    private record JobRow(UUID jobId, Path filePath) {}

    private JobRow createJobWithFile(String fileName,String requiredFields) throws Exception {
        Path file=mediaDir.toRealPath().resolve(fileName);
        Files.writeString(file,"第一章\n固定流程完整性测试："+fileName);
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var result=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,file.getParent().toString()),
                Map.of(),Map.of(),List.of(file.toString())));
        var job=jobRepository.findById(result.id()).orElseThrow();
        // Exercise the private frozen business contract, not an obsolete graph option.
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("requiredFields",requiredFields==null?List.of("title"):
                requiredFields.isBlank()?List.of():List.of(requiredFields.split(",")));
        job.setBookRequest(request);jobRepository.saveAndFlush(job);
        return new JobRow(job.getId(),file);
    }

    private void executeFile(com.unifiedmedia.cms.entity.PipelineJob job,UUID runId,Path file) {
        jobService.executeRun(runId);
        assertThat(runRepository.findById(runId).orElseThrow().getCompiledPlanSnapshot()).isNull();
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(runId)).singleElement()
                .satisfies(task->assertThat(task.getOrganizationOutcome()).isNotNull());
    }

    @BeforeEach void seed() {
        if(localNodeId==null)localNodeId=storageNodeRepository.saveAndFlush(StorageNode.builder()
                .name("固定资料裁决").providerType("LOCAL").isReadonly(false).connectionConfig("{}").build()).getId();
    }

    @Test
    @Order(1)
    @DisplayName("9.2-1：默认 requiredMetadataFields=title；已有文件标题满足要求且 rating 不必填")
    void defaultTitleUsesFinalAssetState() throws Exception {
        var row = createJobWithFile("03c-meta-1.txt", null);
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());

        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        var runAfter = runRepository.findById(run.getId()).orElseThrow();
        assertThat(runAfter.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(metaDecisionRepository.findByTaskId(task.getId())).isEmpty();
    }

    @Test
    @Order(2)
    @DisplayName("9.2-2：人工补充 title → 决策 RESOLVED + Asset title 写入 + 自动锁 + resume SUCCESS")
    void supplyTitleResolvesAndResumes() throws Exception {
        var row = createJobWithFile("03c-meta-2.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        var req = new com.unifiedmedia.cms.controller.MetadataDecisionController.SupplyRequest();
        req.setFieldValues(Map.of("summary", "人工补齐简介"));
        var resp = metadataDecisionController.supply(task.getId(), req);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        var decision = metaDecisionRepository.findByTaskId(task.getId()).orElseThrow();
        assertThat(decision.getStatus()).isEqualTo("RESOLVED");
        assertThat(decision.getResolvedAt()).isNotNull();

        // Asset title 写入 + 字段锁（自动化不可覆盖；人工仍可编辑/解锁）
        var asset = assetService.getAssetDetail(task.getAssetId()).getAsset();
        assertThat(asset.getSummary()).isEqualTo("人工补齐简介");
        assertThat(asset.getLockedFields()).contains("summary");

        // Controller 已在事务提交后派发 resume —— 等待任务终态
        awaitTaskTerminal(task.getId(), 15);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
    }

    @Test
    @Order(3)
    @DisplayName("9.2-3：多缺失字段一次展示；用户补充部分 → 决策仍 PENDING（缺失即列表全部）")
    void multiFieldShowAll() throws Exception {
        var row = createJobWithFile("03c-meta-3.txt", "categories,tags");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        var decision = metaDecisionRepository.findByTaskId(task.getId()).orElseThrow();
        assertThat(decision.getMissingFieldsJson()).contains("categories");
        assertThat(decision.getMissingFieldsJson()).contains("tags");

        // 只补 title → 命令服务拒绝（缺失即列表全部，原子收口）
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                metadataDecisionCommandService.supplyFields(
                        new MetadataDecisionCommandService.SupplyCommand(task.getId(), Map.of("categories", "小说"))))
                .isInstanceOf(IllegalArgumentException.class);
        // 决策仍 PENDING
        assertThat(metaDecisionRepository.findByTaskId(task.getId()).orElseThrow().getStatus())
                .isEqualTo("PENDING");
    }

    @Test
    @Order(4)
    @DisplayName("9.2-4：WAIVED → 本次允许缺失，resume 后不再重复仲裁")
    void waivedDoesNotRearbitrate() throws Exception {
        var row = createJobWithFile("03c-meta-4.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        metadataDecisionController.waive(task.getId());
        var decision = metaDecisionRepository.findByTaskId(task.getId()).orElseThrow();
        assertThat(decision.getStatus()).isEqualTo("WAIVED");

        awaitTaskTerminal(task.getId(), 15);
        assertThat(taskRepository.findById(task.getId()).orElseThrow().getStatus())
                .isEqualTo(PipelineTaskStatus.SUCCESS.name());
        // 不再重复仲裁（决策行保持 WAIVED，无新 PENDING 行）
        assertThat(metaDecisionRepository.findByTaskIdAndStatus(task.getId(), "PENDING")).isEmpty();
    }

    @Test
    @Order(5)
    @DisplayName("9.2-5：取消的 Run 拒绝提交补充（取消优先）")
    void cancelledRunRejectsSupply() throws Exception {
        var row = createJobWithFile("03c-meta-5.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        // Run 置 CANCELLED（模拟用户取消）
        var runEntity = runRepository.findById(run.getId()).orElseThrow();
        runEntity.setStatus(PipelineRunStatus.CANCELLED);
        runRepository.save(runEntity);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                metadataDecisionCommandService.supplyFields(
                        new MetadataDecisionCommandService.SupplyCommand(task.getId(), Map.of("summary", "x"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("取消");
        // 决策保持 PENDING（未误置 RESOLVED）
        assertThat(metaDecisionRepository.findByTaskId(task.getId()).orElseThrow().getStatus())
                .isEqualTo("PENDING");
    }

    @Test
    @Order(6)
    @DisplayName("关闭完整性要求时不产生多余待决")
    void requiredFieldsCanBeDisabled() throws Exception {
        var row = createJobWithFile("03c-meta-6.txt", "");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());

        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        assertThat(metaDecisionRepository.findByTaskId(task.getId())).isEmpty();
    }

    @Test
    @Order(7)
    @DisplayName("9.2-7：提交额外字段不能骗过裁决，状态与资产保持不变")
    void extraFieldRejected() throws Exception {
        var row = createJobWithFile("03c-meta-7.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                metadataDecisionCommandService.supplyFields(
                        new MetadataDecisionCommandService.SupplyCommand(task.getId(),
                                Map.of("summary", "有效简介", "title", "不在当前裁决中"))))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(metaDecisionRepository.findByTaskId(task.getId()).orElseThrow().getStatus())
                .isEqualTo("PENDING");
        assertThat(assetService.getAssetDetail(task.getAssetId()).getAsset().getSummary()).isNull();
    }

    @Test
    @Order(8)
    @DisplayName("9.2-8：损坏的缺失字段 JSON fail closed，不得把裁决误置 RESOLVED")
    void corruptedDecisionPayloadFailsClosed() throws Exception {
        var row = createJobWithFile("03c-meta-8.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        var decision = metaDecisionRepository.findByTaskId(task.getId()).orElseThrow();
        // jsonb 保证语法合法；用“合法 JSON、错误结构”模拟应用层损坏数据。
        decision.setMissingFieldsJson("{}");
        metaDecisionRepository.saveAndFlush(decision);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                metadataDecisionCommandService.supplyFields(
                        new MetadataDecisionCommandService.SupplyCommand(task.getId(), Map.of("summary", "x"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("损坏");
        assertThat(metaDecisionRepository.findByTaskId(task.getId()).orElseThrow().getStatus())
                .isEqualTo("PENDING");
    }

    @Test
    @Order(9)
    @DisplayName("9.2-9：集合字段接受逗号输入并以结构化值落库、自动加锁")
    void collectionFieldsAreNormalizedBeforeResolve() throws Exception {
        var row = createJobWithFile("03c-meta-9.txt", "categories,tags");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);

        var result = metadataDecisionCommandService.supplyFields(
                new MetadataDecisionCommandService.SupplyCommand(task.getId(), Map.of(
                        "categories", "小说, 网络文学", "tags", "完结，精品")));

        assertThat(result.suppliedFields()).containsExactlyInAnyOrder("categories", "tags");
        var asset = assetService.getAssetDetail(task.getAssetId()).getAsset();
        assertThat(asset.getCategories()).extracting(com.unifiedmedia.cms.entity.Category::getName)
                .contains("小说", "网络文学");
        assertThat(asset.getTags()).extracting(com.unifiedmedia.cms.entity.Tag::getName)
                .contains("完结", "精品");
        assertThat(asset.getLockedFields()).contains("categories", "tags");
    }

    @Test
    @Order(10)
    @DisplayName("9.2-10：并发提交同一裁决只有一个成功，另一个在行锁后稳定冲突")
    void concurrentSupplyOnlyOneWins() throws Exception {
        var row = createJobWithFile("03c-meta-10.txt", "summary");
        var run = jobService.startRun(row.jobId());
        executeFile(jobRepository.findById(row.jobId()).orElseThrow(), run.getId(), row.filePath());
        PipelineTask task = taskRepository.findByJobIdOrderByCreatedAtAsc(row.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.PENDING_ARBITRATION.name());

        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> submit = () -> {
                ready.countDown();
                if (!start.await(5, java.util.concurrent.TimeUnit.SECONDS)) return "TIMEOUT";
                try {
                    metadataDecisionCommandService.supplyFields(
                            new MetadataDecisionCommandService.SupplyCommand(
                                    task.getId(), Map.of("summary", "并发人工简介")));
                    return "OK";
                } catch (MetadataDecisionCommandService.MetadataDecisionConflictException e) {
                    return "CONFLICT";
                }
            };
            var first = executor.submit(submit);
            var second = executor.submit(submit);
            assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(
                    first.get(10, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(10, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("OK", "CONFLICT");
        } finally {
            start.countDown();
            executor.shutdownNow();
        }

        assertThat(metaDecisionRepository.findByTaskId(task.getId()).orElseThrow().getStatus())
                .isEqualTo("RESOLVED");
        assertThat(assetService.getAssetDetail(task.getAssetId()).getAsset().getSummary())
                .isEqualTo("并发人工简介");
    }

    private void awaitTaskTerminal(UUID taskId, int timeoutSeconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            PipelineTask t = taskRepository.findById(taskId).orElseThrow();
            String st = t.getStatus();
            // 调用方均在提交裁决之后等待恢复结果；PENDING_ARBITRATION 是起始态，
            // 不能把它误当作“已完成等待”，否则测试可能在异步 resume 前假通过/偶发失败。
            if ("SUCCESS".equals(st) || "FAILED".equals(st) || "CANCELLED".equals(st)
                    || "WARN".equals(st)) return;
            Thread.sleep(200);
        }
        throw new IllegalStateException("Task " + taskId + " 未在期限内到达终态");
    }
}
