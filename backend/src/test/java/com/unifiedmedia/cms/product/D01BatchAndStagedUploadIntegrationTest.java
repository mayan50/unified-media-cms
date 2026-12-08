package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.TagRepository;
import com.unifiedmedia.cms.service.AssetBatchOperationsService;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = D01BatchAndStagedUploadIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class D01BatchAndStagedUploadIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "d01_batch_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path tempRoot;

    static {
        try {
            tempRoot = Files.createTempDirectory("cms-d01-it-").toRealPath();
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(D01BatchAndStagedUploadIntegrationTest::drop));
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
        // 统一 HTTP 与暂存服务的单文件/整批上限，便于真实 multipart 边界测试
        r.add("spring.servlet.multipart.max-file-size", () -> "64KB");
        r.add("spring.servlet.multipart.max-request-size", () -> "100KB");
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
    }

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired AssetBatchOperationsService batchOps;
    @Autowired OrganizerStagedUploadService stagedUpload;
    @Autowired BookArchivePreviewService archivePreview;
    @Autowired ProductService productService;
    @Autowired PipelineJobService jobService;
    @Autowired PipelineRunRepository runRepository;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirs;
    @Autowired AssetRepository assets;
    @Autowired AssetFileRepository assetFiles;
    @Autowired TagRepository tags;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int serverPort;

    private int uploadOverHttp(MockMultipartFile... files) throws Exception {
        String boundary = "d01-" + UUID.randomUUID();
        var body = new ByteArrayOutputStream();
        for (var file : files) {
            String header = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\""
                    + file.getOriginalFilename() + "\"\r\nContent-Type: " + file.getContentType() + "\r\n\r\n";
            body.writeBytes(header.getBytes(StandardCharsets.UTF_8));
            body.writeBytes(file.getBytes());
            body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serverPort + "/api/products/novel-organizer/staged-upload"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void multipartLimitsStagedLifecycleAndBatchConvertToReadableDownloadableEpub() throws Exception {
        var localNode = storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType()))
                .findFirst()
                .orElseGet(() -> storageNodes.saveAndFlush(StorageNode.builder()
                        .name("D01本地").providerType("LOCAL").connectionConfig("{}").build()));
        localNode.setAutoSwitchThreshold(0L);
        storageNodes.saveAndFlush(localNode);

        Path libRoot = Files.createDirectories(tempRoot.resolve("lib-d01")).toRealPath();
        var lib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("D01验证库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-d01").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNode.getId())
                .rootPath(libRoot.toString()).role("MEDIA_FORMAL").displayName("正式位").build());

        // 1) 真实 HTTP multipart：非法扩展名 400、单文件超限 413、整批超限 413
        var badFile = new MockMultipartFile("files", "virus.exe", "application/octet-stream",
                "x".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/products/novel-organizer/staged-upload").file(badFile))
                .andExpect(status().isBadRequest());

        byte[] singleOver = new byte[70 * 1024]; // 70KB > 64KB 单文件上限
        var overSingleFile = new MockMultipartFile("files", "oversize.txt", "text/plain", singleOver);
        mockMvc.perform(multipart("/api/products/novel-organizer/staged-upload").file(overSingleFile))
                .andExpect(status().isPayloadTooLarge());

        byte[] halfOver = new byte[55 * 1024]; // 单文件 55KB <= 64KB，两件 110KB > 100KB 整批上限
        var batchFile1 = new MockMultipartFile("files", "batch1.txt", "text/plain", halfOver);
        var batchFile2 = new MockMultipartFile("files", "batch2.txt", "text/plain", halfOver);
        mockMvc.perform(multipart("/api/products/novel-organizer/staged-upload").file(batchFile1).file(batchFile2))
                .andExpect(status().isPayloadTooLarge());
        assertThat(uploadOverHttp(overSingleFile)).isEqualTo(413);
        assertThat(uploadOverHttp(batchFile1, batchFile2)).isEqualTo(413);

        // 2) 并行批次隔离 + 上传后放弃（显式放弃 & TTL 到期清理）
        var abandoned1 = new MockMultipartFile("files", "放弃样本1.txt", "text/plain",
                "第一章 放弃测试".getBytes(StandardCharsets.UTF_8));
        String ab1Json = mockMvc.perform(multipart("/api/products/novel-organizer/staged-upload").file(abandoned1))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Path ab1Dir = Path.of(objectMapper.readTree(ab1Json).get("directoryPath").asText());
        assertThat(Files.isDirectory(ab1Dir)).isTrue();

        var abandoned2 = new MockMultipartFile("files", "放弃样本2.txt", "text/plain",
                "第一章 过期清理".getBytes(StandardCharsets.UTF_8));
        String ab2Json = mockMvc.perform(multipart("/api/products/novel-organizer/staged-upload").file(abandoned2))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Path ab2Dir = Path.of(objectMapper.readTree(ab2Json).get("directoryPath").asText());
        assertThat(ab1Dir).isNotEqualTo(ab2Dir);

        // 显式放弃批次 1 不影响批次 2
        mockMvc.perform(delete("/api/products/novel-organizer/staged-upload").param("directoryPath", ab1Dir.toString()))
                .andExpect(status().isOk());
        assertThat(Files.exists(ab1Dir)).isFalse();
        assertThat(Files.isDirectory(ab2Dir)).isTrue();

        // 批次 2 超过未引用 TTL 后自动清理
        var abandonedReport = stagedUpload.cleanupStagedUploads(Instant.now().plus(Duration.ofHours(3)));
        assertThat(abandonedReport.deletedAbandoned()).isGreaterThanOrEqualTo(1);
        assertThat(Files.exists(ab2Dir)).isFalse();

        // 3) 并行两批真实上传：批次 A 成功 COPY 自动清理暂存；批次 B 失败待续跑必须保留暂存直到续跑完成
        var dropA = new MockMultipartFile("files", "拖入样本书A.txt", "text/plain",
                "书名：拖入样本书A\n作者：测试作者甲\n\n第一章 开端\n这是批次A的正文内容，用于验证成功COPY后暂存自动清理与批量转EPUB。\n\n第二章 延续\n第二章正文内容。".getBytes(StandardCharsets.UTF_8));
        var dropB = new MockMultipartFile("files", "拖入样本书B.txt", "text/plain",
                "书名：拖入样本书B\n作者：测试作者乙\n\n第一章 待续跑\n这是批次B的正文内容，用于验证失败续跑期间保留暂存。".getBytes(StandardCharsets.UTF_8));

        JsonNode stagedA = objectMapper.readTree(mockMvc.perform(
                        multipart("/api/products/novel-organizer/staged-upload").file(dropA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode stagedB = objectMapper.readTree(mockMvc.perform(
                        multipart("/api/products/novel-organizer/staged-upload").file(dropB))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        Path dirA = Path.of(stagedA.get("directoryPath").asText());
        Path dirB = Path.of(stagedB.get("directoryPath").asText());
        String fileA = stagedA.get("files").get(0).get("path").asText();
        String fileNameA = stagedA.get("files").get(0).get("fileName").asText();
        String fileB = stagedB.get("files").get(0).get("path").asText();
        assertThat(dirA).isNotEqualTo(dirB);

        // 逐本预演批次 A
        var preview = archivePreview.previewBatch(new BookArchivePreviewService.BatchPreviewRequest(
                localNode.getId(), localNode.getId(), libRoot.toString(), dirA.toString(), List.of(fileNameA)));
        assertThat(preview.unavailableReason()).isNull();
        assertThat(preview.files()).hasSize(1);
        assertThat(preview.files().get(0).relativePath()).contains("拖入样本书A");

        var caps = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));

        // 提交并执行批次 A（COPY）→ 完成后 RunExecutionReleasedEvent 自动清理 dirA，但绝不影响 dirB
        var subA = productService.submit("novel-organizer", new ProductJobRequest(
                "D01-批次A-COPY", new ProductJobRequest.StoragePath(localNode.getId(), dirA.toString()),
                caps, Map.of(), List.of(fileA), Map.of(), null, null,
                new ProductJobRequest.StoragePath(localNode.getId(), libRoot.toString()), "COPY"));
        jobService.executeRun(subA.runId());
        assertThat(Files.exists(dirA)).isFalse();
        assertThat(Files.isDirectory(dirB)).isTrue();

        // 提交批次 B，模拟运行失败/任务 FAILED 待续跑 → 清理器必须保留 dirB；恢复完成后再自动清理
        var subB = productService.submit("novel-organizer", new ProductJobRequest(
                "D01-批次B-失败续跑", new ProductJobRequest.StoragePath(localNode.getId(), dirB.toString()),
                caps, Map.of(), List.of(fileB), Map.of(), null, null,
                new ProductJobRequest.StoragePath(localNode.getId(), libRoot.toString()), "COPY"));
        // 显式放弃已被运行引用的批次 B 必须被拒绝
        mockMvc.perform(delete("/api/products/novel-organizer/staged-upload").param("directoryPath", dirB.toString()))
                .andExpect(status().isOk());
        assertThat(Files.isDirectory(dirB)).isTrue();

        // 模拟失败状态（运行 FAILED，尚未完成）时跑超时清理：仍必须保留 dirB 以供续跑
        jdbc.update("UPDATE pipeline_runs SET status = 'FAILED' WHERE id = ?", subB.runId());
        var failedReport = stagedUpload.cleanupStagedUploads(Instant.now().plus(Duration.ofHours(5)));
        assertThat(failedReport.keptActiveOrResumable()).isGreaterThanOrEqualTo(1);
        assertThat(Files.isDirectory(dirB)).isTrue();

        // 恢复为 QUEUED 并执行完成 → 批次 B 成功后自动回收 dirB
        jdbc.update("UPDATE pipeline_runs SET status = 'QUEUED' WHERE id = ?", subB.runId());
        jobService.executeRun(subB.runId());
        assertThat(Files.exists(dirB)).isFalse();

        var organizedBook = assets.findAll().stream()
                .filter(a -> "BOOK".equals(a.getMediaType())
                        && a.getTitle() != null && a.getTitle().contains("拖入样本书A")
                        && a.getSelectedContentVersionId() != null)
                .findFirst().orElseThrow();

        // 4) 批量打标签：部分成功 + 移除
        var existingTag = tags.saveAndFlush(Tag.builder().name("已有精选-" + UUID.randomUUID().toString().substring(0, 5)).build());
        String missingId = UUID.randomUUID().toString();
        var tagResp = batchOps.batchUpdateTags(new AssetBatchOperationsService.BatchTagRequest(
                List.of(organizedBook.getId().toString(), missingId),
                List.of(existingTag.getId().toString()),
                List.of("新建批量标签"),
                List.of()));
        assertThat(tagResp.succeededCount()).isEqualTo(1);
        assertThat(tagResp.failedCount()).isEqualTo(1);
        assertThat(tagResp.failed().get(0).runCreated()).isFalse();

        // 5) 批量转 EPUB：真实 HTTP 接口入队 → 区分已创建/未创建运行 → 跑到完成 → 成品可下载且可读
        var emptyBook = assets.saveAndFlush(Asset.builder().title("无正文占位书").mediaType("BOOK").build());
        String convertBody = objectMapper.writeValueAsString(Map.of(
                "ids", List.of(organizedBook.getId().toString(), emptyBook.getId().toString()),
                "format", "EPUB"));
        String convertJson = mockMvc.perform(post("/api/assets/batch-convert")
                        .contentType(MediaType.APPLICATION_JSON).content(convertBody))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode convertNode = objectMapper.readTree(convertJson);
        assertThat(convertNode.get("total").asInt()).isEqualTo(2);
        assertThat(convertNode.get("succeededCount").asInt()).isEqualTo(1);
        assertThat(convertNode.get("failedCount").asInt()).isEqualTo(1);
        assertThat(convertNode.get("runCreatedCount").asInt()).isEqualTo(1);
        assertThat(convertNode.get("failed").get(0).get("runCreated").asBoolean()).isFalse();
        assertThat(convertNode.get("failed").get(0).get("runId").isNull()).isTrue();

        UUID convertRunId = UUID.fromString(convertNode.get("succeeded").get(0).get("runId").asText());
        UUID versionId = UUID.fromString(convertNode.get("succeeded").get(0).get("versionId").asText());

        // 等待异步转换运行完成
        PipelineRun finished = waitForRunTerminal(convertRunId, Duration.ofSeconds(30));
        assertThat(finished.getStatus()).isIn(PipelineRunStatus.SUCCESS, PipelineRunStatus.WARN);

        // 校验正式 EPUB 格式下载接口：200 + 合法 ZIP/EPUB 容器 + 含正文文本
        byte[] epubBytes = mockMvc.perform(get("/api/assets/{assetId}/content-versions/{versionId}/formats/EPUB/download",
                        organizedBook.getId(), versionId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(epubBytes.length).isGreaterThan(200);
        assertThat(epubBytes[0]).isEqualTo((byte) 'P');
        assertThat(epubBytes[1]).isEqualTo((byte) 'K');
        StringBuilder epubText = new StringBuilder();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(epubBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.getName().endsWith(".xhtml") || entry.getName().endsWith(".html") || entry.getName().endsWith(".opf")) {
                    epubText.append(new String(zis.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        assertThat(epubText.toString()).contains("批次A的正文内容");

        // 若已登记 EPUB 文件，直接经正式阅读接口可读；同时也校验原件 TXT 经正式阅读接口可读
        List<AssetFile> bookFiles = assetFiles.findByAssetId(organizedBook.getId());
        assertThat(bookFiles).isNotEmpty();
        AssetFile readable = bookFiles.stream()
                .filter(f -> "EPUB".equalsIgnoreCase(f.getMediaFormat()))
                .findFirst()
                .orElse(bookFiles.get(0));
        byte[] streamBytes = mockMvc.perform(get("/api/assets/{assetId}/reader-source/{fileId}/{fileName}",
                        organizedBook.getId(), readable.getId(), readable.getFileName()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(streamBytes.length).isGreaterThan(50);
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
