package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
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

/**
 * PLUGIN-03C 9.5：100 文件批次（真实 PostgreSQL）。
 * 目录中100个文件：90成功、5待补出版社、3读取失败、2不支持格式不进入本次整理。
 * 一次真实固定流程运行，逐文件问题不阻塞批次。
 */
@SpringBootTest
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=MetadataBatch100IntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MetadataBatch100IntegrationTest {

    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "plugin03c_batch_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("fixed-batch-it-");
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
    @Autowired com.unifiedmedia.cms.product.BookTaskDrafts drafts;
    @Autowired com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository nodeLogs;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.product.BookTaskInformationStage information;
    private final AtomicInteger reads=new AtomicInteger();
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

    @BeforeEach
    void seed() throws Exception {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地-03C-BATCH").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
        org.mockito.Mockito.doAnswer(invocation->{
            com.unifiedmedia.cms.pipeline.core.VfsFile file=invocation.getArgument(3);
            reads.incrementAndGet();
            if(file.getFileName().matches("batch-09[5-7]\\.txt"))throw new java.io.IOException("fixture read failure");
            var result=(com.unifiedmedia.cms.product.BookTaskInformationStage.Result)invocation.callRealMethod();
            // Model a reader with/without a known publisher; all real draft storage and checks remain enabled.
            if(!file.getFileName().matches("batch-09[0-4]\\.txt"))
                result.drafts().book().setPublisherDirect("测试出版社");
            return new com.unifiedmedia.cms.product.BookTaskInformationStage.Result(result.information(),drafts.commit(result.drafts()));
        }).when(information).execute(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("9.5：100 文件批次 —— 90成功 + 5待补资料 + 3读取失败；2不支持格式排除；同一批次不阻塞")
    void hundredFileBatchDistribution() throws Exception {
        // 写入 100 个文件（90 个 .txt + 2 个 .unknown + …）—— 分布精确
        List<Path> paths = new ArrayList<>();
        for (int i = 0; i < 98; i++) {
            String stem = String.format("batch-%03d", i);
            Path p = mediaDir.resolve(stem + ".txt");
            Files.writeString(p, "content-" + stem);
            paths.add(p);
        }
        // 2 个格式不匹配（SKIP）
        for (int i = 98; i <= 99; i++) {
            String stem = String.format("batch-%03d", i);
            Path p = mediaDir.resolve(stem + ".totally-unknown-ext");
            Files.writeString(p, "content-" + stem);
            paths.add(p);
        }
        assertThat(paths).hasSize(100);

        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","continue"));
        var created=products.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,mediaDir.toRealPath().toString()),
                Map.of(),Map.of()));
        var job=jobRepository.findById(created.id()).orElseThrow();
        var request=new LinkedHashMap<String,Object>(job.getBookRequest());
        request.put("requiredFields",List.of("title","publisher"));job.setBookRequest(request);jobRepository.saveAndFlush(job);
        var run=jobService.startRun(job.getId());
        jobService.executeRun(run.getId());
        var all=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        // Unsupported files are excluded at directory selection, not given invented successful tasks.
        assertThat(all).hasSize(98);
        assertThat(all).allSatisfy(task-> {
            assertThat(nodeLogs.findByTaskIdOrderByStartTimeAsc(task.getId())).isEmpty();
            assertThat(task.getOrganizationOutcome()).isNotNull();
        });
        assertThat(runRepository.findById(run.getId()).orElseThrow().getCompiledPlanSnapshot()).isNull();

        int success = 0, pendingMeta = 0, failed = 0, skipped = 0;
        for (PipelineTask t : all) {
            String st = t.getStatus();
            switch (st) {
                case "SUCCESS", "WARN" -> success++;
                case "PENDING_ARBITRATION" -> pendingMeta++;
                case "FAILED" -> failed++;
                case "SKIPPED" -> skipped++;
                default -> { }
            }
        }
        // Same-run distribution: failed reads and pending decisions do not prevent the other 90 publications.
        assertThat(success).isEqualTo(90);
        assertThat(skipped).isZero();
        assertThat(pendingMeta).isEqualTo(5);
        assertThat(failed).isEqualTo(3);
        // 元数据挂起任务有 PENDING 决策行
        long pendingDecisions = 0;
        for (PipelineTask t : all) {
            if (!"PENDING_ARBITRATION".equals(t.getStatus())) continue;
            var d = metaDecisionRepository.findByTaskId(t.getId()).orElseThrow();
            if ("PENDING".equals(d.getStatus())) pendingDecisions++;
        }
        assertThat(pendingDecisions).isEqualTo(5);
        // 每个支持的文件恰好读取一次；无旧节点引擎参与。
        assertThat(reads.get()).isEqualTo(98);
        assertThat(runRepository.findById(run.getId()).orElseThrow().getExecutionOwner()).isNull();
    }
}
