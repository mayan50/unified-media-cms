package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.sun.net.httpserver.HttpServer;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.MediaCategory;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.SourceScheme;
import com.unifiedmedia.cms.pipeline.core.TargetEntityType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;
import com.unifiedmedia.cms.pipeline.executor.strategies.HttpTransferStrategy;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactFetchPolicy;
import com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException;
import com.unifiedmedia.cms.pipeline.fetch.RemoteFetchProperties;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * HttpTransferStrategy 衔接层测试（REMOTE-01 十.2 补充）：
 * 真实下载 → StorageAdapter 上传 → 临时文件清理 → Tika 后缀修正兼容行为。
 * 本地 HttpServer 绑定 127.0.0.1，策略精确信任 127.0.0.1（不放宽生产默认）。
 */
class HttpTransferStrategyTest {

    @TempDir
    Path uploadDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private HttpTransferStrategy strategy;
    private Path uploadedFile;
    private String uploadedRelativePath;
    private static final byte[] PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D}; // PNG 魔数头

    @BeforeEach
    void setUp() {
        RemoteFetchProperties props = new RemoteFetchProperties(26_214_400L, 5, 10, 5, "127.0.0.1");
        RemoteArtifactDownloader downloader =
                new RemoteArtifactDownloader(props, new RemoteArtifactFetchPolicy(props),
                        new com.unifiedmedia.cms.resources.FilesystemTemporaryFileService(uploadDir.resolve("resources").toString()));
        StorageAdapter adapter = mock(StorageAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(adapter.supports()).thenReturn("LOCAL");
        doAnswer(inv -> {
            uploadedRelativePath = inv.getArgument(2);
            uploadedFile = uploadDir.resolve("uploaded.bin");
            Files.copy((Path) inv.getArgument(1), uploadedFile,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return null;
        }).when(adapter).uploadFromSandbox(any(), any(), anyString());
        StorageAdapterRegistry registry = new StorageAdapterRegistry(java.util.List.of(adapter));
        strategy = new HttpTransferStrategy(registry, downloader);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            try {
                serverExecutor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, PNG.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(PNG); }
        });
        serverExecutor = Executors.newFixedThreadPool(1);
        server.setExecutor(serverExecutor);
        server.start();
    }

    private VfsSaveCommand cmd(String url) {
        return new VfsSaveCommand(url, SourceScheme.HTTP, MediaCategory.IMAGE, AssetRole.COVER,
                TargetEntityType.ASSET_ATTACHMENT, "cover.php", null, -1, null, null);
    }

    private StorageNode node() {
        return StorageNode.builder().name("IT-本地存储").providerType("LOCAL")
                .isReadonly(false).build();
    }

    @Test
    @DisplayName("下载→Tika 修正后缀（.php→.png）→上传→临时文件删除")
    void transferDownloadsCorrectsUploadsCleansUp() throws Exception {
        startServer();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/cover.php?token=abc";
        VfsFile result = strategy.transfer(cmd(url), node(), uploadDir.resolve("art/cover.php").toString());

        assertThat(uploadedFile).as("上传真实发生").exists();
        assertThat(Files.readAllBytes(uploadedFile)).isEqualTo(PNG);
        assertThat(result.getContentHash()).isEqualTo(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(uploadedFile));
        assertThat(uploadedRelativePath).as("Tika 内容推断修正后缀").endsWith(".png");
        assertThat(result.getRemotePath()).endsWith(".png");
        assertThat(result.getFormat()).isEqualTo(MediaFormat.PNG);
        // 临时文件零残留
        Path root = uploadDir.resolve("resources");
        if (Files.exists(root)) {
            try (Stream<Path> walk = Files.walk(root)) {
                assertThat(walk.filter(Files::isRegularFile).count()).isZero();
            }
        }
    }

    @Test
    @DisplayName("显式 targetRelativePath 保持权威：不被内容推断改写")
    void explicitPlanPathNotRewritten() throws Exception {
        startServer();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/cover.php";
        VfsSaveCommand c = cmd(url).withTargetRelativePath("artwork/planned-path.png");
        String resolvedPath = uploadDir.resolve("artwork/planned-path.png").toString();
        VfsFile result = strategy.transfer(c, node(), resolvedPath);
        assertThat(uploadedRelativePath).isEqualTo(resolvedPath);
        assertThat(result.getRemotePath()).isEqualTo(resolvedPath);
    }

    @Test
    @DisplayName("SSRF：私网 URL 在策略层被拒，异常含稳定错误码、无原 URL")
    void privateTargetRejectedWithStableCode() {
        assertThatThrownBy(() -> strategy.transfer(
                        cmd("http://10.1.2.3/cover.php?token=xyz"), node(), "art/cover.png"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("FORBIDDEN_TARGET")
                .hasMessageNotContaining("10.1.2.3/cover.php")
                .hasMessageNotContaining("token=xyz");
    }

    @Test
    @DisplayName("下载失败（连接拒绝）：稳定错误码、临时文件零残留")
    void downloadFailureStableCode() {
        assertThatThrownBy(() -> strategy.transfer(
                        cmd("http://127.0.0.1:1/x.png"), node(), "art/x.png"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("DOWNLOAD_FAILED");
        Path root = uploadDir.resolve("resources");
        if (Files.exists(root)) {
            try (Stream<Path> walk = Files.walk(root)) {
                assertThat(walk.filter(Files::isRegularFile).count()).isZero();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    @Test
    @DisplayName("supports 只认 HTTP scheme")
    void supportsOnlyHttp() {
        assertThat(strategy.supports("http://a.example.test/x")).isTrue();
        assertThat(strategy.supports("https://a.example.test/x")).isTrue();
        assertThat(strategy.supports("sandbox:///tmp/x")).isFalse();
        assertThat(strategy.supports("local://node/path")).isFalse();
        assertThat(strategy.supports(null)).isFalse();
    }
}
