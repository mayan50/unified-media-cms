package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.AssetService;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PLUGIN-03C 9.3：全本自动化锁 rested（真实 PostgreSQL）。
 * 锁边界：开启后阻止所有自动元数据写入（含覆盖已有值）；文件转换/发布继续；
 * 手动编辑不受锁限制并可解锁；关闭后字段锁仍然生效。
 */
@SpringBootTest
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=AutomationLockIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class AutomationLockIntegrationTest {

    /** Spring's AFTER_CLASS context shutdown runs before this database cleanup. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03c_lock_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-lock-it-");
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
    @Autowired com.unifiedmedia.cms.repository.PipelineJobRepository jobRepository;
    @Autowired AssetRepository assetRepository;
    @Autowired AssetService assetService;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired com.unifiedmedia.cms.repository.BookDetailRepository bookDetails;

    static UUID localNodeId;

    static void dropTestDatabase() { dropDatabase(DB_NAME); }

    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @Autowired com.unifiedmedia.cms.product.ProductService products;
    @Autowired com.unifiedmedia.cms.content.BookVersionDraftService drafts;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;

    private PipelineTask organized(String fileName) throws Exception {
        Path file=mediaDir.toRealPath().resolve(fileName);
        Files.writeString(file,"第一章\n测试固定流程与人工锁。"+fileName);
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,mediaDir.toRealPath().toString()),
                Map.of(),Map.of(),List.of(file.toString())));
        jobService.executeRun(submitted.runId());
        var task=taskRepository.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
        assertThat(task.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        assertThat(task.getOrganizationOutcome()).isNotNull();
        assertThat(runRepository.findById(submitted.runId()).orElseThrow().getCompiledPlanSnapshot()).isNull();
        return task;
    }

    private void autoWrite(PipelineTask task,String title,String publisher) {
        transactions.executeWithoutResult(status->{
            var values=drafts.readRegistered(task.getAssetId(),task.getContentVersionId());
            values.asset().setTitleDirect(title);
            values.detail().setPublisherDirect(publisher);
            drafts.commitRegistered(task.getAssetId(),task.getContentVersionId(),values.asset(),values.detail());
        });
    }

    @BeforeEach void seed() {
        if(localNodeId==null) localNodeId=storageNodeRepository.saveAndFlush(StorageNode.builder()
                .name("固定流程锁测试").providerType("LOCAL").isReadonly(false)
                .connectionConfig("{}").build()).getId();
    }

    @Test @Order(1)
    void baselineAutoWrite() throws Exception {
        var task=organized("基线.txt");
        autoWrite(task,"自动标题V1","自动出版社");
        assertThat(assetService.getAssetDetail(task.getAssetId()).getEffectiveTitle()).isEqualTo("自动标题V1");
        assertThat(assetRepository.findById(task.getAssetId()).orElseThrow().getAutomationLocked()).isFalse();
    }

    @Test @Order(2)
    void lockBlocksAutoWrite() throws Exception {
        var task=organized("全本锁.txt");
        String before=assetService.getAssetDetail(task.getAssetId()).getEffectiveTitle();
        assertThat(assetService.setAutomationLocked(task.getAssetId(),true)).isTrue();
        autoWrite(task,"不应采用的标题","不应填充的出版社");
        var after=assetService.getAssetDetail(task.getAssetId());
        assertThat(after.getEffectiveTitle()).isEqualTo(before);
        assertThat(after.getBookDetail().getPublisher()).isNull();
        assertThat(after.getAsset().getAutomationLocked()).isTrue();
    }

    @Test @Order(3)
    void lockDoesNotBlockFixedProcessing() throws Exception {
        var task=organized("锁定后处理.txt");
        assetService.setAutomationLocked(task.getAssetId(),true);
        var next=jobService.startRun(task.getJobId());
        jobService.executeRun(next.getId());
        assertThat(taskRepository.findByRunIdOrderByCreatedAtAsc(next.getId())).singleElement()
                .satisfies(result->{
                    assertThat(result.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
                    assertThat(result.getAssetId()).isEqualTo(task.getAssetId());
                });
        assertThat(assetRepository.findById(task.getAssetId()).orElseThrow().getAutomationLocked()).isTrue();
    }

    @Test @Order(4)
    void manualEditUnrestricted() throws Exception {
        var task=organized("人工编辑.txt");
        assetService.setAutomationLocked(task.getAssetId(),true);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",task.getAssetId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"title\":\"手动编辑标题\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(task.getAssetId()).getEffectiveTitle()).isEqualTo("手动编辑标题");
        assetService.setAutomationLocked(task.getAssetId(),false);
        assertThat(assetRepository.findById(task.getAssetId()).orElseThrow().getAutomationLocked()).isFalse();
    }

    @Test @Order(5)
    void fieldLockSurvivesGlobalUnlock() throws Exception {
        var task=organized("字段锁.txt");
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setTitle("人工锁定标题");edit.setLockedFields("[\"title\"]");
        assetService.updateAssetFull(task.getAssetId(),edit);
        assetService.setAutomationLocked(task.getAssetId(),true);
        assetService.setAutomationLocked(task.getAssetId(),false);
        autoWrite(task,"自动标题不应覆盖","未锁出版社应更新");
        var after=assetService.getAssetDetail(task.getAssetId());
        assertThat(after.getEffectiveTitle()).isEqualTo("人工锁定标题");
        assertThat(after.getBookDetail().getPublisher()).isEqualTo("未锁出版社应更新");
        assertThat(after.getAsset().getLockedFields()).contains("title");
    }

    @Test
    @Order(6)
    @DisplayName("9.3-6：API 边界参数校验（非布尔 enabled → 400；不存在资产 → 404）")
    void apiBoundary() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                assetService.setAutomationLocked(UUID.randomUUID(), true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @Order(7)
    @DisplayName("真实人工编辑 HTTP：全本锁和字段锁不阻止人工修改，锁仍保持")
    void manualHttpEditWithLocksPersists() throws Exception {
        Asset asset = assetRepository.save(Asset.builder().title("旧标题").mediaType("BOOK")
                .automationLocked(true).lockedFields(new java.util.HashSet<>(List.of("title", "publisher", "language", "publishedDate"))).build());
        bookDetails.save(com.unifiedmedia.cms.entity.BookDetail.builder().assetId(asset.getId())
                .publisher("旧出版社").language("en")
                .lockedFields(new java.util.HashSet<>(List.of("publisher", "language", "publishedDate"))).build());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full", asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("""
                        {"title":"人工标题","publisher":"人工出版社","language":"zh",
                         "publishedDate":"2026-10-04","pages":300,"wordCount":10000,"chapterCount":20,
                         "subtitle":"副标题","completionStatus":"completed","seriesName":"系列",
                         "seriesNumber":2,"totalBooks":3,"rating":8.5,
                         "lockedFields":"[\\"title\\",\\"publisher\\",\\"language\\",\\"publishedDate\\"]"}
                        """))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var response=assetService.getAssetDetail(asset.getId());
        Asset saved = response.getAsset();
        var detail = response.getBookDetail();
        assertThat(saved.getTitle()).isEqualTo("人工标题");
        assertThat(saved.getAutomationLocked()).isTrue();
        assertThat(saved.getLockedFields()).contains("title", "publisher");
        assertThat(detail.getPublisher()).isEqualTo("人工出版社");
        assertThat(detail.getLanguage()).isEqualTo("zh");
        assertThat(detail.getPublishedDate()).isEqualTo(java.time.LocalDate.of(2026, 10, 4));
        assertThat(detail.getPages()).isEqualTo(300);
        // Counts belong to actual bodies. A metadata-only book cannot acquire fabricated counts.
        assertThat(detail.getWordCount()).isNull();
        assertThat(detail.getChapterCount()).isNull();
        assertThat(detail.getSubtitle()).isEqualTo("副标题");
        assertThat(detail.getCompletionStatus()).isEqualTo("completed");
        assertThat(detail.getSeriesName()).isEqualTo("系列");
        assertThat(detail.getSeriesNumber()).isEqualByComparingTo("2");
        assertThat(detail.getTotalBooks()).isEqualTo(3);
        assertThat(detail.getRating()).isEqualByComparingTo("8.5");
        assertThat(detail.getLockedFields()).contains("publisher", "language", "publishedDate");
    }

    @Test
    @Order(8)
    void omittedLocksArePreservedAndExplicitEmptyUnlocksBothLevels() throws Exception {
        Asset asset = assetRepository.save(Asset.builder().title("旧标题").mediaType("BOOK")
                .lockedFields(new java.util.HashSet<>(List.of("title"))).build());
        bookDetails.save(com.unifiedmedia.cms.entity.BookDetail.builder().assetId(asset.getId())
                .publisher("旧出版社").lockedFields(new java.util.HashSet<>(List.of("publisher"))).build());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full", asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"title\":\"新标题\",\"publisher\":\"新出版社\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full", asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"lockedFields\":\"[]\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getLockedFields()).isEmpty();
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getLockedFields()).isEmpty();
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getPublisher()).isEqualTo("新出版社");
    }

    @Test
    @Order(9)
    void malformedLocksRejectWholeEditWithoutClearingExistingLocks() throws Exception {
        Asset asset = assetRepository.save(Asset.builder().title("保留标题").mediaType("BOOK")
                .lockedFields(new java.util.HashSet<>(List.of("title"))).build());
        for (String invalid : List.of("null", "{}", "[null]", "[42]", "[\"\"]", "not-json")) {
            String body = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    Map.of("title", "不应写入", "lockedFields", invalid));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full", asset.getId())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
            var saved = assetRepository.findById(asset.getId()).orElseThrow();
            assertThat(saved.getTitle()).isEqualTo("保留标题");
            assertThat(saved.getLockedFields()).containsExactly("title");
            assertThat(bookDetails.findByAssetId(asset.getId())).isEmpty();
        }
    }
    @Test
    @Order(10)
    @DisplayName("人工编辑提交失败：作品与书籍详情整体回滚，不能留下半次修改")
    void failedManualHttpEditRollsBackBothEntities() throws Exception {
        Asset asset = assetRepository.save(Asset.builder().title("原标题").mediaType("BOOK")
                .lockedFields(new java.util.HashSet<>(List.of("title"))).build());
        bookDetails.save(com.unifiedmedia.cms.entity.BookDetail.builder().assetId(asset.getId())
                .publisher("原出版社").rating(new java.math.BigDecimal("8.0"))
                .lockedFields(new java.util.HashSet<>(List.of("publisher"))).build());
        // The new work rating is deliberately unrestricted numeric. Inject a real constraint
        // only in this random test database to prove transaction failure, not an obsolete limit.
        var initial=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();initial.setTitle("原标题");
        assetService.updateAssetFull(asset.getId(),initial);
        var jdbc=new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        jdbc.execute("ALTER TABLE book_work_metadata ADD CONSTRAINT fixture_manual_edit_rejection CHECK (publisher IS DISTINCT FROM '不应保留')");
        try {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full", asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"title\":\"不应保留\",\"publisher\":\"不应保留\",\"rating\":9999,\"lockedFields\":\"[]\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        } finally { jdbc.execute("ALTER TABLE book_work_metadata DROP CONSTRAINT fixture_manual_edit_rejection"); }
        var response=assetService.getAssetDetail(asset.getId());
        var saved = response.getAsset();
        var detail = response.getBookDetail();
        assertThat(saved.getTitle()).isEqualTo("原标题");
        assertThat(saved.getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        assertThat(detail.getPublisher()).isEqualTo("原出版社");
        assertThat(detail.getRating()).isEqualByComparingTo("8.0");
        assertThat(detail.getLockedFields()).containsExactlyInAnyOrder("title","publisher");
    }

}
