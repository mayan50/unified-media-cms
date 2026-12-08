package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.controller.ReaderProgressController;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 工作线 3 / 4 / 6 隔离 Spring/PostgreSQL 交叉验收：
 * <ul>
 *   <li>工作线 3（E02）：同名不同作者样本在逐本预演中的路径与冲突提示；</li>
 *   <li>工作线 3（E01）：自动规则显式目标库失效（被删或无可用正式目录）时的清晰报错且保留收件箱原件；</li>
 *   <li>工作线 4（C04）：两设备共用服务端续读、明确选文件优先、文件指纹变更后旧进度自动失效。</li>
 * </ul>
 */
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = Tracks346CrossVerificationIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Tracks346CrossVerificationIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "tracks346_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path tempRoot;

    static {
        try {
            tempRoot = Files.createTempDirectory("cms-t346-it-").toRealPath();
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(Tracks346CrossVerificationIntegrationTest::drop));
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
        r.add("cms.storage.local.min-free-space-bytes", () -> "0");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
    }

    @Autowired BookArchivePreviewService archivePreview;
    @Autowired OrganizerDirectoryWatchService watchService;
    @Autowired OrganizerBatchSubmissionService batchSubmission;
    @Autowired ReaderProgressController readerProgress;
    @Autowired ProductService productService;
    @Autowired PipelineJobService jobService;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirs;
    @Autowired AssetRepository assets;
    @Autowired AssetFileRepository assetFiles;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;
    @Autowired ObjectMapper json;

    @Test
    void e02SameTitleDifferentAuthorAndE01InvalidLibraryFeedbackAndC04CrossDeviceResume() throws Exception {
        var localNode = storageNodes.findAll().stream()
                .filter(n -> "LOCAL".equalsIgnoreCase(n.getProviderType()))
                .findFirst()
                .orElseGet(() -> storageNodes.saveAndFlush(StorageNode.builder()
                        .name("T346本地").providerType("LOCAL").connectionConfig("{}").build()));
        localNode.setAutoSwitchThreshold(0L);
        storageNodes.saveAndFlush(localNode);

        Path libRoot = Files.createDirectories(tempRoot.resolve("lib-t346")).toRealPath();
        var lib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("T346验证库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-t346").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(localNode.getId())
                .rootPath(libRoot.toString()).role("MEDIA_FORMAL").displayName("正式位").build());

        // 1) 工作线 3（E02）：同名不同作者样本在逐本预演中可识别差异、不会静默覆盖
        Path srcDir = Files.createDirectories(tempRoot.resolve("same-title-diff-author")).toRealPath();
        Files.writeString(srcDir.resolve("《雪中悍刀行》- 烽火戏诸侯.txt"), "书名：雪中悍刀行\n作者：烽火戏诸侯\n第一章");
        Files.writeString(srcDir.resolve("《雪中悍刀行》- 同名异作.txt"), "书名：雪中悍刀行\n作者：同名异作\n第一章");
        var preview = archivePreview.previewBatch(new BookArchivePreviewService.BatchPreviewRequest(
                localNode.getId(), localNode.getId(), libRoot.toString(),
                srcDir.toString(), List.of("《雪中悍刀行》- 烽火戏诸侯.txt", "《雪中悍刀行》- 同名异作.txt")));
        assertThat(preview.unavailableReason()).isNull();
        assertThat(preview.files()).hasSize(2);
        assertThat(preview.files().get(0).relativePath()).isNotEqualTo(preview.files().get(1).relativePath());
        assertThat(preview.files()).allMatch(f -> !f.sameBatchConflict());

        // 2) 工作线 3（E01）：自动规则显式指定的目标库被删除后，执行报错明确且收件箱原件完好保留
        Path inboxDir = Files.createDirectories(tempRoot.resolve("inbox-e01-deleted-lib")).toRealPath();
        Path inboxFile = Files.writeString(inboxDir.resolve("收件箱样本.txt"), "书名：收件箱样本\n作者：甲\n第一章 正文");
        var ephemeralLib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("临时库-" + UUID.randomUUID().toString().substring(0, 6))
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(tempRoot.resolve("meta-ephemeral").toString()).build());
        libraryDirs.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(ephemeralLib.getId()).storageNodeId(localNode.getId())
                .rootPath(Files.createDirectories(tempRoot.resolve("lib-ephemeral")).toRealPath().toString())
                .role("MEDIA_FORMAL").displayName("临时正式位").build());

        var watch = watchService.save(new OrganizerDirectoryWatchService.Update(
                null, localNode.getId(), inboxDir.toString(), 60, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, null, null, null, true, ephemeralLib.getId()));
        // 删除目标库的正式目录，模拟目标库失效后立即执行
        libraryDirs.deleteAll(libraryDirs.findByLibraryId(ephemeralLib.getId()));
        libraryDirs.flush();
        assertThatThrownBy(() -> new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(st -> batchSubmission.submit(watch, localNode, inboxDir.toString(),
                        List.of(com.unifiedmedia.cms.pipeline.core.VfsFile.builder()
                                .storageNodeId(localNode.getId()).providerType("LOCAL")
                                .remotePath(inboxFile.toString()).fileName("收件箱样本.txt")
                                .format(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT).size(inboxFile.toFile().length()).build()),
                        RunTriggerType.INTERVAL)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("正式");
        assertThat(Files.exists(inboxFile)).as("目标库失效时必须保留收件箱原件").isTrue();
        watchService.remove(watch);

        // 3) 工作线 4（C04）：两设备共用服务端续读、明确选文件优先、文件指纹变化后旧位置自动失效
        var caps = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));
        Path bookIn = Files.writeString(tempRoot.resolve("跨设备续读样本.txt"),
                "书名：跨设备续读样本\n作者：作者丙\n第一章\n这是一段用于验证跨设备服务端续读的正文内容。");
        var sub = productService.submit("novel-organizer", new ProductJobRequest(
                "C04-跨设备样本", new ProductJobRequest.StoragePath(localNode.getId(), bookIn.toString()),
                caps, Map.of(), null, Map.of(), null, null,
                new ProductJobRequest.StoragePath(localNode.getId(), libRoot.toString()), "COPY"));
        jobService.executeRun(sub.runId());

        var book = assets.findAll().stream()
                .filter(a -> "跨设备续读样本".equals(a.getTitle()) || a.getSelectedContentVersionId() != null)
                .findFirst().orElseThrow();
        var file1 = assetFiles.findByAssetId(book.getId()).stream()
                .filter(f -> "ORIGINAL_SOURCE".equals(f.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        var file2 = assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(book.getId()).storageNodeId(localNode.getId()).remotePath(file1.getRemotePath() + ".v2")
                .fileName("跨设备续读样本-另一版.txt").fileSize(128L).mimeType("text/plain")
                .mediaCategory("BOOK").mediaFormat("TXT").contentHash("b".repeat(64))
                .publicationState("VALID").resourceState("AVAILABLE").build());

        // 设备 A 保存 file1 进度
        var locA = json.readTree("""
                {"version":1,"renditionFingerprint":"%s","position":{"kind":"txt-offset","offset":42},"fraction":0.42,"updatedAt":"2026-12-01T10:00:00Z"}
                """.formatted(file1.getContentHash()));
        assertThat(readerProgress.save(file1.getId(), book.getId(), file1.getContentVersionId(), locA).getStatusCode().is2xxSuccessful()).isTrue();

        // 设备 B 读回同一进度，且最近阅读列表命中 file1
        var loadedB = readerProgress.get(file1.getId(), book.getId(), file1.getContentVersionId());
        assertThat(loadedB.getStatusCode().value()).isEqualTo(200);
        assertThat(loadedB.getBody().path("position").path("offset").asInt()).isEqualTo(42);
        assertThat(readerProgress.recent(null, book.getId(), null)).hasSize(1);
        assertThat(readerProgress.recent(null, book.getId(), null).get(0).fileId()).isEqualTo(file1.getId());

        // 明确指定 file2 阅读时不会误拿 file1 的进度（204 No Content）
        assertThat(readerProgress.get(file2.getId(), book.getId(), file2.getContentVersionId()).getStatusCode().value()).isEqualTo(204);

        // file1 指纹发生变化（文件被替换）后，旧进度自动失效（204 且从最近阅读消失）
        file1.setContentHash("c".repeat(64));
        assetFiles.saveAndFlush(file1);
        assertThat(readerProgress.get(file1.getId(), book.getId(), file1.getContentVersionId()).getStatusCode().value()).isEqualTo(204);
        assertThat(readerProgress.recent(null, book.getId(), null)).isEmpty();
    }
}
