package com.unifiedmedia.cms.pipeline.fetch;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RemoteArtifactDownloader 本地 HTTP 真实性测试（REMOTE-01 十.2）。
 * <p>
 * JDK {@link HttpServer} 绑定 127.0.0.1 随机端口，测试环境通过
 * {@code CMS_REMOTE_FETCH_TRUSTED_HOSTS} <b>精确信任 127.0.0.1</b>（不放宽生产默认策略，
 * 不引入全局 allowPrivate 开关）；所有等待有界；每个测试结束停止服务器并断言零残留。
 */
class RemoteArtifactDownloaderTest {

    private static final String TOKEN = "tokendirty-secret-123";
    private static final byte[] BODY = "cover-png-bytes-0123456789".getBytes();

    private HttpServer server;
    private String base; // http://127.0.0.1:port
    private RemoteArtifactDownloader downloader;
    @org.junit.jupiter.api.io.TempDir Path resourceRoot;
    private com.unifiedmedia.cms.resources.FilesystemTemporaryFileService temporaryFiles;

    private final List<HttpServer> startedServers = new ArrayList<>();
    private final List<ExecutorService> startedExecutors = new ArrayList<>();

    @BeforeEach
    void setUp() {
        // 精确信任本机测试服务器（等价于测试环境的 CMS_REMOTE_FETCH_TRUSTED_HOSTS=127.0.0.1）
        RemoteFetchProperties props = new RemoteFetchProperties(
                1024L, // 小上限便于超限测试
                5, 10, 5, "127.0.0.1");
        RemoteArtifactFetchPolicy policy = new RemoteArtifactFetchPolicy(props);
        temporaryFiles = new com.unifiedmedia.cms.resources.FilesystemTemporaryFileService(resourceRoot.toString());
        downloader = new RemoteArtifactDownloader(props, policy, temporaryFiles);
    }

    @AfterEach
    void tearDown() {
        for (HttpServer s : startedServers) {
            s.stop(0);
        }
        startedServers.clear();
        for (ExecutorService executor : startedExecutors) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        startedExecutors.clear();
        // 临时目录零残留断言留给各测试（在服务器停止前执行）
    }

