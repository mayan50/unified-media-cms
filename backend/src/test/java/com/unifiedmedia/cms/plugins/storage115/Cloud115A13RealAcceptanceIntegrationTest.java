package com.unifiedmedia.cms.plugins.storage115;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.content.BookContentService;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.CollectionQueryService;
import com.unifiedmedia.cms.library.service.LibraryRestoreService;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.LibraryQueryService;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.RecordReprocessingService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A13 真实 115 实网验收与限频对照（显式开关 {@code CMS_115_A13_REAL=1}）。
 *
 * <p>严格隔离边界：
 * <ul>
 *   <li>复制加密凭据到全新临时 PostgreSQL 数据库，绝不触碰主预览库；</li>
 *   <li>仅在用户授权测试目录 {@code /Other/test/umc-a13-<marker>} 内创建与清理本轮测试数据；</li>
 *   <li>装载本轮最新构建的 {@code plugins-dist/storage-115-1.0.1.jar}，不回显任何 Cookie 或密钥。</li>
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "CMS_115_A13_REAL", matches = "1")
class Cloud115A13RealAcceptanceIntegrationTest {

    @TempDir Path root;

    static final UUID NODE_115_ID = UUID.fromString(
            System.getenv().getOrDefault("CMS_115_REAL_NODE", "e788520f-96ea-4f42-89bc-371b19b59e96"));
    static final String AUTH_BASE = System.getenv().getOrDefault("CMS_115_A13_BASE", "/Other/test");

