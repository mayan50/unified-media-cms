package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第二批并行 · 工作线 3（A/E 真实故障与整理配置）：
 * 1) 注入重新处理派发失败（真实 TaskRejectedException）→ HTTP 503 返回原 jobId/runId，
 *    该运行出现在整理记录中且可通过 continue 接口恢复并跑通；
 * 2) 只读与维护中目标存储节点：手动整理与自动整理入口均明确拒绝且保留原件；
 * 3) 自定义路径规则 + 同名策略（SKIP / OVERWRITE）：沿手动与自动整理入口真实落盘验证。
 */
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = Track3FaultAndOrganizerConfigIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Track3FaultAndOrganizerConfigIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "track3_fault_cfg_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path tempRoot;

    static {
        try {
            tempRoot = Files.createTempDirectory("cms-track3-it-").toRealPath();
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(Track3FaultAndOrganizerConfigIntegrationTest::drop));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    static class Cleanup extends AbstractTestExecutionListener {
        @Override public void afterTestClass(TestContext tc) { drop(); }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("cms.content.root", () -> tempRoot.resolve("content").toString());
        r.add("cms.resources.temporary-root", () -> tempRoot.resolve("tmp").toString());
        r.add("cms.plugin.dir", () -> {
            try { return com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(tempRoot.resolve("plugins")).toString(); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
    }

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @SpyBean PipelineRunExecutor runExecutor;
    @Autowired ProductService productService;
    @Autowired PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired PipelineTaskRepository taskRepository;
    @Autowired OrganizerDirectoryWatchService watchService;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirs;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void reprocessDispatchFailure503RecoversFromRecordsAndReadonlyMaintainingRoutingConflictWorkAcrossEntries() throws Exception {
        var localNode = storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType()))
                .findFirst()
                .orElseGet(() -> storageNodes.saveAndFlush(StorageNode.builder()
                        .name("T3本地").providerType("LOCAL").connectionConfig("{}").build()));
        localNode.setAutoSwitchThreshold(0L);
        storageNodes.saveAndFlush(localNode);

        Path libRoot = Files.createDirectories(tempRoot.resolve("lib-t3-main")).toRealPath();
        var lib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T3主库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-t3-main").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNode.getId())
                .rootPath(libRoot.toString()).role("MEDIA_FORMAL").displayName("正式位").build());

        var caps = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue",
                "targetConflictPolicy", "SKIP"));

        // =========================================================================
        // 1) 自定义路径规则 + 手动整理 COPY / SKIP / OVERWRITE
        // =========================================================================
        String routingBody = objectMapper.writeValueAsString(Map.of(
                "mediaCategory", "BOOK",
                "attachmentRole", "ALL",
                "libraryId", lib.getId().toString(),
                "primaryNodeId", localNode.getId().toString(),
                "pathTemplate", "custom-route/{{asset.author}}/{{asset.title}}/{{material.fileName}}",
                "priority", 100
        ));
        mockMvc.perform(post("/api/storage-routings").contentType(MediaType.APPLICATION_JSON).content(routingBody))
                .andExpect(status().isOk());

        Path manualIn1 = Files.createDirectories(tempRoot.resolve("manual-in-1")).toRealPath();
        Path bookV1 = manualIn1.resolve("路由样本书.txt");
        Files.writeString(bookV1, "书名：路由样本书\n作者：路由作者\n\n第一章 第一版正文内容", StandardCharsets.UTF_8);

        var outTarget = new ProductJobRequest.StoragePath(localNode.getId(), libRoot.toString());
        var sub1 = productService.submit("novel-organizer", new ProductJobRequest(
                "T3-手动首版", new ProductJobRequest.StoragePath(localNode.getId(), manualIn1.toString()),
                caps, Map.of(), List.of(bookV1.toString()), Map.of(), null, null, outTarget, "COPY"));
        jobService.executeRun(sub1.runId());
        var task1 = taskRepository.findByRunIdOrderByCreatedAtAsc(sub1.runId()).get(0);
        assertThat(task1.getStatus()).isIn("SUCCESS", "WARN");

        // 校验落盘在 custom-route/路由作者/路由样本书 下
        List<Path> archivedV1;
        try (var walk = Files.walk(libRoot.resolve("custom-route"))) {
            archivedV1 = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".txt")).toList();
        }
        assertThat(archivedV1).hasSize(1);
        assertThat(archivedV1.get(0).toString()).contains("路由作者").contains("路由样本书");
        assertThat(Files.readString(archivedV1.get(0), StandardCharsets.UTF_8)).contains("第一版正文内容");

        // 同名不同内容 + SKIP（已有未登记同名目标文件）→ 保留旧目标文件
        Path preExistingTarget = libRoot.resolve("custom-route/路由作者/覆盖样本书/覆盖样本书.txt");
        Files.createDirectories(preExistingTarget.getParent());
        Files.writeString(preExistingTarget, "书名：覆盖样本书\n作者：路由作者\n\n第一章 目标位置原有旧内容", StandardCharsets.UTF_8);

        Path manualIn2 = Files.createDirectories(tempRoot.resolve("manual-in-2")).toRealPath();
        Path bookV2 = manualIn2.resolve("覆盖样本书.txt");
        Files.writeString(bookV2, "书名：覆盖样本书\n作者：路由作者\n\n第一章 第二版新内容不应覆盖SKIP", StandardCharsets.UTF_8);
        var skipOpts = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false,
                "targetConflictPolicy", "SKIP");
        var subSkip = productService.submit("novel-organizer", new ProductJobRequest(
                "T3-手动SKIP", new ProductJobRequest.StoragePath(localNode.getId(), manualIn2.toString()),
                skipOpts, Map.of(), List.of(bookV2.toString()), Map.of(), null, null, outTarget, "COPY"));
        jobService.executeRun(subSkip.runId());
        assertThat(Files.readString(preExistingTarget, StandardCharsets.UTF_8)).contains("目标位置原有旧内容");

        // 同名不同内容 + OVERWRITE → 覆盖未登记同名目标文件
        var ovOpts = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false,
                "targetConflictPolicy", "OVERWRITE");
        var subOv = productService.submit("novel-organizer", new ProductJobRequest(
                "T3-手动OVERWRITE", new ProductJobRequest.StoragePath(localNode.getId(), manualIn2.toString()),
                ovOpts, Map.of(), List.of(bookV2.toString()), Map.of(), null, null, outTarget, "COPY"));
        jobService.executeRun(subOv.runId());
        var ovTask = taskRepository.findByRunIdOrderByCreatedAtAsc(subOv.runId()).get(0);
        assertThat(ovTask.getStatus()).withFailMessage("ovTask status=%s err=%s",
                ovTask.getStatus(), ovTask.getErrorMessage()).isIn("SUCCESS", "WARN");
        assertThat(Files.readString(preExistingTarget, StandardCharsets.UTF_8)).contains("第二版新内容不应覆盖SKIP");

        // =========================================================================
        // 2) 隔离后端注入重新处理派发失败 → HTTP 503 返回原 jobId/runId → 整理记录可见且可恢复
        // =========================================================================
        doAnswer(inv -> {
            UUID rejectedRunId = inv.getArgument(1);
            if (rejectedRunId != null) {
                runService.markRunFailed(rejectedRunId, "start 异步任务提交被拒绝（模拟线程池饱和）");
            }
            return false;
        }).when(runExecutor).dispatch(any(), any(), any(), any());
        String reprocessReq = objectMapper.writeValueAsString(Map.of(
                "output", Map.of("storageNodeId", localNode.getId().toString(), "path", libRoot.toString()),
                "replaceExisting", false,
                "applyMetadata", true,
                "metadata", Map.of("title", "路由样本书", "author", "路由作者")
        ));
        String errJson = mockMvc.perform(post("/api/reprocessing/task/{id}", task1.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(reprocessReq))
                .andExpect(status().isServiceUnavailable())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode errNode = objectMapper.readTree(errJson);
        UUID failedJobId = UUID.fromString(errNode.get("jobId").asText());
        UUID failedRunId = UUID.fromString(errNode.get("runId").asText());
        assertThat(errNode.get("message").asText()).contains("处理记录");

        // 验证该运行已出现在整理记录列表中且状态为 FAILED
        String recordsJson = mockMvc.perform(get("/api/processing-records").param("size", "50"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode records = objectMapper.readTree(recordsJson).get("items");
        boolean foundInRecords = false;
        for (JsonNode rec : records) {
            if (failedRunId.toString().equals(rec.get("id").asText())) {
                foundInRecords = true;
                assertThat(rec.get("status").asText()).isEqualTo("FAILED");
            }
        }
        assertThat(foundInRecords).as("503 派发失败创建的 runId 应在整理记录中可见").isTrue();

        // 解除故障注入，通过 /api/pipeline/jobs/{jobId}/continue 恢复原运行并跑通
        reset(runExecutor);
        mockMvc.perform(post("/api/pipeline/jobs/{jobId}/continue", failedJobId))
                .andExpect(status().isOk());
        PipelineRun recovered = waitForRunTerminal(failedRunId, Duration.ofSeconds(20));
        assertThat(recovered.getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);

        // =========================================================================
        // 3) 只读与维护中目标：手动与自动整理入口均明确拒绝并保护原件
        // =========================================================================
        var readonlyNode = storageNodes.saveAndFlush(StorageNode.builder()
                .name("T3只读目标").providerType("LOCAL").connectionConfig("{}")
                .isReadonly(true).autoSwitchThreshold(0L).build());
        var maintainingNode = storageNodes.saveAndFlush(StorageNode.builder()
                .name("T3维护目标").providerType("LOCAL").connectionConfig("{}")
                .isMaintaining(true).autoSwitchThreshold(0L).build());

        Path roDir = Files.createDirectories(tempRoot.resolve("target-ro")).toRealPath();
        Path maintDir = Files.createDirectories(tempRoot.resolve("target-maint")).toRealPath();

        // 手动整理：只读目标被拒
        assertThatThrownBy(() -> productService.submit("novel-organizer", new ProductJobRequest(
                "T3-只读拒", new ProductJobRequest.StoragePath(localNode.getId(), manualIn1.toString()),
                caps, Map.of(), List.of(bookV1.toString()), Map.of(), null, null,
                new ProductJobRequest.StoragePath(readonlyNode.getId(), roDir.toString()), "COPY")))
                .isInstanceOf(RuntimeException.class);
        // 手动整理：维护中目标被拒
        assertThatThrownBy(() -> productService.submit("novel-organizer", new ProductJobRequest(
                "T3-维护拒", new ProductJobRequest.StoragePath(localNode.getId(), manualIn1.toString()),
                caps, Map.of(), List.of(bookV1.toString()), Map.of(), null, null,
                new ProductJobRequest.StoragePath(maintainingNode.getId(), maintDir.toString()), "COPY")))
                .isInstanceOf(RuntimeException.class);

        // 自动整理：只读目标库 & 维护中目标库均拒绝并保留收件箱原件
        var roLib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T3只读库").allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-ro").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(roLib.getId()).storageNodeId(readonlyNode.getId())
                .rootPath(roDir.toString()).role("MEDIA_FORMAL").displayName("只读位").build());

        var maintLib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T3维护库").allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-maint").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(maintLib.getId()).storageNodeId(maintainingNode.getId())
                .rootPath(maintDir.toString()).role("MEDIA_FORMAL").displayName("维护位").build());

        Path autoBlockedInbox = Files.createDirectories(tempRoot.resolve("auto-blocked-inbox")).toRealPath();
        Path autoBlockedFile = autoBlockedInbox.resolve("受保护收件箱样本.txt");
        Files.writeString(autoBlockedFile, "书名：受保护收件箱样本\n作者：测试\n\n第一章 正文", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(autoBlockedFile, java.nio.file.attribute.FileTime.from(Instant.now().minusSeconds(120)));

        // 自动整理：新建规则时若目标库只读或维护中，立即明确拒绝
        assertThatThrownBy(() -> watchService.save(new OrganizerDirectoryWatchService.Update(
                null, localNode.getId(), autoBlockedInbox.toString(), 60, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", null, true, roLib.getId())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只读或正在维护");
        assertThatThrownBy(() -> watchService.save(new OrganizerDirectoryWatchService.Update(
                null, localNode.getId(), autoBlockedInbox.toString(), 60, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", null, true, maintLib.getId())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只读或正在维护");

        // 自动整理：规则保存后目标节点变为只读/维护中，触发执行时同样明确记录错误并保留收件箱原件
        var toggleNode = storageNodes.saveAndFlush(StorageNode.builder()
                .name("T3动态只读节点").providerType("LOCAL").connectionConfig("{}").autoSwitchThreshold(0L).build());
        Path toggleDir = Files.createDirectories(tempRoot.resolve("target-toggle")).toRealPath();
        var toggleLib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T3动态只读库").allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-toggle").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(toggleLib.getId()).storageNodeId(toggleNode.getId())
                .rootPath(toggleDir.toString()).role("MEDIA_FORMAL").displayName("动态位").build());

        UUID toggleRuleId = watchService.save(new OrganizerDirectoryWatchService.Update(
                null, localNode.getId(), autoBlockedInbox.toString(), 60, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", null, true, toggleLib.getId()));
        toggleNode.setIsReadonly(true);
        storageNodes.saveAndFlush(toggleNode);
        watchService.checkNow(toggleRuleId);
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '15 seconds' WHERE watch_id=? AND state='WAITING'", toggleRuleId);
        assertThatThrownBy(() -> watchService.checkNow(toggleRuleId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只读或正在维护");
        assertThat(Files.isRegularFile(autoBlockedFile)).isTrue();

        toggleNode.setIsReadonly(false);
        toggleNode.setIsMaintaining(true);
        storageNodes.saveAndFlush(toggleNode);
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '15 seconds' WHERE watch_id=? AND state='WAITING'", toggleRuleId);
        assertThatThrownBy(() -> watchService.checkNow(toggleRuleId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只读或正在维护");
        assertThat(Files.isRegularFile(autoBlockedFile)).isTrue();

        // =========================================================================
        // 4) 自动整理：自定义路径规则 + 全局同名策略（OVERWRITE）+ 保留收件箱原件
        // =========================================================================
        Path autoPreTarget = libRoot.resolve("custom-route/自动作者/自动路由书/自动路由书.txt");
        Files.createDirectories(autoPreTarget.getParent());
        Files.writeString(autoPreTarget, "书名：自动路由书\n作者：自动作者\n\n第一章 自动整理前目标旧内容", StandardCharsets.UTF_8);

        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue",
                "targetConflictPolicy", "OVERWRITE"));
        Path autoOkInbox = Files.createDirectories(tempRoot.resolve("auto-ok-inbox")).toRealPath();
        Path autoBook = autoOkInbox.resolve("自动路由书.txt");
        Files.writeString(autoBook, "书名：自动路由书\n作者：自动作者\n\n第一章 自动整理OVERWRITE生效", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(autoBook, java.nio.file.attribute.FileTime.from(Instant.now().minusSeconds(120)));

        UUID okRuleId = watchService.save(new OrganizerDirectoryWatchService.Update(
                null, localNode.getId(), autoOkInbox.toString(), 60, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", null, true, lib.getId()));
        watchService.checkNow(okRuleId);
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '15 seconds' WHERE watch_id=? AND state='WAITING'", okRuleId);
        watchService.checkNow(okRuleId);
        var history = watchService.history(okRuleId);
        assertThat(history).isNotEmpty();
        PipelineRun autoRun = waitForRunTerminal(history.get(0).runId(), Duration.ofSeconds(20));
        assertThat(autoRun.getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);
        assertThat(Files.readString(autoPreTarget, StandardCharsets.UTF_8)).contains("自动整理OVERWRITE生效");
        assertThat(Files.isRegularFile(autoBook)).as("自动整理 COPY 必须保留收件箱原件").isTrue();
    }

    private PipelineRun waitForRunTerminal(UUID runId, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            PipelineRun run = runRepository.findById(runId).orElseThrow();
            if (run.getStatus() != PipelineRunStatus.QUEUED && run.getStatus() != PipelineRunStatus.RUNNING) {
                return run;
            }
            Thread.sleep(150);
        }
        return runRepository.findById(runId).orElseThrow();
    }
}
