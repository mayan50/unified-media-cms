package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 一·2 任务失败收口（隔离一次性 PG + 受控 LOCAL 存储 + 关闭联网能力）。
 * <p>
 * 反例契约：发布段抛 {@link NoSuchMethodError}（组件二进制不兼容，Error 非
 * Exception）时——文件执行边界必须把该任务收口为 FAILED＋分类文案
 * 「服务组件版本不兼容，处理未完成」，完整 JVM 报文只留服务日志；
 * Run 按既有聚合进 FAILED 且错误信息同样分类（不外显原始 JVM 报文）；
 * 兄弟任务按既有状态规则继续走完自身生命周期；执行权正常释放。
 * 修复前红点：任务行永远停在 RUNNING、无错误信息，Run 被 executor
 * fallback 标 FAILED 且外显原始 NoSuchMethodError 报文，后续文件不再派发。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(listeners=LinkageErrorTaskClosureIntegrationTest.DatabaseCleanupListener.class,
        mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LinkageErrorTaskClosureIntegrationTest {

    /** Close background workers and datasource before removing this class's random database. */
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception { dropTestDatabase(); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");

    private static final String DB_NAME = "linkage_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;
    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot=Files.createTempDirectory("linkage-closure-it-");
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
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired StorageNodeRepository storageNodeRepository;
    @Autowired com.unifiedmedia.cms.product.ProductService products;

    /** 发布执行器：首个调用抛受控 NoSuchMethodError，其余照常执行。 */
    @org.springframework.boot.test.mock.mockito.SpyBean
    com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor vfs;

    static UUID localNodeId;
    static void dropTestDatabase() { dropDatabase(DB_NAME); }
    private static void dropDatabase(String name) {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    @BeforeEach
    void seedStorage() {
        if (localNodeId == null) {
            StorageNode node = StorageNode.builder()
                    .name("IT-本地存储-失败收口").providerType("LOCAL")
                    .isReadonly(false)
                    .connectionConfig("{}").build();
            localNodeId = storageNodeRepository.save(node).getId();
        }
    }

    /** 与 13:34 现场同族：发布段调用方命中缺失的组件方法（Error，非 Exception）。 */
    private void injectFirstPublicationLinkageError() {
        var fired=new AtomicBoolean(false);
        org.mockito.Mockito.doAnswer(invocation->{
            if(fired.compareAndSet(false,true))
                throw new NoSuchMethodError("fixture: com.unifiedmedia.cms.pipeline.core.StorageAdapter.publishWithLocator(...) missing");
            return invocation.callRealMethod();
        }).when(vfs).execute(org.mockito.ArgumentMatchers.<List<com.unifiedmedia.cms.pipeline.core.VfsSaveCommand>>any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.<java.util.function.Function<com.unifiedmedia.cms.pipeline.core.TargetEntityType,com.unifiedmedia.cms.pipeline.executor.PublicationRecordWriter>>any());
    }

    private PipelineRun batch(String mode,String... contents) throws Exception {
        Path directory=Files.createDirectory(mediaDir.resolve(UUID.randomUUID().toString())).toRealPath();
        var selected=new java.util.ArrayList<String>();
        for(int i=0;i<contents.length;i++){
            Path file=directory.resolve("book-"+(i+1)+".txt");
            // 每本唯一正文：同 hash 会命中 BookInputReuseService 的恢复复用捷径，
            // 直接 SUCCESS 且不进任何阶段（首轮串行用例因此假绿过）。
            Files.writeString(file,contents[i]+"\n批次标识 "+UUID.randomUUID()+"\n");selected.add(file.toString());
        }
        products.saveOrganizerSettings(Map.of("capabilities",Map.of(
                "analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",2,"exhausted","continue"));
        var submitted=products.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                null,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(localNodeId,directory.toString()),
                Map.of(),Map.of(),selected));
        var run=runRepository.findById(submitted.runId()).orElseThrow();
        var config=new LinkedHashMap<String,Object>(run.getJobConfigsSnapshot());
        config.put("executionMode",mode);run.setJobConfigsSnapshot(config);
        return runRepository.saveAndFlush(run);
    }

    private static final String SHORT="第一章 开始\n独立的短篇正文。\n第二章 结束\n保存属于自己的资料。\n";

    @Test void parallelPublicationLinkageErrorConvergesTaskAndSiblingsContinue() throws Exception {
        var run=batch("parallel",SHORT,SHORT,SHORT);
        injectFirstPublicationLinkageError();
        jobService.executeRun(run.getId());
        var tasks=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(tasks).hasSize(3);
        var failed=tasks.stream().filter(t->PipelineTaskStatus.FAILED.name().equals(t.getStatus())).toList();
        assertThat(failed).hasSize(1);
        assertThat(failed.get(0).getErrorMessage())
                .contains("服务组件版本不兼容").doesNotContain("NoSuchMethodError").doesNotContain("publishWithLocator");
        var siblings=tasks.stream().filter(t->!failed.contains(t)).toList();
        assertThat(siblings).hasSize(2).allSatisfy(t->{
            assertThat(t.getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
            assertThat(t.getContentVersionId()).isNotNull();
        });
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getErrorMessage()).contains("服务组件版本不兼容").doesNotContain("NoSuchMethodError");
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getExecutionOwner()).isNull();
    }

    @Test void serialPublicationLinkageErrorConvergesTaskAndNextFileContinues() throws Exception {
        var run=batch("serial",SHORT,SHORT);
        injectFirstPublicationLinkageError();
        jobService.executeRun(run.getId());
        var tasks=taskRepository.findByRunIdOrderByCreatedAtAsc(run.getId());
        assertThat(tasks).hasSize(2);
        var first=tasks.get(0);
        assertThat(first.getStatus()).isEqualTo(PipelineTaskStatus.FAILED.name());
        assertThat(first.getErrorMessage()).contains("服务组件版本不兼容").doesNotContain("NoSuchMethodError");
        assertThat(tasks.get(1).getStatus()).isEqualTo(PipelineTaskStatus.SUCCESS.name());
        var saved=runRepository.findById(run.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(saved.getErrorMessage()).contains("服务组件版本不兼容").doesNotContain("NoSuchMethodError");
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getExecutionOwner()).isNull();
    }
}