    @Test
    void a13_real115EndToEndAndRateLimitComparison() throws Exception {
        var json = new ObjectMapper();
        Path projectRoot = Path.of(System.getProperty("user.dir")).getParent();
        Path keyFile = projectRoot.resolve("data/local-secrets/cms_local_preview_20261018/master.key");
        assertThat(keyFile).isRegularFile();

        String admin = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
        String user = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
        String password = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
        String prefix = admin.substring(0, admin.lastIndexOf('/') + 1);
        String sourceDb = System.getenv().getOrDefault("CMS_115_SOURCE_DB", "cms_local_preview_20261018");
        String marker = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String folder = AUTH_BASE.replaceAll("/+$", "") + "/umc-a13-" + marker;

        String nodeJson, secretJson;
        try (var src = DriverManager.getConnection(prefix + sourceDb, user, password)) {
            try (var q = src.prepareStatement("SELECT to_jsonb(n)::text FROM storage_nodes n WHERE id=? AND provider_type='CLOUD115'")) {
                q.setObject(1, NODE_115_ID);
                try (var rs = q.executeQuery()) {
                    assertThat(rs.next()).as("主库必须存在 115 节点").isTrue();
                    nodeJson = rs.getString(1);
                }
            }
            var cfgNode = json.readTree(nodeJson).path("connection_config");
            var cfg = json.readTree(cfgNode.isTextual() ? cfgNode.asText() : cfgNode.toString());
            UUID secretId = UUID.fromString(cfg.path("cookie").path("$secretRef").asText().substring("managed:".length()));
            try (var q = src.prepareStatement("SELECT to_jsonb(s)::text FROM managed_secrets s WHERE id=?")) {
                q.setObject(1, secretId);
                try (var rs = q.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    secretJson = rs.getString(1);
                }
            }
        }

        // 装载真实插件。耗时模式使用本次构建，方便和上一次的相同限频策略比较。
        boolean deletionOnly = "1".equals(System.getenv("CMS_115_A13_DELETE_ONLY"));
        boolean timingOnly = "1".equals(System.getenv("CMS_115_A13_TIMING_ONLY"));
        String mixedInput = timingOnly ? System.getenv("CMS_115_A13_MIXED_DIR") : null;
        String uploadProbe = timingOnly ? System.getenv("CMS_115_A13_UPLOAD_PROBE") : null;
        Path pluginsDir = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
        if (!timingOnly) {
            Path dist115 = projectRoot.resolve("plugins-dist/storage-115-1.0.1.jar");
            assertThat(dist115).isRegularFile();
            Files.deleteIfExists(pluginsDir.resolve("storage-115.jar"));
            Files.copy(dist115, pluginsDir.resolve("storage-115-1.0.1.jar"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        // ── 1) 限频模式对比：并行 3 本小 TXT 上传+核验（fixed 2s vs sliding 5次/10s 最多2在途）+ 同目录双文件写入 ──
        if (!deletionOnly && !timingOnly && !"1".equals(System.getenv("CMS_115_A13_SKIP_BENCH"))) {
            var fixedBench = runUploadBenchmark("fixed", prefix, admin, user, password, keyFile, pluginsDir, nodeJson, secretJson, folder + "/bench-fixed", marker);
            var slidingBench = runUploadBenchmark("sliding", prefix, admin, user, password, keyFile, pluginsDir, nodeJson, secretJson, folder + "/bench-sliding", marker);
            System.out.printf("A13_RATE_LIMIT_PARALLEL_COMPARE: fixed_2s(total=%dms,uploadSum=%dms,verifySum=%dms,sameDir=%dms) vs sliding_5per10s_2inflight(total=%dms,uploadSum=%dms,verifySum=%dms,sameDir=%dms) (delta=%+dms)%n",
                    fixedBench.totalMs(), fixedBench.uploadSumMs(), fixedBench.verifySumMs(), fixedBench.sameDirMs(),
                    slidingBench.totalMs(), slidingBench.uploadSumMs(), slidingBench.verifySumMs(), slidingBench.sameDirMs(),
                    slidingBench.totalMs() - fixedBench.totalMs());
        }

        // ── 2) 完整整理闭环：COPY / MOVE / SKIP / OVERWRITE / 归档纠错 / 二次重扫去重 / 书库搜索与打开阅读 ──
        String db = "cloud115_a13_" + marker;
        try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
            s.execute("CREATE DATABASE " + db);
        }
        String timingMode = timingOnly && "sliding".equals(System.getenv("CMS_115_A13_TIMING_MODE")) ? "sliding" : "fixed";
        System.setProperty("cms.storage115.rateLimitMode", timingMode);
        try (var ctx = new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                "--spring.datasource.url=" + prefix + db, "--spring.datasource.username=" + user, "--spring.datasource.password=" + password,
                "--server.address=127.0.0.1", "--server.port=0", "--spring.config.import=", "--cms.plugin.dir=" + pluginsDir,
                "--cms.security.secrets.master-key=", "--cms.security.secrets.key-file=" + keyFile,
                "--cms.content.root=" + root.resolve("content"), "--cms.resources.temporary-root=" + root.resolve("resources"),
                "--cms.metadata-cache.redis-host=", "--cms.organizer.automation-enabled=false",
                "--logging.level.com.unifiedmedia.cms.product.BookTaskExecution=" + (timingOnly ? "DEBUG" : "INFO"),
                "--logging.level.com.unifiedmedia.cms.plugins.storage115.AccountRequests=" + (timingOnly ? "DEBUG" : "INFO"),
                "--logging.level.com.unifiedmedia.cms.plugins.storage115.Cloud115Upload=" + (timingOnly ? "DEBUG" : "INFO"),
                "--cms.maintenance.enabled=false", "--cms.conversions.refresh.enabled=false", "--cms.covers.refresh.enabled=false")) {

            var jdbc = ctx.getBean(JdbcTemplate.class);
            jdbc.update("INSERT INTO managed_secrets SELECT * FROM json_populate_record(NULL::managed_secrets,?::json)", secretJson);
            jdbc.update("INSERT INTO storage_nodes SELECT * FROM json_populate_record(NULL::storage_nodes,jsonb_set(?::jsonb,'{is_readonly}','false'::jsonb)::json)", nodeJson);

            var nodes = ctx.getBean(StorageNodeRepository.class);
            var localNode = nodes.saveAndFlush(StorageNode.builder().name("A13本地").providerType("LOCAL").connectionConfig("{}").build());
            var cloudNode = nodes.findById(NODE_115_ID).orElseThrow();
            var adapter = ctx.getBean(StorageAdapterRegistry.class).getAdapter("CLOUD115");

            var productService = ctx.getBean(ProductService.class);
            var jobService = ctx.getBean(PipelineJobService.class);
            var tasks = ctx.getBean(PipelineTaskRepository.class);
            var files = ctx.getBean(AssetFileRepository.class);
            var contentService = ctx.getBean(BookContentService.class);
            var libraryQueries = ctx.getBean(LibraryQueryService.class);
            var collectionQuery = ctx.getBean(CollectionQueryService.class);
            var libraryRestore = ctx.getBean(LibraryRestoreService.class);
            var recordReprocessing = ctx.getBean(RecordReprocessingService.class);
            var runs = ctx.getBean(PipelineRunRepository.class);

            var libs = ctx.getBean(MediaLibraryRepository.class);
            var libDirs = ctx.getBean(MediaLibraryDirectoryRepository.class);
            // 先在 115 上创建测试库根目录并取回规范数字路径
            Path seed = Files.writeString(root.resolve("seed.txt"), "seed");
            String seedLoc = adapter.publishFromSandbox(cloudNode, seed, folder + "/lib/.seed.txt");
            String cloudLibRoot = seedLoc.substring(0, seedLoc.lastIndexOf('/'));
            adapter.delete(cloudNode, seedLoc);

            var cloudLib = libs.saveAndFlush(MediaLibrary.builder().name("A13实测115库-" + marker)
                    .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                    .localMetadataRoot(root.resolve("meta-a13").toString()).build());
            libDirs.saveAndFlush(MediaLibraryDirectory.builder().libraryId(cloudLib.getId())
                    .storageNodeId(NODE_115_ID).rootPath(cloudLibRoot).role("MEDIA_FORMAL").displayName("115实测正式位").build());

            var caps = mixedInput == null
                    ? Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false)
                    : Map.<String, Object>of("analysis.ai", false, "identityAi", false, "internetSupplement", false,
                            "metadata.jjwxc", true, "metadata.douban", true, "metadata.qidian-scraper.qidian", true,
                            "metadata.fanqie-scraper.fanqie", true, "extension.text-cover.generate", true);
            productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue", "targetConflictPolicy", "SKIP"));
            var outTarget = new ProductJobRequest.StoragePath(NODE_115_ID, cloudLibRoot);

            try {
                if (uploadProbe != null) {
                    Path input = Path.of(uploadProbe);
                    assertThat(Files.isRegularFile(input, java.nio.file.LinkOption.NOFOLLOW_LINKS)).isTrue();
                    long bytes = Files.size(input);
                    assertThat(bytes).isBetween(1L, 128L * 1024 * 1024);
                    long started = System.nanoTime();
                    var published = new java.util.concurrent.atomic.AtomicReference<String>();
                    String location = adapter.publishWithAttemptToken(cloudNode, input, cloudLibRoot + "/upload-probe.bin",
                            UUID.randomUUID().toString(), published::set);
                    assertThat(published.get()).isEqualTo(location);
                    assertThat(adapter.verifyContent(cloudNode, location, input)).contains(true);
                    System.out.printf("A13_REAL_115_UPLOAD_PROBE_PASS bytes=%d elapsedMs=%d%n", bytes,
                            (System.nanoTime() - started) / 1_000_000);
                    return;
                }
                if (timingOnly) {
                    int port = ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) ctx)
                            .getWebServer().getPort();
                    measureArchiveBatch(localNode, outTarget, caps, productService, jobService, tasks, marker, timingMode, mixedInput, port);
                    return;
                }
                // 2.1 COPY
                String titleCopy = "A13复制样本" + marker;
                Path copyIn = Files.writeString(root.resolve(titleCopy + ".txt"),
                        "书名：" + titleCopy + "\n作者：实测甲\n第一章 起步\n这是真实115复制归档正文。");
                long tCopy = System.currentTimeMillis();
                var copySub = productService.submit("novel-organizer", new ProductJobRequest(
                        "A13-COPY-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), copyIn.toString()),
                        caps, Map.of(), null, Map.of(), null, null, outTarget, "COPY"));
                jobService.executeRun(copySub.runId());
                long copyMs = System.currentTimeMillis() - tCopy;
                var copyTask = tasks.findByRunIdOrderByCreatedAtAsc(copySub.runId()).get(0);
                assertThat(copyTask.getStatus()).withFailMessage("%s", copyTask.getErrorMessage()).isIn("SUCCESS", "WARN");
                assertThat(Files.exists(copyIn)).as("COPY 必须保留本地来源").isTrue();
                var copyArchive = files.findByAssetId(copyTask.getAssetId()).stream()
                        .filter(f -> "ORIGINAL_SOURCE".equals(f.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
                assertThat(copyArchive.getRemotePath()).startsWith(cloudLibRoot + "/");
                // 从本地书库搜索并打开阅读成品
                var searchCopy = libraryQueries.search(new LibraryQueryService.Query(titleCopy, List.of(), List.of(), null, "BOOK", null, null, "title", "asc", 0, 10, null, cloudLib.getId()));
                assertThat(searchCopy.items()).hasSize(1);
                assertThat(searchCopy.items().get(0).getReadableFile()).isNotNull();
                assertThat(contentService.load(copyTask.getAssetId(), copyTask.getContentVersionId()).document().content())
                        .contains("这是真实115复制归档正文");
                if (deletionOnly) {
                    verifyFormalDeletion(ctx, adapter, cloudNode, cloudLib.getId(), copyTask.getAssetId(),
                            copyArchive, copyIn, List.of(new LibraryRestoreService.MediaAnchor(cloudNode.getName(), cloudLibRoot)),
                            List.of());
                    return;
                }


                // 2.2 MOVE
                String titleMove = "A13移动样本" + marker;
                Path moveIn = Files.writeString(root.resolve(titleMove + ".txt"),
                        "书名：" + titleMove + "\n作者：实测乙\n第一章 移动\n这是真实115移动归档正文。");
                long tMove = System.currentTimeMillis();
                var moveSub = productService.submit("novel-organizer", new ProductJobRequest(
                        "A13-MOVE-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), moveIn.toString()),
                        caps, Map.of(), null, Map.of(), null, null, outTarget, "MOVE"));
                jobService.executeRun(moveSub.runId());
                long moveMs = System.currentTimeMillis() - tMove;
                var moveTask = tasks.findByRunIdOrderByCreatedAtAsc(moveSub.runId()).get(0);
                assertThat(moveTask.getStatus()).withFailMessage("%s", moveTask.getErrorMessage()).isIn("SUCCESS", "WARN");
                assertThat(Files.exists(moveIn)).as("MOVE 核验后应清理本地来源").isFalse();

                // 2.3 SKIP（115 目标位已有未登记同名不同内容文件）
                String titleConflict = "A13冲突样本" + marker;
                Path existingOn115 = Files.writeString(root.resolve("preexisting-" + marker + ".txt"),
                        "预置在115目标位的旧文件内容-" + marker);
                adapter.publishFromSandbox(cloudNode, existingOn115,
                        cloudLibRoot + "/" + titleConflict + "/" + titleConflict + ".txt");
                Path conflictIn = Files.writeString(root.resolve(titleConflict + ".txt"),
                        "书名：" + titleConflict + "\n作者：实测丁\n第一章 冲突\n同名不同内容应先SKIP再OVERWRITE。");
                var skipSub = productService.submit("novel-organizer", new ProductJobRequest(
                        "A13-SKIP-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), conflictIn.toString()),
                        Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false, "targetConflictPolicy", "SKIP"),
                        Map.of(), null, Map.of(), null, null, outTarget, "COPY"));
                jobService.executeRun(skipSub.runId());
                var skipTask = tasks.findByRunIdOrderByCreatedAtAsc(skipSub.runId()).get(0);
                var skipStages = (Map<?, ?>) skipTask.getOrganizationOutcome().get("archiveStages");
                assertThat(((Map<?, ?>) skipStages.get("originalTransfer")).get("status")).isEqualTo("SKIPPED");

                // 2.4 OVERWRITE（同名安全覆盖 115 已有未登记文件）
                var ovSub = productService.submit("novel-organizer", new ProductJobRequest(
                        "A13-OVERWRITE-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), conflictIn.toString()),
                        Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false, "targetConflictPolicy", "OVERWRITE"),
                        Map.of(), null, Map.of(), null, null, outTarget, "COPY"));
                jobService.executeRun(ovSub.runId());
                var ovTask = tasks.findByRunIdOrderByCreatedAtAsc(ovSub.runId()).get(0);
                assertThat(ovTask.getStatus()).withFailMessage("%s", ovTask.getErrorMessage()).isIn("SUCCESS", "WARN");
                assertThat(contentService.load(ovTask.getAssetId(), ovTask.getContentVersionId()).document().content())
                        .contains("同名不同内容应先SKIP再OVERWRITE");

                // 2.5 归档纠错（在 115 上纠正书名并清理旧归档）
                String correctedTitle = "A13纠错正名" + marker;
                long tCorr = System.currentTimeMillis();
                var corrSub = recordReprocessing.start("task", ovTask.getId(),
                        new RecordReprocessingService.Request(outTarget, false, true,
                                Map.of("title", correctedTitle, "author", "实测丙")));
                jobService.executeRun(corrSub.runId());
                long corrMs = System.currentTimeMillis() - tCorr;
                var corrTask = tasks.findByRunIdOrderByCreatedAtAsc(corrSub.runId()).get(0);
                assertThat(corrTask.getStatus()).withFailMessage("%s", corrTask.getErrorMessage()).isIn("SUCCESS", "WARN");
                var corrStages = (Map<?, ?>) corrTask.getOrganizationOutcome().get("archiveStages");
                assertThat(((Map<?, ?>) corrStages.get("archiveCorrection")).get("status")).isEqualTo("COMPLETED");
                assertThat(contentService.load(corrTask.getAssetId(), corrTask.getContentVersionId()).document().content())
                        .contains("同名不同内容应先SKIP再OVERWRITE");

                // 2.6 二次重扫去重（应仅保留 copy / move / 纠错后作品 共 3 组，不得复活零文件 ACTIVE 空壳旧组，两次重扫均为 0 新增）
                var anchor = List.of(new LibraryRestoreService.MediaAnchor(cloudNode.getName(), cloudLibRoot));
                var scan1 = libraryRestore.restore(cloudLib.getId(), anchor);
                var scan2 = libraryRestore.restore(cloudLib.getId(), anchor);
                assertThat(scan1.restored()).isZero();
                assertThat(scan2.restored()).isZero();
                var browsed = collectionQuery.browse(cloudLib.getId(), null);
                assertThat(browsed).hasSize(3);
                assertThat(browsed.stream().map(g -> g.title()).toList())
                        .containsExactlyInAnyOrder(titleCopy, titleMove, correctedTitle);
                assertThat(browsed).allMatch(g -> g.fileCount() == 1);

                // 2.7 重扫后从书库浏览并用书库返回的 readableFile.fileId 走正式阅读接口逐本断言正文
                int serverPort = ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) ctx)
                        .getWebServer().getPort();
                var httpClient = java.net.http.HttpClient.newHttpClient();
                var expectedBodies = Map.of(
                        titleCopy, "这是真实115复制归档正文",
                        titleMove, "这是真实115移动归档正文",
                        correctedTitle, "同名不同内容应先SKIP再OVERWRITE");
                for (var entry : expectedBodies.entrySet()) {
                    String expectedTitle = entry.getKey();
                    var found = libraryQueries.search(new LibraryQueryService.Query(
                            expectedTitle, List.of(), List.of(), null, "BOOK", null, null, "title", "asc", 0, 10, null, cloudLib.getId()));
                    assertThat(found.items()).as("重扫后书库应可检索到 %s", expectedTitle).hasSize(1);
                    var dto = found.items().get(0);
                    assertThat(dto.getReadableFile()).as("重扫后 %s 应有可读入口", expectedTitle).isNotNull();
                    UUID fileId = dto.getReadableFile().fileId();
                    var readerReq = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://127.0.0.1:" + serverPort + "/api/assets/" + dto.getId()
                                    + "/reader-source/" + fileId + "/book.txt")).GET().build();
                    var readerResp = httpClient.send(readerReq, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                    assertThat(readerResp.statusCode()).as("正式阅读接口应返回 200 (%s)", expectedTitle).isEqualTo(200);
                    assertThat(readerResp.body()).as("正式阅读接口正文应匹配 (%s)", expectedTitle).contains(entry.getValue());
                }

                System.out.printf("A13_REAL_115_PASS: folder=%s, copyMs=%d, moveMs=%d, corrMs=%d, scan1(m=%d,r=%d,s=%d), scan2(m=%d,r=%d,s=%d), groups=%d%n",
                        folder, copyMs, moveMs, corrMs,
                        scan1.manifests(), scan1.restored(), scan1.skipped(),
                        scan2.manifests(), scan2.restored(), scan2.skipped(),
                        collectionQuery.browse(cloudLib.getId(), null).size());

                verifyFormalDeletion(ctx, adapter, cloudNode, cloudLib.getId(), copyTask.getAssetId(),
                        copyArchive, copyIn, anchor, List.of(titleMove, correctedTitle));
            } finally {
                // 只清理本次测试在 /Other/test 下新建的子目录
                adapter.refreshDirectory(cloudNode, AUTH_BASE);
                if (adapter.exists(cloudNode, folder)) {
                    adapter.delete(cloudNode, adapter.canonicalPath(cloudNode, folder));
                }
                System.out.println("A13_REAL_115_CLEANUP PASS folder=" + folder);
            }
        } finally {
            try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
            }
        }
    }

    @Test
    void a13_real115CheckpointRestartResumeNoDuplicateUpload() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("CMS_115_A13_REAL")), "需要显式设置 CMS_115_A13_REAL=1 才执行真实 115 写入验收");
        String admin = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
        String user = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
        String password = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
        String prefix = admin.substring(0, admin.lastIndexOf('/') + 1);
        Path projectRoot = Path.of("").toAbsolutePath().endsWith("backend")
                ? Path.of("").toAbsolutePath().getParent() : Path.of("").toAbsolutePath();
        Path keyFile = projectRoot.resolve("data/local-secrets/cms_local_preview_20261018/master.key");
        assertThat(keyFile).isRegularFile();

        String nodeJson;
        String secretJson;
        try (var src = DriverManager.getConnection(prefix + "cms_local_preview_20261018", user, password)) {
            try (var q = src.prepareStatement("SELECT to_jsonb(n)::text FROM storage_nodes n WHERE id=?")) {
                q.setObject(1, NODE_115_ID);
                try (var rs = q.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    nodeJson = rs.getString(1);
                }
            }
            var om = new ObjectMapper();
            var cfgNode = om.readTree(nodeJson).path("connection_config");
            var cfg = om.readTree(cfgNode.isTextual() ? cfgNode.asText() : cfgNode.toString());
            UUID secretId = UUID.fromString(cfg.path("cookie").path("$secretRef").asText().substring("managed:".length()));
            try (var q = src.prepareStatement("SELECT to_jsonb(s)::text FROM managed_secrets s WHERE id=?")) {
                q.setObject(1, secretId);
                try (var rs = q.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    secretJson = rs.getString(1);
                }
            }
        }

        Path pluginsDir = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins-resume"));
        Path dist115 = projectRoot.resolve("plugins-dist/storage-115-1.0.1.jar");
        assertThat(dist115).isRegularFile();
        Files.deleteIfExists(pluginsDir.resolve("storage-115.jar"));
        Files.copy(dist115, pluginsDir.resolve("storage-115-1.0.1.jar"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        String marker = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String folder = AUTH_BASE + "/umc-a13-resume-" + marker;
        String db = "cloud115_a13_res_" + marker;
        try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
            s.execute("CREATE DATABASE " + db);
        }
        System.setProperty("cms.storage115.rateLimitMode", "fixed");

        UUID resumeJobId;
        UUID resumeRunId;
        UUID resumeTaskId;
        UUID cloudLibId;
        String titleResume = "A13断点续跑" + marker;
        String publishedPath;
        try {
            // 让正式任务完成真实上传并保留已确认的对象定位，再在文件登记处注入故障。
            try (var ctx1 = new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                    "--spring.datasource.url=" + prefix + db, "--spring.datasource.username=" + user, "--spring.datasource.password=" + password,
                    "--server.address=127.0.0.1", "--server.port=0", "--spring.config.import=", "--cms.plugin.dir=" + pluginsDir,
                    "--cms.security.secrets.master-key=", "--cms.security.secrets.key-file=" + keyFile,
                    "--cms.content.root=" + root.resolve("r-content"), "--cms.resources.temporary-root=" + root.resolve("r-resources"),
                    "--cms.metadata-cache.redis-host=", "--cms.organizer.automation-enabled=false",
                    "--cms.maintenance.enabled=false", "--cms.conversions.refresh.enabled=false", "--cms.covers.refresh.enabled=false")) {
                var jdbc = ctx1.getBean(JdbcTemplate.class);
                jdbc.update("INSERT INTO managed_secrets SELECT * FROM json_populate_record(NULL::managed_secrets,?::json)", secretJson);
                jdbc.update("INSERT INTO storage_nodes SELECT * FROM json_populate_record(NULL::storage_nodes,jsonb_set(?::jsonb,'{is_readonly}','false'::jsonb)::json)", nodeJson);

                var nodes = ctx1.getBean(StorageNodeRepository.class);
                var localNode = nodes.saveAndFlush(StorageNode.builder().name("A13续跑本地").providerType("LOCAL").connectionConfig("{}").autoSwitchThreshold(0L).build());
                var cloudNode = nodes.findById(NODE_115_ID).orElseThrow();
                var adapter = ctx1.getBean(StorageAdapterRegistry.class).getAdapter("CLOUD115");
                var libraries = ctx1.getBean(MediaLibraryRepository.class);
                var libDirs = ctx1.getBean(MediaLibraryDirectoryRepository.class);
                var productService = ctx1.getBean(ProductService.class);

                Path seed = Files.writeString(root.resolve("seed-res-" + marker + ".txt"), "seed");
                String seedLoc = adapter.publishFromSandbox(cloudNode, seed, folder + "/lib/.seed.txt");
                String canonicalLibRoot = seedLoc.substring(0, seedLoc.lastIndexOf('/'));
                adapter.delete(cloudNode, seedLoc);

                var cloudLib = libraries.saveAndFlush(MediaLibrary.builder()
                        .name("A13续跑115库-" + marker).allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                        .localMetadataRoot(root.resolve("meta-a13-res").toString()).build());
                cloudLibId = cloudLib.getId();
                libDirs.saveAndFlush(MediaLibraryDirectory.builder().libraryId(cloudLibId)
                        .storageNodeId(NODE_115_ID).rootPath(canonicalLibRoot).role("MEDIA_FORMAL").displayName("115续跑正式位").build());

                Path resumeIn = Files.createDirectories(root.resolve("in-resume-" + marker)).toRealPath();
                Path resumeFile = resumeIn.resolve(titleResume + ".txt");
                Files.writeString(resumeFile, "书名：" + titleResume + "\n作者：实测丁\n第一章 断点\n这是真实115断点重启后无重复上传的正文。", java.nio.charset.StandardCharsets.UTF_8);

                var caps = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
                productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue", "targetConflictPolicy", "SKIP"));
                var outTarget = new ProductJobRequest.StoragePath(NODE_115_ID, canonicalLibRoot);
                jdbc.execute("ALTER TABLE asset_files ADD CONSTRAINT a13_interrupt_registration CHECK (storage_node_id <> '"
                        + NODE_115_ID + "'::uuid)");
                var resumeSub = productService.submit("novel-organizer", new ProductJobRequest(
                        "A13-RESUME-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), resumeFile.toString()),
                        Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false, "targetConflictPolicy", "SKIP"),
                        Map.of(), null, Map.of(), null, null, outTarget, "COPY"));
                resumeJobId = resumeSub.jobId();
                resumeRunId = resumeSub.runId();
                ctx1.getBean(PipelineJobService.class).executeRun(resumeRunId);
                var interruptedTasks = ctx1.getBean(PipelineTaskRepository.class).findByRunIdOrderByCreatedAtAsc(resumeRunId);
                assertThat(interruptedTasks).hasSize(1);
                var interruptedTask = interruptedTasks.get(0);
                resumeTaskId = interruptedTask.getId();
                assertThat(interruptedTask.getStatus()).isEqualTo("FAILED");
                publishedPath = jdbc.queryForObject("""
                        SELECT file_path FROM trash_files
                        WHERE storage_node_id=? AND publication_role='ORIGINAL_SOURCE'
                          AND publication_locator_confirmed AND status IN ('STAGED','PENDING')
                        """, String.class, NODE_115_ID);
                assertThat(publishedPath).startsWith(canonicalLibRoot + "/");
                assertThat(adapter.exists(cloudNode, publishedPath)).isTrue();
                jdbc.execute("ALTER TABLE asset_files DROP CONSTRAINT a13_interrupt_registration");
                // 保留已提交的定位与同一任务行，让第二次启动走正常的中断恢复。
                jdbc.update("UPDATE pipeline_tasks SET status = 'RUNNING' WHERE id = ?", resumeTaskId);
                jdbc.update("UPDATE pipeline_runs SET status = 'RUNNING' WHERE id = ?", resumeRunId);
            }

            // Context 2：全新 Spring Boot 进程连接同一 PostgreSQL 库，验证启动恢复 + 原任务接续 + 无重复上传 + 正式阅读接口可读
            try (var ctx2 = new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                    "--spring.datasource.url=" + prefix + db, "--spring.datasource.username=" + user, "--spring.datasource.password=" + password,
                    "--server.address=127.0.0.1", "--server.port=0", "--spring.config.import=", "--cms.plugin.dir=" + pluginsDir,
                    "--cms.security.secrets.master-key=", "--cms.security.secrets.key-file=" + keyFile,
                    "--cms.content.root=" + root.resolve("r-content"), "--cms.resources.temporary-root=" + root.resolve("r-resources"),
                    "--cms.metadata-cache.redis-host=", "--cms.organizer.automation-enabled=false",
                    "--cms.maintenance.enabled=false", "--cms.conversions.refresh.enabled=false", "--cms.covers.refresh.enabled=false")) {
                var runs2 = ctx2.getBean(com.unifiedmedia.cms.repository.PipelineRunRepository.class);
                var tasks2 = ctx2.getBean(PipelineTaskRepository.class);
                var queries2 = ctx2.getBean(LibraryQueryService.class);
                var adapter2 = ctx2.getBean(StorageAdapterRegistry.class).getAdapter("CLOUD115");
                var cloudNode2 = ctx2.getBean(StorageNodeRepository.class).findById(NODE_115_ID).orElseThrow();
                var httpClient = java.net.http.HttpClient.newHttpClient();
                try {
                    int port2 = ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) ctx2)
                            .getWebServer().getPort();

                    // ① 启动恢复把中断的 RUNNING 原运行置为 FAILED
                    var interrupted = runs2.findById(resumeRunId).orElseThrow();
                    assertThat(interrupted.getStatus()).isEqualTo(com.unifiedmedia.cms.entity.PipelineRunStatus.FAILED);
                    assertThat(tasks2.findById(resumeTaskId).orElseThrow().getStatus()).isEqualTo("FAILED");

                    // ② 经正式 HTTP continue 接口接续原运行
                    var contReq = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://127.0.0.1:" + port2 + "/api/pipeline/jobs/" + resumeJobId + "/continue"))
                            .POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build();
                    var contResp = httpClient.send(contReq, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                    assertThat(contResp.statusCode()).as("continue 接口应返回 200: %s", contResp.body()).isEqualTo(200);

                    long deadline = System.currentTimeMillis() + 90_000L;
                    com.unifiedmedia.cms.entity.PipelineRun resumedRun;
                    do {
                        Thread.sleep(500);
                        resumedRun = runs2.findById(resumeRunId).orElseThrow();
                    } while ((resumedRun.getStatus() == com.unifiedmedia.cms.entity.PipelineRunStatus.QUEUED
                            || resumedRun.getStatus() == com.unifiedmedia.cms.entity.PipelineRunStatus.RUNNING)
                            && System.currentTimeMillis() < deadline);
                    assertThat(resumedRun.getStatus()).as("重启接续后的原运行应完成: %s", resumedRun.getErrorMessage())
                            .isIn(com.unifiedmedia.cms.entity.PipelineRunStatus.SUCCESS, com.unifiedmedia.cms.entity.PipelineRunStatus.WARN);
                    var resumedTasks = tasks2.findByRunIdOrderByCreatedAtAsc(resumeRunId);
                    assertThat(resumedTasks).hasSize(1);
                    assertThat(resumedTasks.get(0).getId()).isEqualTo(resumeTaskId);
                    assertThat(resumedTasks.get(0).getStatus()).isIn("SUCCESS", "WARN");

                    String archiveDirectory = publishedPath.substring(0, publishedPath.lastIndexOf('/'));
                    adapter2.refreshDirectory(cloudNode2, archiveDirectory);
                    var originals = adapter2.listFiles(cloudNode2, archiveDirectory).stream()
                            .filter(f -> !f.isDirectory() && f.getFileName() != null && f.getFileName().endsWith(".txt"))
                            .toList();
                    assertThat(originals).singleElement().satisfies(original ->
                            assertThat(original.getRemotePath()).isEqualTo(publishedPath));

                    // ④ 重启续跑后的成品经正式阅读接口打开并断言正文
                    var resumedFound = queries2.search(new LibraryQueryService.Query(
                            titleResume, List.of(), List.of(), null, "BOOK", null, null, "title", "asc", 0, 10, null, cloudLibId));
                    assertThat(resumedFound.items()).hasSize(1);
                    var resumedDto = resumedFound.items().get(0);
                    assertThat(resumedDto.getReadableFile()).isNotNull();
                    var archive = ctx2.getBean(AssetFileRepository.class).findById(resumedDto.getReadableFile().fileId()).orElseThrow();
                    assertThat(archive.getRemotePath()).isEqualTo(publishedPath);
                    var readResumedReq = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://127.0.0.1:" + port2 + "/api/assets/" + resumedDto.getId()
                                    + "/reader-source/" + resumedDto.getReadableFile().fileId() + "/resume.txt")).GET().build();
                    var readResumedResp = httpClient.send(readResumedReq, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                    assertThat(readResumedResp.statusCode()).isEqualTo(200);
                    assertThat(readResumedResp.body()).contains("这是真实115断点重启后无重复上传的正文");
                    System.out.printf("A13_REAL_115_RESUME_PASS: folder=%s, runId=%s, taskId=%s, sameObject=true%n",
                            folder, resumeRunId, resumeTaskId);
                } finally {
                    adapter2.refreshDirectory(cloudNode2, AUTH_BASE);
                    if (adapter2.exists(cloudNode2, folder)) {
                        adapter2.delete(cloudNode2, adapter2.canonicalPath(cloudNode2, folder));
                    }
                    System.out.println("A13_REAL_115_CLEANUP PASS folder=" + folder);
                }
            }
        } finally {
            try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
            }
        }
    }

    private void verifyFormalDeletion(org.springframework.context.ConfigurableApplicationContext ctx,
            StorageAdapter adapter, StorageNode cloudNode, UUID libraryId, UUID assetId, AssetFile archive,
            Path independentInput, List<LibraryRestoreService.MediaAnchor> anchors, List<String> remainingTitles) throws Exception {
        var json = new ObjectMapper();
        int port = ((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) ctx)
                .getWebServer().getPort();
        String archivePath = archive.getRemotePath();
        String directory = archivePath.substring(0, archivePath.lastIndexOf('/'));
        String notePath = adapter.publishFromSandbox(cloudNode,
                Files.writeString(root.resolve("unrelated-note.txt"), "验收专用的独立笔记"),
                directory + "/unrelated-note.txt");
        var uri = java.net.URI.create("http://127.0.0.1:" + port + "/api/assets/" + assetId + "/archive-deletion");
        var client = java.net.http.HttpClient.newHttpClient();
        var body = java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        var previewResponse = client.send(java.net.http.HttpRequest.newBuilder(uri).GET().build(), body);
        assertThat(previewResponse.statusCode()).isEqualTo(200);
        var preview = json.readTree(previewResponse.body());
        assertThat(preview.path("entries").toString()).contains(archive.getFileName()).doesNotContain("unrelated-note.txt");
        var confirmation = java.net.http.HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(Map.of("token", preview.path("token").asText()))))
                .build();
        var response = client.send(confirmation, body);
        assertThat(response.statusCode()).withFailMessage("%s", response.body()).isEqualTo(200);
        var result = json.readTree(response.body());
        assertThat(result.path("deletedFiles").asInt()).isEqualTo(preview.path("entries").size());
        assertThat(result.path("pendingFiles").asInt()).isZero();
        assertThat(result.path("retainedFiles").asInt()).isZero();
        adapter.refreshDirectory(cloudNode, directory);
        assertThat(adapter.exists(cloudNode, archivePath)).isFalse();
        assertThat(adapter.exists(cloudNode, notePath)).isTrue();
        assertThat(independentInput).exists();
        assertThat(ctx.getBean(LibraryRestoreService.class).restore(libraryId, anchors).restored()).isZero();
        assertThat(ctx.getBean(CollectionQueryService.class).browse(libraryId, null).stream().map(group -> group.title()))
                .containsExactlyInAnyOrderElementsOf(remainingTitles);
        System.out.printf("A13_REAL_115_FORMAL_DELETE_PASS: deleted=%d groupsRemaining=%d%n",
                result.path("deletedFiles").asInt(), remainingTitles.size());
    }

    private void measureArchiveBatch(StorageNode localNode, ProductJobRequest.StoragePath outTarget,
            Map<String, Object> caps, ProductService products, PipelineJobService jobs,
            PipelineTaskRepository tasks, String marker, String timingMode, String mixedInput, int port) throws Exception {
        Path input = Files.createDirectory(root.resolve("timing-input")).toRealPath();
        List<String> selected = new ArrayList<>();
        String recheckFiles = mixedInput == null ? null : System.getenv("CMS_115_A13_RECHECK_FILES");
        if (mixedInput != null) {
            Set<String> recheckNames = recheckFiles == null ? Set.of() : Set.of(recheckFiles.split(","));
            try (var paths = Files.list(Path.of(mixedInput))) {
                var files = paths.filter(file -> Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        .filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".+\\.(txt|pdf|azw3)"))
                        .filter(file -> recheckNames.isEmpty() || recheckNames.contains(file.getFileName().toString()))
                        .sorted().toList();
                if (recheckNames.isEmpty()) {
                    assertThat(files.stream().map(file -> file.getFileName().toString().replaceFirst("^.*\\.", "").toLowerCase(Locale.ROOT)))
                            .containsExactlyInAnyOrder("txt", "txt", "txt", "txt", "txt", "txt", "txt", "pdf", "azw3");
                } else {
                    assertThat(files).hasSizeBetween(1, 2).extracting(file -> file.getFileName().toString())
                            .containsExactlyInAnyOrderElementsOf(recheckNames);
                }
                for (Path file : files) selected.add(Files.copy(file, input.resolve(file.getFileName())).toString());
            }
        } else {
            for (int sizeKiB : List.of(19, 380, 680, 1100, 1125, 2295, 3980)) {
                String title = "A13写入耗时" + marker + "-" + sizeKiB;
                String paragraph = "这是隔离验收合成的正文，用于测量图书整理的远端写入时间。\n";
                String text = "书名：" + title + "\n作者：验收样本\n第一章\n"
                        + paragraph.repeat(sizeKiB * 1024 / paragraph.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                selected.add(Files.writeString(input.resolve(title + ".txt"), text).toString());
            }
        }
        var submission = products.submit("novel-organizer", new ProductJobRequest(
                "A13-TIMING-" + marker, new ProductJobRequest.StoragePath(localNode.getId(), input.toString()),
                caps, Map.of(), selected, Map.of(), null, null, outTarget, "COPY"));
        long started = System.nanoTime();
        String workload = recheckFiles != null ? "RECHECK" : mixedInput == null ? "TEXT" : "MIXED";
        System.out.printf("A13_REAL_115_%s_BATCH_START mode=%s runId=%s%n", workload, timingMode, submission.runId());
        jobs.executeRun(submission.runId());
        var results = tasks.findByRunIdOrderByCreatedAtAsc(submission.runId());
        if (mixedInput != null) {
            for (var task : results) {
                var outcome = task.getOrganizationOutcome();
                System.out.printf("A13_MIXED_TASK: taskId=%s file=%s status=%s sourceStatus=%s detail=%s%n",
                        task.getId(), Path.of(task.getFilePath()).getFileName(), task.getStatus(), task.getScrapeStatus(),
                        outcome == null ? "" : Map.of(
                                "startedAt", Objects.toString(outcome.get("startedAt"), ""),
                                "finishedAt", Objects.toString(outcome.get("finishedAt"), ""),
                                "archive", Objects.toString(outcome.get("archiveStages"), ""),
                                "error", Objects.toString(task.getErrorMessage(), "")));
            }
        }
        System.out.printf("A13_REAL_115_%s_BATCH: mode=%s files=%d elapsedMs=%d%n", workload, timingMode, results.size(),
                (System.nanoTime() - started) / 1_000_000L);
        if (recheckFiles != null) {
            var rest = new org.springframework.boot.test.web.client.TestRestTemplate();
            var json = new ObjectMapper();
            for (var task : results) {
                if (!"FAILED".equals(task.getStatus())) continue;
                var receipt = json.valueToTree(task.getOrganizationOutcome()).path("publication");
                if (!Set.of("CHECK_CAPACITY", "VERIFY_TARGET").contains(receipt.path("failedStage").asText())) continue;
                var response = rest.postForEntity("http://127.0.0.1:" + port + "/api/pipeline/tasks/" + task.getId() + "/retry",
                        null, Void.class);
                assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
                Awaitility.await().atMost(Duration.ofMinutes(4)).untilAsserted(() -> {
                    var retried = tasks.findById(task.getId()).orElseThrow();
                    assertThat(retried.getRunId()).isEqualTo(submission.runId());
                    assertThat(retried.getCurrentAttemptNo()).isGreaterThan(task.getCurrentAttemptNo());
                    assertThat(retried.getStatus()).isIn("SUCCESS", "WARN", "FAILED", "PENDING_ARBITRATION");
                });
                System.out.printf("A13_REAL_115_RECHECK_RETRY taskId=%s sameRun=true status=%s%n",
                        task.getId(), tasks.findById(task.getId()).orElseThrow().getStatus());
            }
            results = tasks.findByRunIdOrderByCreatedAtAsc(submission.runId());
            String doubanId = System.getenv("CMS_115_A13_SELECT_DOUBAN_ID");
            if (doubanId != null) {
                assertThat(doubanId).matches("[0-9]+");
                assertThat(results).hasSize(1);
                var task = results.get(0);
                assertThat(task.getFilePath()).endsWith(".pdf");
                assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
                adoptPdfCandidate(task, doubanId, port, tasks);
                results = tasks.findByRunIdOrderByCreatedAtAsc(submission.runId());
            }
        }
        assertThat(results).hasSize(selected.size());
        assertThat(results).extracting(PipelineTask::getStatus)
                .allSatisfy(status -> assertThat(status).isIn("SUCCESS", "WARN"));
    }

    private void adoptPdfCandidate(PipelineTask task, String doubanId, int port, PipelineTaskRepository tasks) {
        var rest = new org.springframework.boot.test.web.client.TestRestTemplate();
        String api = "http://127.0.0.1:" + port + "/api/scrape";
        var context = rest.getForEntity(api + "/tasks/" + task.getId() + "/arbitration-context", com.fasterxml.jackson.databind.JsonNode.class);
        assertThat(context.getStatusCode().is2xxSuccessful()).isTrue();
        var body = Objects.requireNonNull(context.getBody());
        var candidates = new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
        body.path("candidates").forEach(candidate -> {
            if ("douban".equals(candidate.path("source").asText()) && doubanId.equals(candidate.path("externalId").asText()))
                candidates.add(candidate);
        });
        assertThat(candidates).as("已有历史证据的豆瓣条目必须在本轮实际候选中").hasSize(1);
        String decisionId = body.path("pendingDecisionId").asText();
        assertThat(decisionId).isNotBlank();
        var payload = Map.of("taskId", task.getId().toString(), "assetId", Objects.requireNonNull(task.getAssetId()).toString(),
                "source", "douban", "expectedDecisionId", decisionId, "result", candidates.get(0));
        var applied = rest.postForEntity(api + "/apply", payload, com.fasterxml.jackson.databind.JsonNode.class);
        assertThat(applied.getStatusCode().is2xxSuccessful()).as("采用已核对候选的 HTTP 状态").isTrue();
        var repeatedOcr = new java.util.concurrent.atomic.AtomicBoolean();
        // The 67 MB PDF upload alone allows nearly ten minutes before the adapter reports a timeout.
        Awaitility.await().atMost(Duration.ofMinutes(12)).untilAsserted(() -> {
            var continued = tasks.findById(task.getId()).orElseThrow();
            if (continued.getOrganizationOutcome().containsKey("readingProgress")) repeatedOcr.set(true);
            assertThat(continued.getRunId()).isEqualTo(task.getRunId());
            assertThat(continued.getStatus()).isIn("SUCCESS", "WARN", "FAILED");
        });
        var continued = tasks.findById(task.getId()).orElseThrow();
        var outcome = new ObjectMapper().valueToTree(continued.getOrganizationOutcome());
        var information = outcome.path("information");
        String transfer = outcome.path("archiveStages").path("originalTransfer").path("status").asText();
        System.out.printf("A13_REAL_115_PDF_ADOPT taskId=%s sameRun=true status=%s original=%s chapters=%d readWarnings=%d repeatedOcr=%s error=%s%n",
                task.getId(), continued.getStatus(), transfer, information.path("chapters").asInt(),
                information.path("readWarnings").size(), repeatedOcr.get(), Objects.toString(continued.getErrorMessage(), ""));
        assertThat(repeatedOcr.get()).as("采用资料后复用本任务已完成的识别结果").isFalse();
        assertThat(transfer).isEqualTo("COMPLETED");
        assertThat(continued.getStatus()).isEqualTo("WARN");
        assertThat(information.path("readWarnings").size()).isGreaterThan(0);
    }

    private record BenchStats(long totalMs, long uploadSumMs, long verifySumMs, long sameDirMs) {}

    private BenchStats runUploadBenchmark(String mode, String prefix, String admin, String user, String password,
                                          Path keyFile, Path pluginsDir, String nodeJson, String secretJson,
                                          String targetFolder, String marker) throws Exception {
        String db = "cloud115_bench_" + mode + "_" + marker;
        try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
            s.execute("CREATE DATABASE " + db);
        }
        System.setProperty("cms.storage115.rateLimitMode", mode);
        try (var ctx = new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                "--spring.datasource.url=" + prefix + db, "--spring.datasource.username=" + user, "--spring.datasource.password=" + password,
                "--server.address=127.0.0.1", "--server.port=0", "--spring.config.import=", "--cms.plugin.dir=" + pluginsDir,
                "--cms.security.secrets.master-key=", "--cms.security.secrets.key-file=" + keyFile,
                "--cms.content.root=" + root.resolve("b-content-" + mode), "--cms.resources.temporary-root=" + root.resolve("b-res-" + mode),
                "--cms.metadata-cache.redis-host=", "--cms.organizer.automation-enabled=false",
                "--cms.maintenance.enabled=false", "--cms.conversions.refresh.enabled=false", "--cms.covers.refresh.enabled=false")) {

            var jdbc = ctx.getBean(JdbcTemplate.class);
            jdbc.update("INSERT INTO managed_secrets SELECT * FROM json_populate_record(NULL::managed_secrets,?::json)", secretJson);
            jdbc.update("INSERT INTO storage_nodes SELECT * FROM json_populate_record(NULL::storage_nodes,jsonb_set(?::jsonb,'{is_readonly}','false'::jsonb)::json)", nodeJson);
            var cloudNode = ctx.getBean(StorageNodeRepository.class).findById(NODE_115_ID).orElseThrow();
            StorageAdapter adapter = ctx.getBean(StorageAdapterRegistry.class).getAdapter("CLOUD115");

            var uploadSum = new java.util.concurrent.atomic.AtomicLong();
            var verifySum = new java.util.concurrent.atomic.AtomicLong();
            var pool = java.util.concurrent.Executors.newFixedThreadPool(3);
            long t0 = System.currentTimeMillis();
            try {
                var futures = new ArrayList<java.util.concurrent.Future<?>>();
                for (int i = 1; i <= 3; i++) {
                    final int idx = i;
                    futures.add(pool.submit(() -> {
                        try {
                            Path f = Files.writeString(root.resolve("bench-" + mode + "-" + idx + ".txt"),
                                    "第一章 实网并行限频对照 " + mode + " #" + idx + " " + marker);
                            long tu = System.currentTimeMillis();
                            String loc = adapter.publishWithAttemptToken(cloudNode, f,
                                    targetFolder + "/新书" + idx + "/正文.txt", "a13p" + mode + idx, id -> {});
                            uploadSum.addAndGet(System.currentTimeMillis() - tu);
                            long tv = System.currentTimeMillis();
                            assertThat(adapter.verifyContent(cloudNode, loc, f).orElseThrow()).isTrue();
                            verifySum.addAndGet(System.currentTimeMillis() - tv);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }));
                }
                for (var future : futures) future.get();
            } finally {
                pool.shutdownNow();
            }
            long totalMs = System.currentTimeMillis() - t0;

            // 同目录双文件写入：验证已有目录内第二次写入走安全暂存名对账且不覆盖已有同级文件
            long ts = System.currentTimeMillis();
            Path sibling = Files.writeString(root.resolve("bench-sibling-" + mode + ".txt"),
                    "第一章 同目录第二个文件 " + mode + " " + marker);
            String siblingLoc = adapter.publishWithAttemptToken(cloudNode, sibling,
                    targetFolder + "/新书1/番外.txt", "a13sib" + mode, id -> {});
            assertThat(adapter.verifyContent(cloudNode, siblingLoc, sibling).orElseThrow()).isTrue();
            long sameDirMs = System.currentTimeMillis() - ts;

            return new BenchStats(totalMs, uploadSum.get(), verifySum.get(), sameDirMs);
        } finally {
            try (var c = DriverManager.getConnection(admin, user, password); var s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
            }
        }
    }
}