    private HttpServer startServer(String path, Handler body) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", exchange -> {
            // 单一根 context：按路径路由（JDK HttpServer 的前缀匹配对多 context + 重定向不稳定）
            body.handle(exchange);
        });
        // 有界线程池 + 测试结束 stop(0)
        ExecutorService serverExecutor = Executors.newFixedThreadPool(2);
        startedExecutors.add(serverExecutor);
        s.setExecutor(serverExecutor);
        s.start();
        startedServers.add(s);
        base = "http://127.0.0.1:" + s.getAddress().getPort();
        return s;
    }

    @FunctionalInterface
    private interface Handler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }

    private static void writeBody(com.sun.net.httpserver.HttpExchange exchange, int status,
                                  byte[] bytes, String contentType) throws IOException {
        if (contentType != null) exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private long tempFileCount() throws Exception {
        Path root = resourceRoot;
        if (!Files.exists(root)) return 0;
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).count();
        }
    }

    // ── 成功路径 ──

    @Test
    @DisplayName("直接下载成功：字节一致、Content-Type 透传、成功后零残留")
    void directDownloadSuccess() throws Exception {
        startServer("/cover.png", ex -> writeBody(ex, 200, BODY, "image/png"));
        var result = downloader.download(base + "/cover.png?token=" + TOKEN);
        assertThat(Files.readAllBytes(result.tempFile())).isEqualTo(BODY);
        assertThat(result.sizeBytes()).isEqualTo(BODY.length);
        assertThat(result.detectedContentType()).isEqualTo("image/png");
        assertThat(tempFileCount()).as("一个下载文件及一份持久化所有权登记").isEqualTo(2);
        downloader.deleteTempFile(result.tempFile());
        assertThat(tempFileCount()).as("删除后零残留").isZero();
    }
    @Test void connectionUsesValidatedAddressesWithoutAnotherDnsLookupAndKeepsOriginalHost() throws Exception {
        var host=new java.util.concurrent.atomic.AtomicReference<String>();
        startServer("/cover",exchange->{host.set(exchange.getRequestHeaders().getFirst("Host"));writeBody(exchange,200,BODY,"image/png");});
        var props=new RemoteFetchProperties(1024L,5,10,5,"book.test");
        var resolutions=new AtomicInteger();
        var policy=new RemoteArtifactFetchPolicy(props,name->{
            if(resolutions.incrementAndGet()>2)throw new IllegalStateException("HTTP不能再次解析DNS");
            return List.of(java.net.InetAddress.getByAddress(new byte[]{127,0,0,1}));
        });
        var pinned=new RemoteArtifactDownloader(props,policy,temporaryFiles);
        var result=pinned.download("http://book.test:"+serverPort()+"/cover");
        assertThat(Files.readAllBytes(result.tempFile())).isEqualTo(BODY);
        assertThat(resolutions.get()).isEqualTo(2);
        assertThat(host.get()).isEqualTo("book.test:"+serverPort());
        pinned.deleteTempFile(result.tempFile());
    }
    private int serverPort(){return startedServers.get(startedServers.size()-1).getAddress().getPort();}

    @Test void sourcePageReferrerIsSentInitiallyButNotForwardedOnRedirect() throws Exception {
        var received=new java.util.ArrayList<String>();
        startServer("/cover",exchange->{
            received.add(exchange.getRequestHeaders().getFirst("Referer"));
            if(exchange.getRequestURI().getPath().equals("/cover")) {
                exchange.getResponseHeaders().set("Location","/image");
                writeBody(exchange,302,new byte[0],null);
            } else writeBody(exchange,200,BODY,"image/png");
        });
        var result=downloader.downloadWithReferrer(base+"/cover",java.net.URI.create("https://book.douban.com/"));
        assertThat(received).containsExactly("https://book.douban.com/",null);
        assertThat(Files.readAllBytes(result.tempFile())).isEqualTo(BODY);
        downloader.deleteTempFile(result.tempFile());
        assertThat(tempFileCount()).isZero();
    }

    @Test void changedDnsToPrivateAddressIsRejectedBeforeAnyConnection() {
        var resolutions=new AtomicInteger();var props=new RemoteFetchProperties(1024L,5,10,5,"");
        var policy=new RemoteArtifactFetchPolicy(props,name->List.of(java.net.InetAddress.getByAddress(
                resolutions.incrementAndGet()==1?new byte[]{8,8,8,8}:new byte[]{127,0,0,1})));
        var pinned=new RemoteArtifactDownloader(props,policy,temporaryFiles);
        assertThatThrownBy(()->pinned.download("http://book.test/cover")).isInstanceOf(RemoteFetchException.class)
                .satisfies(error->assertThat(((RemoteFetchException)error).code()).isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
        assertThat(resolutions.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("相对重定向成功（301 → 相对路径），最终字节一致")
    void relativeRedirectFollowed() throws Exception {
        startServer("/", exchange -> {
            String p = exchange.getRequestURI().getPath();
            if (p.equals("/r")) {
                exchange.getResponseHeaders().set("Location", "/final.png?token=" + TOKEN);
                exchange.sendResponseHeaders(301, -1);
                exchange.close();
            } else if (p.equals("/final.png")) {
                writeBody(exchange, 200, BODY, "image/png");
            } else {
                writeBody(exchange, 404, "unexpected".getBytes(), "text/plain");
            }
        });
        var result = downloader.download(base + "/r?token=" + TOKEN);
        assertThat(result.finalUrl()).isEqualTo(base+"/final.png?token="+TOKEN);
        assertThat(Files.readAllBytes(result.tempFile())).isEqualTo(BODY);
        downloader.deleteTempFile(result.tempFile());
        assertThat(tempFileCount()).isZero();
    }

    @Test void callerCanTightenButNotRaiseGlobalByteLimit() throws Exception {
        startServer("/cover",exchange->writeBody(exchange,200,BODY,"image/png"));
        assertThatThrownBy(()->downloader.download(base+"/cover",4,1)).isInstanceOf(RemoteFetchException.class);
        assertThat(tempFileCount()).isZero();
    }

    @Test void matchedDetailsFollowSafeRedirectAndResolveCoverWithoutCrawlingChapters() throws Exception {
        var requests=new AtomicInteger();
        startServer("/",exchange->{
            requests.incrementAndGet();
            if(exchange.getRequestURI().getPath().equals("/old")){
                exchange.getResponseHeaders().set("Location","/books/one/");exchange.sendResponseHeaders(302,-1);exchange.close();
            }else if(exchange.getRequestURI().getPath().equals("/books/one/")){
                writeBody(exchange,200,("<meta property='og:novel:book_name' content='Book'><meta property='og:novel:author' content='Author'><meta name='description' content='Verified summary'><meta property='og:image' content='cover.jpg'><a href='chapter1'>Chapter one</a>").getBytes(),"text/html; charset=UTF-8");
            }else writeBody(exchange,500,new byte[0],"text/plain");
        });
        var finding=new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Finding("Book",List.of(new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Evidence("s1",base+"/old","Book")));
        var report=new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Report(com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Status.MATCHED,List.of(new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Candidate(java.util.Map.of("title",finding))),0,"TITLE_AND_AUTHOR",java.util.Set.of(),List.of(),1,0,0,null);
        var result=new com.unifiedmedia.cms.plugin.InternetBookDetails(downloader,new com.fasterxml.jackson.databind.ObjectMapper()).read(new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Identity("Book","Author"),report,com.unifiedmedia.cms.pipeline.spi.AiCapability.Cancellation.none());
        assertThat(result.report().patch().fields().get("summary").value()).isEqualTo("Verified summary");
        assertThat(result.receipt().covers()).containsExactly(base+"/books/one/cover.jpg");
        assertThat(requests.get()).isEqualTo(2);assertThat(tempFileCount()).isZero();
    }

    @Test
    @DisplayName("重定向目标重新经过策略：301 → 私网目标被拒绝（不继承来源信任）")
    void redirectTargetRevalidated() throws Exception {
        startServer("/evil", exchange -> {
            // 重定向到另一台"私网"服务器 —— 这里用伪造 IP 主机名（策略按 IP 字面量拒绝）
            exchange.getResponseHeaders().set("Location", "http://10.9.9.9/secret.png");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        String before = base;
        assertThatThrownBy(() -> downloader.download(before + "/evil?token=" + TOKEN))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.FORBIDDEN_TARGET));
        assertThat(tempFileCount()).as("重定向失败零残留").isZero();
    }

    @Test
    @DisplayName("重定向循环超过上限 → TOO_MANY_REDIRECTS")
    void redirectLoopExceedsLimit() throws Exception {
        startServer("/loop", exchange -> {
            exchange.getResponseHeaders().set("Location", base + "/loop");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        assertThatThrownBy(() -> downloader.download(base + "/loop"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.TOO_MANY_REDIRECTS));
        assertThat(tempFileCount()).isZero();
    }

    @Test
    @DisplayName("重定向缺失 Location → REDIRECT_REJECTED")
    void redirectMissingLocation() throws Exception {
        startServer("/noloc", exchange -> {
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        assertThatThrownBy(() -> downloader.download(base + "/noloc"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.REDIRECT_REJECTED));
        assertThat(tempFileCount()).isZero();
    }

    // ── 大小限制 ──

    @Test
    @DisplayName("Content-Length 明确超限 → 读 body 前拒绝")
    void contentLengthOverLimit() throws Exception {
        byte[] big = new byte[4096];
        startServer("/big.png", ex -> writeBody(ex, 200, big, "image/png"));
        assertThatThrownBy(() -> downloader.download(base + "/big.png?token=" + TOKEN))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.RESPONSE_TOO_LARGE));
        assertThat(tempFileCount()).as("超限临时文件已删除").isZero();
    }

    @Test
    @DisplayName("chunked/无 Content-Length 实际流超限 → 流式中止（Content-Length 预检无法拦截）")
    void chunkedStreamOverLimit() throws Exception {
        startServer("/chunked", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, 0); // 0 = chunked，无 Content-Length
            try (OutputStream os = exchange.getResponseBody()) {
                for (int i = 0; i < 64; i++) {
                    os.write(new byte[1024]); // 共 64KB > 1KB 上限
                }
            }
        });
        assertThatThrownBy(() -> downloader.download(base + "/chunked"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.RESPONSE_TOO_LARGE));
        assertThat(tempFileCount()).isZero();
    }

    // ── 状态与超时 ──

    @Test
    @DisplayName("非 2xx → HTTP_STATUS，body 不落盘")
    void non2xxRejected() throws Exception {
        startServer("/missing.png", ex -> writeBody(ex, 404, "not found body".getBytes(), "text/plain"));
        assertThatThrownBy(() -> downloader.download(base + "/missing.png"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.HTTP_STATUS))
                .hasMessageContaining("404")
                .hasMessageNotContaining("not found body");
        assertThat(tempFileCount()).isZero();
    }

    @Test
    @DisplayName("请求超时 → TIMEOUT（挂起响应超过 request timeout）")
    void requestTimeout() throws Exception {
        // 专用 downloader：请求超时 1 秒（有界等待）
        RemoteFetchProperties props = new RemoteFetchProperties(26_214_400L, 5, 1, 5, "127.0.0.1");
        downloader = new RemoteArtifactDownloader(props, new RemoteArtifactFetchPolicy(props), temporaryFiles);
        startServer("/slow", exchange -> {
            try {
                Thread.sleep(5000); // 挂起超过 1s 请求超时；exchange 由 stop(0) 收敛
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> downloader.download(base + "/slow"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.TIMEOUT));
        assertThat(System.currentTimeMillis() - start)
                .as("有界失败（<10s，不依赖固定 sleep 猜时序）").isLessThan(10_000);
        assertThat(tempFileCount()).isZero();
    }

    @Test
    @DisplayName("持续小流量响应也受整体响应时间限制，失败后零残留")
    void slowTrickleStillExceedsWholeResponseBudget() throws Exception {
        RemoteFetchProperties props = new RemoteFetchProperties(1024L, 5, 1, 5, "127.0.0.1");
        downloader = new RemoteArtifactDownloader(props, new RemoteArtifactFetchPolicy(props), temporaryFiles);
        startServer("/trickle", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                for (int i = 0; i < 30; i++) {
                    body.write('x'); body.flush();
                    try { Thread.sleep(100); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
            }
        });
        assertThatThrownBy(() -> downloader.download(base + "/trickle"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code()).isEqualTo(RemoteFetchException.Code.TIMEOUT));
        assertThat(tempFileCount()).isZero();
    }

    @Test
    void interruptedDownloadDoesNotConnectOrClearInterrupt() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        startServer("/cover", exchange -> { requests.incrementAndGet(); writeBody(exchange, 200, BODY, "image/png"); });
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> downloader.download(base + "/cover"))
                    .isInstanceOf(RemoteFetchException.class).hasMessageContaining("中止");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(requests.get()).isZero();
        } finally { Thread.interrupted(); }
        assertThat(tempFileCount()).isZero();
    }

    @Test
    @DisplayName("服务器拒绝连接 → DOWNLOAD_FAILED")
    void connectionRefused() throws Exception {
        // 绑定后立刻关闭的端口 → 连接被拒
        assertThatThrownBy(() -> downloader.download("http://127.0.0.1:1/x"))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> assertThat(((RemoteFetchException) e).code())
                        .isEqualTo(RemoteFetchException.Code.DOWNLOAD_FAILED));
        assertThat(tempFileCount()).isZero();
    }

    // ── 脱敏 ──

    @Test
    @DisplayName("URL 带虚构 token：临时文件名、异常消息均无 token；失败路径零残留")
    void tokenNeverLeaks() throws Exception {
        startServer("/secret-cover.png", exchange -> {
            // 故意返回失败，触发异常路径
            writeBody(exchange, 500, "boom".getBytes(), "text/plain");
        });
        String url = base + "/secret-cover.png?user=me&token=" + TOKEN;
        assertThatThrownBy(() -> downloader.download(url))
                .isInstanceOf(RemoteFetchException.class)
                .satisfies(e -> {
                    String all = e.getMessage() + " " + e.toString();
                    assertThat(all).doesNotContain(TOKEN).doesNotContain("user=me").doesNotContain("/secret-cover.png");
                });
        assertThat(tempFileCount()).isZero();
        // 临时文件名本身不含 URL 成分（全部为 resource-随机名.tmp 形态）
        Path root = resourceRoot;
        if (Files.exists(root)) {
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                        .forEach(p -> assertThat(p.getFileName().toString())
                                .doesNotContain(TOKEN).doesNotContain("secret"));
            }
        }
    }

    @Test
    @DisplayName("成功下载的临时文件名不含 URL 的 query/token/路径片段")
    void successTempFileNameClean() throws Exception {
        startServer("/cover.png", ex -> writeBody(ex, 200, BODY, "image/png"));
        var result = downloader.download(base + "/cover.png?token=" + TOKEN + "&user=x");
        String name = result.tempFile().getFileName().toString();
        assertThat(name).startsWith("resource-").endsWith(".tmp");
        assertThat(name).doesNotContain(TOKEN).doesNotContain("cover").doesNotContain("?");
        downloader.deleteTempFile(result.tempFile());
    }

    @Test
    @DisplayName("临时文件只位于受控目录内（防路径穿越）")
    void tempFileConfined() throws Exception {
        startServer("/cover.png", ex -> writeBody(ex, 200, BODY, "image/png"));
        var result = downloader.download(base + "/cover.png");
        assertThat(result.tempFile().toRealPath().startsWith(resourceRoot.toRealPath()))
                .as("临时文件必须位于受控目录内").isTrue();
        downloader.deleteTempFile(result.tempFile());
    }

    @Test
    @DisplayName("清理接口拒绝删除下载器受控目录外的文件")
    void cleanupRejectsUnmanagedPath() throws Exception {
        Path unrelated = Files.createTempFile("remote-fetch-unrelated-", ".tmp");
        try {
            downloader.deleteTempFile(unrelated);
            assertThat(unrelated).exists();
        } finally {
            Files.deleteIfExists(unrelated);
        }
    }
}
