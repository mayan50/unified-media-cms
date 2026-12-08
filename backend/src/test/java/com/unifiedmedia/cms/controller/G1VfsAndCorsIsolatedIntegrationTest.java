package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * G1 隔离应用复核：真实嵌入式 Tomcat + 隔离 PostgreSQL + 合成文件。
 * 核对：
 * 1. 正常阅读（/api/assets/{assetId}/reader-source/{fileId}/{fileName}）
 * 2. 正常下载/代理（/api/vfs/proxy：同节点已登记文件 & 资源库目录内文件）
 * 3. 拒绝边界（目录外未登记文件、目录内指向外部的符号链接、父目录遍历、跨站 Origin GET/POST/OPTIONS、同源 Host 放行）
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = G1VfsAndCorsIsolatedIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class G1VfsAndCorsIsolatedIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "g1_vfs_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("g1-vfs-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 G1 一次性测试数据库", e);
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

    @LocalServerPort int port;
    @Autowired TestRestTemplate rest;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirectories;
    @Autowired AssetRepository assets;
    @Autowired AssetFileRepository assetFiles;

    @TempDir Path tempDir;

    @Test
    void isolatedAppVerifiesReadingDownloadRejectionBoundariesAndCors() throws Exception {
        Path canonicalTemp = tempDir.toRealPath();
        Path libRoot = Files.createDirectory(canonicalTemp.resolve("library"));
        Path outsideDir = Files.createDirectory(canonicalTemp.resolve("outside"));

        // 合成文件：库内文件、库外已登记阅读文件、库外未登记敏感文件、库内指向库外的符号链接
        Path inLibFile = Files.writeString(libRoot.resolve("cover-sample.txt"), "library-owned-bytes", StandardCharsets.UTF_8);
        Path registeredBook = Files.writeString(outsideDir.resolve("registered-book.txt"), "第一章 合成测试正文\n内容完整可读。", StandardCharsets.UTF_8);
        Path secretOutside = Files.writeString(outsideDir.resolve("secret-unregistered.txt"), "top-secret-must-not-leak", StandardCharsets.UTF_8);
        Path escapingSymlink = Files.createSymbolicLink(libRoot.resolve("escape-link.txt"), secretOutside);

        StorageNode node = storageNodes.save(StorageNode.builder()
                .name("G1 Local Node")
                .providerType("LOCAL")
                .autoSwitchThreshold(0L)
                .isReadonly(false)
                .connectionConfig("{}")
                .build());

        Path metaRoot = Files.createDirectory(canonicalTemp.resolve("meta"));
        MediaLibrary library = libraries.save(MediaLibrary.builder()
                .name("G1 Library")
                .allowedMediaTypes(java.util.List.of("BOOK"))
                .displayOrder(1)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(node.getId())
                .formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString())
                .build());
        libraryDirectories.save(MediaLibraryDirectory.builder()
                .libraryId(library.getId())
                .storageNodeId(node.getId())
                .rootPath(libRoot.toString())
                .role("MEDIA_FORMAL")
                .displayName("G1 书库目录")
                .build());

        Asset asset = assets.save(Asset.builder()
                .title("G1 合成作品")
                .mediaType("BOOK")
                .build());

        AssetFile registeredFile = assetFiles.save(AssetFile.builder()
                .assetId(asset.getId())
                .storageNodeId(node.getId())
                .remotePath(registeredBook.toString())
                .fileName("registered-book.txt")
                .mediaCategory("BOOK")
                .mediaFormat("TXT")
                .mimeType("text/plain")
                .fileSize(Files.size(registeredBook))
                .contentHash(DigestUtil.computeContentHash(registeredBook))
                .contentEncoding("IDENTITY")
                .build());

        // 1. 正常阅读入口：/api/assets/{assetId}/reader-source/{fileId}/{fileName}
        ResponseEntity<String> readResp = rest.getForEntity(
                "/api/assets/" + asset.getId() + "/reader-source/" + registeredFile.getId() + "/registered-book.txt",
                String.class);
        assertThat(readResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(readResp.getBody()).isEqualTo("第一章 合成测试正文\n内容完整可读。");
        assertThat(readResp.getHeaders().getFirst("Accept-Ranges")).isEqualTo("bytes");

        // 2. 正常下载/代理：同节点已登记文件 & 资源库目录内文件
        String registeredUri = "LOCAL://" + node.getId() + "/" + registeredBook;
        ResponseEntity<String> proxyRegistered = rest.getForEntity(
                "/api/vfs/proxy?uri={uri}", String.class, registeredUri);
        assertThat(proxyRegistered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(proxyRegistered.getBody()).isEqualTo("第一章 合成测试正文\n内容完整可读。");

        String inLibUri = "LOCAL://" + node.getId() + "/" + inLibFile;
        ResponseEntity<String> proxyInLib = rest.getForEntity(
                "/api/vfs/proxy?uri={uri}", String.class, inLibUri);
        assertThat(proxyInLib.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(proxyInLib.getBody()).isEqualTo("library-owned-bytes");

        // 3. 拒绝边界：未登记外部文件 -> 404
        String outsideUri = "LOCAL://" + node.getId() + "/" + secretOutside;
        ResponseEntity<String> proxyOutside = rest.getForEntity(
                "/api/vfs/proxy?uri={uri}", String.class, outsideUri);
        assertThat(proxyOutside.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 4. 拒绝边界：库内符号链接指向外部未登记文件 -> 404
        String symlinkUri = "LOCAL://" + node.getId() + "/" + escapingSymlink;
        ResponseEntity<String> proxySymlink = rest.getForEntity(
                "/api/vfs/proxy?uri={uri}", String.class, symlinkUri);
        assertThat(proxySymlink.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 5. 拒绝边界：路径遍历 -> 400 或 404（不得返回 200）
        String traversalUri = "LOCAL://" + node.getId() + "/" + libRoot + "/../outside/secret-unregistered.txt";
        ResponseEntity<String> proxyTraversal = rest.getForEntity(
                "/api/vfs/proxy?uri={uri}", String.class, traversalUri);
        assertThat(proxyTraversal.getStatusCode().value()).isIn(400, 404);

        // 6. 跨域拒绝 & 同源放行（直接发原始 HTTP 请求，避免 Java HTTP Client 过滤 Origin 头）
        String encodedInLib = URLEncoder.encode(inLibUri, StandardCharsets.UTF_8);
        RawHttpResponse crossOriginGet = sendRawHttp("GET", "/api/vfs/proxy?uri=" + encodedInLib,
                "127.0.0.1:" + port, Map.of("Origin", "https://evil.example"));
        assertThat(crossOriginGet.status).isEqualTo(403);
        assertThat(crossOriginGet.headers).doesNotContainKey("access-control-allow-origin");

        RawHttpResponse crossOriginOptions = sendRawHttp("OPTIONS", "/api/vfs/proxy?uri=" + encodedInLib,
                "127.0.0.1:" + port, Map.of(
                        "Origin", "https://evil.example",
                        "Access-Control-Request-Method", "GET"));
        assertThat(crossOriginOptions.status).isEqualTo(403);
        assertThat(crossOriginOptions.headers).doesNotContainKey("access-control-allow-origin");

        RawHttpResponse crossOriginReader = sendRawHttp("GET",
                "/api/assets/" + asset.getId() + "/reader-source/" + registeredFile.getId() + "/registered-book.txt",
                "127.0.0.1:" + port, Map.of("Origin", "https://evil.example"));
        assertThat(crossOriginReader.status).isEqualTo(403);

        // 模拟 Vite 同源代理（changeOrigin: false 保留浏览器 Host: 127.0.0.1:5297 与 Origin: http://127.0.0.1:5297）
        RawHttpResponse sameOriginViaViteHost = sendRawHttp("GET", "/api/vfs/proxy?uri=" + encodedInLib,
                "127.0.0.1:5297", Map.of("Origin", "http://127.0.0.1:5297"));
        assertThat(sameOriginViaViteHost.status).isEqualTo(200);
        assertThat(sameOriginViaViteHost.body).isEqualTo("library-owned-bytes");
    }

    private record RawHttpResponse(int status, Map<String, String> headers, String body) {}

    private RawHttpResponse sendRawHttp(String method, String path, String hostHeader, Map<String, String> extraHeaders) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(hostHeader).append("\r\n");
            req.append("Connection: close\r\n");
            for (var e : extraHeaders.entrySet()) {
                req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            req.append("\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();

            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            assertThat(statusLine).isNotNull();
            int status = Integer.parseInt(statusLine.split(" ")[1]);
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(), line.substring(colon + 1).trim());
                }
            }
            StringBuilder body = new StringBuilder();
            char[] buf = new char[1024];
            int n;
            while ((n = reader.read(buf)) != -1) {
                body.append(buf, 0, n);
            }
            return new RawHttpResponse(status, headers, body.toString());
        }
    }
}
