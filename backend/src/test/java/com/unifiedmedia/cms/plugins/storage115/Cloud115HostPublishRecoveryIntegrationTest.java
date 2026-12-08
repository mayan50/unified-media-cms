package com.unifiedmedia.cms.plugins.storage115;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.service.*;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/**
 * 宿主加载真实 storage-115 插件并走实际整理发布调用链（StorageAdapterRegistry → PluginStorageAdapter →
 * Cloud115Storage → VerifiedFilePublication → PostgreSQL）的四断点中断恢复集成回归。
 */
@SpringBootTest(classes = com.unifiedmedia.cms.UnifiedMediaCmsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = Cloud115HostPublishRecoveryIntegrationTest.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class Cloud115HostPublishRecoveryIntegrationTest {

    static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    static final String DB = "cloud115_pub_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    static final Path ROOT, PLUGINS;

    static {
        try {
            ROOT = Files.createTempDirectory("cms-115-pub-it-");
            PLUGINS = com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(Cloud115HostPublishRecoveryIntegrationTest::drop));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("cms.plugin.dir", () -> PLUGINS.toString());
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("cms.content.root", () -> ROOT.resolve("managed").toString());
        r.add("cms.resources.temporary-root", () -> ROOT.resolve("temporary").toString());
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.tools.root", () -> ROOT.resolve("tools").toString());
    }

    static void drop() {
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception ignored) {}
    }

    public static class Cleanup extends AbstractTestExecutionListener {
        public int getOrder() { return 2500; }
        public void afterTestClass(TestContext context) throws Exception {
            drop();
            try (var paths = Files.walk(ROOT)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    @Autowired StorageService storage;
    @Autowired StorageProviderRegistry providers;
    @Autowired StorageAdapterRegistry adapters;
    @Autowired VerifiedFilePublication publication;
    @Autowired SourceMovePublication sourceMovePublication;
    @Autowired AssetRepository assets;
    @Autowired AssetFileRepository assetFiles;
    @Autowired AssetContentVersionRepository contentVersions;
    @Autowired BookWorkMetadataRepository bookWorkMetadata;
    @Autowired MediaLibraryRepository libraries;
    @Autowired MediaLibraryDirectoryRepository libraryDirectories;
    @Autowired CollectionGroupRepository groups;
    @Autowired CollectionFileRepository collectionFiles;
    @Autowired com.unifiedmedia.cms.library.service.LibraryPublicationIndexer libraryIndexer;
    @Autowired com.unifiedmedia.cms.library.service.CollectionMetadataService collectionMetadata;
    @Autowired com.unifiedmedia.cms.library.service.LibraryDirectoryScanner directoryScanner;
    @Autowired com.unifiedmedia.cms.product.BookOriginalPublication bookOriginalPublication;
    @Autowired JdbcTemplate jdbc;

    static final String COOKIE = "UID=99001_A1_fixture; CID=fixture; SEID=fixture";
    static final ObjectMapper JSON = new ObjectMapper();

    record RemoteObj(String id, String parent, String name, boolean dir, byte[] bytes, String sha1) {}

    private final Map<String, RemoteObj> remoteFiles = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger(1000);
    private final AtomicInteger uploadCalls = new AtomicInteger();
    private final AtomicBoolean failUploadReplyAfterWrite = new AtomicBoolean();
    private final AtomicInteger failImmediateListAfterWrite = new AtomicInteger();
    private final AtomicBoolean failRename = new AtomicBoolean();
    private final AtomicBoolean failGetInfo = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicReference<String> failRenameToExactName = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<String> loseReplyAfterRenameToExactName = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<String> silentNoopRenameToExactName = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<Runnable> onStagedUpload = new java.util.concurrent.atomic.AtomicReference<>();

    static Object construct(Class<?> type, Class<?>[] paramTypes, Object... args) throws Exception {
        var ctor = type.getDeclaredConstructor(paramTypes);
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    static Object reply(ClassLoader loader, Object body) throws Exception {
        return construct(loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client$Reply"),
                new Class<?>[]{int.class, Map.class, byte[].class},
                200, Map.of(), JSON.writeValueAsBytes(body));
    }

    static String sha1(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private RemoteObj putRemote(String parent, String name, byte[] bytes) {
        String id = String.valueOf(seq.incrementAndGet());
        var obj = new RemoteObj(id, parent, name, false, bytes, sha1(bytes));
        remoteFiles.put(id, obj);
        return obj;
    }

    @BeforeEach
    void installControlled115Plugin() throws Exception {
        remoteFiles.clear();
        remoteFiles.put("20", new RemoteObj("20", "0", "作品", true, new byte[0], ""));
        uploadCalls.set(0);
        failUploadReplyAfterWrite.set(false);
        failImmediateListAfterWrite.set(0);
        failRename.set(false);
        failGetInfo.set(false);
        failRenameToExactName.set(null);
        loseReplyAfterRenameToExactName.set(null);
        silentNoopRenameToExactName.set(null);
        onStagedUpload.set(null);

        var original = providers.capture().get("CLOUD115");
        assertThat(original).isNotNull();
        var loader = original.plugin().getClass().getClassLoader();

        java.lang.reflect.InvocationHandler api = (proxy, method, args) -> {
            java.net.URI uri = (java.net.URI) args[1];
            String bodyStr = args[3] == null ? "" : (args[3] instanceof byte[] b ? new String(b, StandardCharsets.UTF_8) : args[3].toString());
            var params = parseParams(uri.getRawQuery(), bodyStr);
            String path = uri.getPath();

            if ("/files".equals(path)) {
                if (failImmediateListAfterWrite.getAndUpdate(v -> Math.max(0, v - 1)) > 0) {
                    throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                }
                String cid = params.getOrDefault("cid", "0");
                var data = remoteFiles.values().stream()
                        .filter(r -> cid.equals(r.parent()))
                        .map(r -> r.dir()
                                ? Map.<String, Object>of("cid", r.id(), "pid", r.parent(), "n", r.name())
                                : Map.<String, Object>of("fid", r.id(), "cid", r.parent(), "n", r.name(),
                                        "s", r.bytes().length, "sha", r.sha1(), "pc", "pc_" + r.id(), "t", 1700000000L))
                        .toList();
                return reply(loader, Map.of("state", true, "count", data.size(), "offset", 0,
                        "path", List.of(Map.of("cid", cid)), "data", data));
            }
            if ("/files/get_info".equals(path)) {
                if (failGetInfo.get()) {
                    throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                }
                String fid = params.get("file_id");
                var obj = remoteFiles.get(fid);
                if (obj == null) return reply(loader, Map.of("state", false, "errno", 20004));
                return reply(loader, Map.of("state", true, "data", List.of(Map.of(
                        "file_id", obj.id(), "file_name", obj.name(), "file_size", obj.bytes().length,
                        "parent_id", obj.parent(), "sha1", obj.sha1(), "pick_code", "pc_" + obj.id()))));
            }
            if ("/3.0/sampleinitupload.php".equals(path)) {
                String target = params.getOrDefault("target", "U_1_0");
                String pid = target.startsWith("U_1_") ? target.substring(4) : "0";
                return reply(loader, Map.of("state", true, "host", "https://oss.115.test", "object", "obj",
                        "policy", "pol", "accessid", "ak", "signature", "sig", "callback", "cb", "testParent", pid));
            }
            if ("/files/add".equals(path)) {
                String pid = params.getOrDefault("pid", "0");
                String cname = params.get("cname");
                String id = String.valueOf(seq.incrementAndGet());
                remoteFiles.put(id, new RemoteObj(id, pid, cname, true, new byte[0], ""));
                return reply(loader, Map.of("state", true, "cid", id, "cname", cname));
            }
            if ("/rb/delete".equals(path)) {
                String fid = params.get("fid");
                if (fid != null) remoteFiles.remove(fid);
                return reply(loader, Map.of("state", true));
            }
            if ("/files/download".equals(path)) {
                String pc = params.get("pickcode");
                var match = remoteFiles.values().stream()
                        .filter(r -> ("pc_" + r.id()).equals(pc)).findFirst().orElse(null);
                if (match == null) return reply(loader, Map.of("state", false, "errno", 20004));
                return reply(loader, Map.of("state", true, "file_url", "https://cdn.115cdn.net/" + match.id()));
            }
            if ("/files/batch_rename".equals(path)) {
                if (failRename.get()) {
                    throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                }
                for (var entry : params.entrySet()) {
                    if (entry.getKey().startsWith("files_new_name[") && entry.getKey().endsWith("]")) {
                        String fid = entry.getKey().substring("files_new_name[".length(), entry.getKey().length() - 1);
                        String newName = entry.getValue();
                        if (newName.equals(failRenameToExactName.get()) && remoteFiles.get(fid) != null
                                && remoteFiles.get(fid).name().startsWith(".umc-replace-")) {
                            throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                        }
                        var old = remoteFiles.get(fid);
                        if (old == null) return reply(loader, Map.of("state", false, "errno", 20004));
                        if (newName.equals(silentNoopRenameToExactName.get()) && old.name().startsWith(".umc-replace-")) {
                            // 模拟服务端返回成功但未真正改名：最终名查不到、暂存对象仍保持 .umc-replace-*
                            return reply(loader, Map.of("state", true));
                        }
                        remoteFiles.put(fid, new RemoteObj(old.id(), old.parent(), newName, old.dir(), old.bytes(), old.sha1()));
                        if (newName.equals(loseReplyAfterRenameToExactName.get()) && old.name().startsWith(".umc-replace-")) {
                            loseReplyAfterRenameToExactName.set(null);
                            throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                        }
                    }
                }
                return reply(loader, Map.of("state", true));
            }
            throw new AssertionError("Unexpected controlled 115 endpoint: " + path);
        };

        Class<?> transport = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client$Transport");
        Class<?> client = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Client");
        Class<?> requests = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.AccountRequests");
        Class<?> runtime = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Runtime");
        Class<?> download = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Download$Downloader");
        Class<?> uploader = loader.loadClass("com.unifiedmedia.cms.plugins.storage115.Cloud115Upload$Uploader");
        Class<?> provider = original.plugin().getClass();

        Object transportProxy = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{transport}, api);
        Object http = construct(client, new Class<?>[]{transport}, transportProxy);
        Object queue = construct(requests, new Class<?>[]{Clock.class, Duration.class}, Clock.systemUTC(), Duration.ZERO);
        Object state = construct(runtime, new Class<?>[]{client, requests}, http, queue);
        Object downloaderProxy = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{download},
                (p, m, a) -> {
                    java.net.URI u = (java.net.URI) a[0];
                    Path dst = (Path) a[2];
                    String fid = u.getPath().substring(u.getPath().lastIndexOf('/') + 1);
                    var obj = remoteFiles.get(fid);
                    if (obj == null) throw new StorageProviderException(StorageProviderException.Code.NOT_FOUND);
                    Files.write(dst, obj.bytes());
                    return null;
                });
        Object uploaderProxy = java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{uploader}, (p, m, a) -> {
            var policy = (com.fasterxml.jackson.databind.JsonNode) a[0];
            Path localFile = (Path) a[1];
            String uploadName = (String) a[2];
            uploadCalls.incrementAndGet();
            var created = putRemote(policy.path("testParent").asText("0"), uploadName, Files.readAllBytes(localFile));
            if (uploadName.contains(".umc-replace-")) {
                Runnable hook = onStagedUpload.getAndSet(null);
                if (hook != null) hook.run();
            }
            if (failUploadReplyAfterWrite.get()) {
                failImmediateListAfterWrite.set(2);
                throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
            }
            return JSON.valueToTree(Map.of("state", true, "data", Map.of("file_id", created.id())));
        });

        var driver = (StorageProviderPlugin) construct(provider, new Class<?>[]{runtime, download, uploader},
                state, downloaderProxy, uploaderProxy);
        var extensions = new ArrayList<>(providers.capture().values());
        extensions.removeIf(e -> e.definition().type().equals("CLOUD115"));
        extensions.add(new StorageProviderRegistry.Extension(original.pluginId(), original.version(), driver, driver.definition()));
        providers.replaceAll(extensions);
    }

    private static Map<String, String> parseParams(String query, String formBody) {
        var map = new LinkedHashMap<String, String>();
        for (String src : List.of(query == null ? "" : query, formBody == null ? "" : formBody)) {
            if (src.isBlank()) continue;
            for (String part : src.split("&")) {
                var kv = part.split("=", 2);
                String k = java.net.URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
                String v = kv.length > 1 ? java.net.URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
                map.put(k, v);
            }
        }
        return map;
    }

    private StorageNode create115Node(String name) {
        return storage.createNode(name, "CLOUD115", Map.of("accountId", "99001"),
                Map.of("cookie", new SecretFieldUpdate(SecretUpdateAction.REPLACE, COOKIE)), false, false);
    }

    private Asset createAsset(String title) {
        return assets.saveAndFlush(Asset.builder()
                .title(title).mediaType("BOOK").build());
    }

    private VfsSaveCommand sandboxCmd(Path file, String fileName) {
        return VfsSaveCommand.fromSandbox(file.toFile(), MediaCategory.BOOK,
                AssetRole.ORIGINAL_SOURCE, TargetEntityType.ASSET_FILE, fileName);
    }

    private PublicationOwner ownerOf(Asset asset) {
        return new PublicationOwner(asset.getId(), null, null, null, Set.of());
    }

    private PublicationRecordWriter recordWriter(StorageNode node, Asset asset) {
        return (cmd, vfsFile, owner) -> assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset.getId()).storageNodeId(node.getId()).remotePath(vfsFile.getRemotePath())
                .fileName(vfsFile.getFileName()).fileSize(vfsFile.getSize()).contentHash(vfsFile.getContentHash())
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", cmd.targetRole().name())).build());
    }

    @Test
    void hostPluginPublishRecoversAcrossAllFourBreakpoints() throws Exception {
        var node = create115Node("115-host-recovery-node");
        assertThat(adapters.getAdapter("CLOUD115").getClass().getSimpleName()).isEqualTo("PluginStorageAdapter");

        // ── 断点 1：上传成功，但回执在对象 ID 落库前丢失 ──
        Path file1 = Files.writeString(ROOT.resolve("bp1.txt"), "断点一：服务端写入成功但丢失回执。");
        var asset1 = createAsset("断点一作品");
        var cmd1 = sandboxCmd(file1, "断点一.txt");
        failUploadReplyAfterWrite.set(true);
        assertThatThrownBy(() -> publication.publishFile(cmd1, node, "/20/断点一.txt",
                ownerOf(asset1), recordWriter(node, asset1)))
                .isInstanceOf(PublicationStageException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND NOT publication_locator_confirmed",
                Long.class, asset1.getId())).isEqualTo(1L);

        failUploadReplyAfterWrite.set(false);
        var res1 = publication.publishFile(cmd1, node, "/20/断点一.txt",
                ownerOf(asset1), recordWriter(node, asset1));
        assertThat(uploadCalls.get()).isEqualTo(1);
        String fid1 = res1.getRemotePath().substring(res1.getRemotePath().lastIndexOf('/') + 1);
        assertThat(remoteFiles.get(fid1).name()).isEqualTo("断点一.txt");
        assertThat(assetFiles.findByAssetId(asset1.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='RETAINED' AND publication_locator_confirmed",
                Long.class, asset1.getId())).isEqualTo(1L);

        // ── 断点 2：对象 ID 已落库，但改名失败 ──
        uploadCalls.set(0);
        Path file2 = Files.writeString(ROOT.resolve("bp2.txt"), "断点二：对象ID已保存但改名失败。");
        var asset2 = createAsset("断点二作品");
        var cmd2 = sandboxCmd(file2, "断点二.txt");
        failRename.set(true);
        assertThatThrownBy(() -> publication.publishFile(cmd2, node, "/20/断点二.txt",
                ownerOf(asset2), recordWriter(node, asset2)))
                .isInstanceOf(PublicationStageException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        String persistedLocator2 = jdbc.queryForObject(
                "SELECT file_path FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND publication_locator_confirmed",
                String.class, asset2.getId());
        String fid2 = persistedLocator2.substring(persistedLocator2.lastIndexOf('/') + 1);
        assertThat(remoteFiles.get(fid2).name()).startsWith(".umc-").endsWith("-断点二.txt");

        failRename.set(false);
        var res2 = publication.publishFile(cmd2, node, "/20/断点二.txt",
                ownerOf(asset2), recordWriter(node, asset2));
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(res2.getRemotePath()).isEqualTo(persistedLocator2);
        assertThat(remoteFiles.get(fid2).name()).isEqualTo("断点二.txt");
        assertThat(assetFiles.findByAssetId(asset2.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='RETAINED'",
                Long.class, asset2.getId())).isEqualTo(1L);

        // ── 断点 3：改名已经成功，但登记失败 ──
        uploadCalls.set(0);
        Path file3 = Files.writeString(ROOT.resolve("bp3.txt"), "断点三：改名已成功但数据库登记失败。");
        var asset3 = createAsset("断点三作品");
        var cmd3 = sandboxCmd(file3, "断点三.txt");
        assertThatThrownBy(() -> publication.publishFile(cmd3, node, "/20/断点三.txt",
                ownerOf(asset3),
                (c, v, o) -> { throw new IllegalStateException("模拟登记阶段失败"); }))
                .hasMessageContaining("模拟登记阶段失败");
        assertThat(uploadCalls.get()).isEqualTo(1);
        String persistedLocator3 = jdbc.queryForObject(
                "SELECT file_path FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND publication_locator_confirmed",
                String.class, asset3.getId());
        String fid3 = persistedLocator3.substring(persistedLocator3.lastIndexOf('/') + 1);
        assertThat(remoteFiles.get(fid3).name()).isEqualTo("断点三.txt");

        var res3 = publication.publishFile(cmd3, node, "/20/断点三.txt",
                ownerOf(asset3), recordWriter(node, asset3));
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(res3.getRemotePath()).isEqualTo(persistedLocator3);
        assertThat(assetFiles.findByAssetId(asset3.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='RETAINED'",
                Long.class, asset3.getId())).isEqualTo(1L);

        // ── 断点 4：最终名被另一对象占用（含同名同内容），必须保护双方文件 ──
        uploadCalls.set(0);
        byte[] sharedBytes = "断点四：同名同内容冲突保护。".getBytes(StandardCharsets.UTF_8);
        Path file4 = Files.write(ROOT.resolve("bp4.txt"), sharedBytes);
        var asset4 = createAsset("断点四作品");
        var cmd4 = sandboxCmd(file4, "断点四.txt");
        // 先让对象 ID 落库、改名失败，随后外部操作写入同名同内容文件占用最终名
        failRename.set(true);
        assertThatThrownBy(() -> publication.publishFile(cmd4, node, "/20/断点四.txt",
                ownerOf(asset4), recordWriter(node, asset4)))
                .isInstanceOf(PublicationStageException.class);
        failRename.set(false);
        String stagedLocator4 = jdbc.queryForObject(
                "SELECT file_path FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND publication_locator_confirmed",
                String.class, asset4.getId());
        String stagedFid4 = stagedLocator4.substring(stagedLocator4.lastIndexOf('/') + 1);
        var externalObj = putRemote("20", "断点四.txt", sharedBytes);

        assertThatThrownBy(() -> publication.publishFile(cmd4, node, "/20/断点四.txt",
                ownerOf(asset4), recordWriter(node, asset4)))
                .isInstanceOf(VerifiedFilePublication.ExistingTargetProtectedException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(remoteFiles.get(externalObj.id()).name()).isEqualTo("断点四.txt");
        assertThat(remoteFiles.get(stagedFid4).name()).startsWith(".umc-").endsWith("-断点四.txt");
        assertThat(assetFiles.findByAssetId(asset4.getId())).isEmpty();
    }

    @Test
    void host115OverwriteRecoversFromRenameFailureLostResponseAndTargetChange() throws Exception {
        var node = create115Node("115-safe-overwrite-node");
        var localNode = storage.createNode("local-src-for-move", "LOCAL",
                Map.of(), Map.of(), false, false);

        // ── 场景 1（COPY）：先上传核验暂存并记录定位，再删已授权旧目标；删旧后改名失败，重试接续同一新对象（零重传、零 .umc-backup-*、只登记一次） ──
        var oldObj1 = putRemote("20", "覆盖一.txt", "旧目标内容-1".getBytes(StandardCharsets.UTF_8));
        Path newFile1 = Files.writeString(ROOT.resolve("ow1.txt"), "新目标内容-覆盖一-更长");
        var asset1 = createAsset("覆盖一");
        var cmd1 = sandboxCmd(newFile1, "覆盖一.txt");
        var owner1 = ownerOf(asset1).withConflict(TargetConflictPolicy.OVERWRITE, null);

        failRenameToExactName.set("覆盖一.txt");
        assertThatThrownBy(() -> publication.publishFile(cmd1, node, "/20/覆盖一.txt", owner1, recordWriter(node, asset1)))
                .isInstanceOf(PublicationStageException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(remoteFiles.get(oldObj1.id())).isNull(); // 已授权丢弃旧目标已删除，不生成 .umc-backup-*
        assertThat(remoteFiles.values().stream().map(RemoteObj::name).toList())
                .noneMatch(n -> n.startsWith(".umc-backup-"))
                .anyMatch(n -> n.startsWith(".umc-replace-") && n.endsWith("-覆盖一.txt"));
        assertThat(assetFiles.findByAssetId(asset1.getId())).isEmpty();

        // 放开改名重试：经 tryCompleteInterruptedSwap 接续同一已核验暂存对象（uploadCalls 保持 1），仅登记 1 条
        failRenameToExactName.set(null);
        var res1 = publication.publishFile(cmd1, node, "/20/覆盖一.txt", owner1, recordWriter(node, asset1));
        assertThat(uploadCalls.get()).isEqualTo(1);
        String newFid1 = res1.getRemotePath().substring(res1.getRemotePath().lastIndexOf('/') + 1);
        assertThat(newFid1).isNotEqualTo(oldObj1.id());
        assertThat(remoteFiles.get(newFid1).name()).isEqualTo("覆盖一.txt");
        assertThat(remoteFiles.values().stream().map(RemoteObj::name).toList())
                .noneMatch(n -> n.startsWith(".umc-backup-") || n.startsWith(".umc-replace-"));
        assertThat(assetFiles.findByAssetId(asset1.getId())).hasSize(1);

        // ── 场景 2（COPY）：删旧后改名已在服务端成功但响应丢失 → 直接探测落地，零重传、仅登记 1 条 ──
        uploadCalls.set(0);
        var oldObj2 = putRemote("20", "覆盖二.txt", "旧目标内容-2".getBytes(StandardCharsets.UTF_8));
        Path newFile2 = Files.writeString(ROOT.resolve("ow2.txt"), "新目标内容-覆盖二");
        var asset2 = createAsset("覆盖二");
        var cmd2 = sandboxCmd(newFile2, "覆盖二.txt");
        var owner2 = ownerOf(asset2).withConflict(TargetConflictPolicy.OVERWRITE, null);

        loseReplyAfterRenameToExactName.set("覆盖二.txt");
        var res2 = publication.publishFile(cmd2, node, "/20/覆盖二.txt", owner2, recordWriter(node, asset2));
        assertThat(uploadCalls.get()).isEqualTo(1);
        String newFid2 = res2.getRemotePath().substring(res2.getRemotePath().lastIndexOf('/') + 1);
        assertThat(remoteFiles.get(newFid2).name()).isEqualTo("覆盖二.txt");
        assertThat(remoteFiles.get(oldObj2.id())).isNull();
        assertThat(assetFiles.findByAssetId(asset2.getId())).hasSize(1);

        // ── 场景 3（MOVE）：人工确认后复核目标对象 ID（同大小、同修改时间的不同对象 ID 必须重新询问）+ 删旧后改名失败保源并零重传接续 ──
        uploadCalls.set(0);
        byte[] oldBytes3 = "旧移动目标-AA".getBytes(StandardCharsets.UTF_8);
        byte[] swappedSameSizeBytes3 = "新外部对象-BB".getBytes(StandardCharsets.UTF_8);
        assertThat(swappedSameSizeBytes3.length).isEqualTo(oldBytes3.length); // 刻意等长且同一修改时间 1700000000L
        var oldObj3 = putRemote("20", "移动覆盖.txt", oldBytes3);
        Path moveSrc = Files.writeString(ROOT.resolve("move-src.txt"), "新移动源文件-正文");
        var asset3 = createAsset("移动覆盖");
        var moveCmd = VfsSaveCommand.fromUri("local://" + localNode.getId() + "/" + moveSrc,
                MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE, TargetEntityType.ASSET_FILE, "移动覆盖.txt", SourceFileAction.MOVE);

        // 先走真实 ASK 拿到 oldObj3 的权威快照（含对象 ID /20/<oldObj3.id>）
        var askOwner3 = ownerOf(asset3).withConflict(TargetConflictPolicy.ASK, null);
        TargetConflictPendingException.ConflictSnapshot confirmedSnap3 = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> sourceMovePublication.publishFileDeferredResult(moveCmd, node, "/20/移动覆盖.txt", askOwner3, recordWriter(node, asset3)),
                TargetConflictPendingException.class).snapshot();
        assertThat(confirmedSnap3.canonicalDestination()).isEqualTo("/20/" + oldObj3.id());
        assertThat(confirmedSnap3.existingSize()).isEqualTo(oldBytes3.length);

        // 3A：将目标替换为另一个对象 ID（大小与修改时间完全一致！）→ 必须拒绝旧确认、重新抛出 ASK，且零上传、不动新对象、保留源文件
        remoteFiles.remove(oldObj3.id());
        var swappedObj3 = putRemote("20", "移动覆盖.txt", swappedSameSizeBytes3);
        assertThat(swappedObj3.id()).isNotEqualTo(oldObj3.id());
        var staleMoveOwner3 = ownerOf(asset3).withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.OVERWRITE, confirmedSnap3);
        TargetConflictPendingException.ConflictSnapshot freshSnap3 = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> sourceMovePublication.publishFileDeferredResult(moveCmd, node, "/20/移动覆盖.txt", staleMoveOwner3, recordWriter(node, asset3)),
                TargetConflictPendingException.class).snapshot();
        assertThat(freshSnap3.canonicalDestination()).isEqualTo("/20/" + swappedObj3.id());
        assertThat(uploadCalls.get()).isZero();
        assertThat(remoteFiles.get(swappedObj3.id())).isNotNull();
        assertThat(Files.exists(moveSrc)).isTrue();

        // 3B：用户基于新快照确认覆盖 swappedObj3，删旧后改名失败 → 源文件完好；放开改名重试接续同一新对象零重传落地
        var confirmedMoveOwner3 = ownerOf(asset3).withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.OVERWRITE, freshSnap3);
        failRenameToExactName.set("移动覆盖.txt");
        assertThatThrownBy(() -> sourceMovePublication.publishFileDeferredResult(
                moveCmd, node, "/20/移动覆盖.txt", confirmedMoveOwner3, recordWriter(node, asset3)))
                .isInstanceOf(RuntimeException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(Files.exists(moveSrc)).isTrue(); // MOVE 失败源文件完好
        assertThat(remoteFiles.get(swappedObj3.id())).isNull(); // 已授权目标已删，无 .umc-backup-*
        assertThat(remoteFiles.values().stream().map(RemoteObj::name).toList()).noneMatch(n -> n.startsWith(".umc-backup-"));

        failRenameToExactName.set(null);
        var moveRes3 = sourceMovePublication.publishFileDeferredResult(
                moveCmd, node, "/20/移动覆盖.txt", confirmedMoveOwner3, recordWriter(node, asset3));
        assertThat(uploadCalls.get()).isEqualTo(1); // 零重传
        assertThat(moveRes3.destination()).matches("/20/[0-9]+");
        assertThat(assetFiles.findByAssetId(asset3.getId())).hasSize(1);
        assertThat(Files.exists(moveSrc)).isTrue(); // 仍等待 completeSourceCleanup 才清理
    }

    @Test
    void host115RecoveryBindsTargetDirectoryAndFinalFileNameAcrossTwoDirectories() throws Exception {
        var node = create115Node("115-dual-dir-isolation-node");
        String dirAId = String.valueOf(seq.incrementAndGet());
        String dirBId = String.valueOf(seq.incrementAndGet());
        remoteFiles.put(dirAId, new RemoteObj(dirAId, "20", "目录甲", true, new byte[0], ""));
        remoteFiles.put(dirBId, new RemoteObj(dirBId, "20", "目录乙", true, new byte[0], ""));

        var oldInA = putRemote(dirAId, "双目录.txt", "目录甲旧版本".getBytes(StandardCharsets.UTF_8));
        var oldInB = putRemote(dirBId, "双目录.txt", "目录乙旧版本".getBytes(StandardCharsets.UTF_8));

        Path bookFile = Files.writeString(ROOT.resolve("dual-dir-book.txt"), "同一本书正文内容-双目录隔离验证");
        var asset = createAsset("双目录");
        var cmd = sandboxCmd(bookFile, "双目录.txt");
        var owner = ownerOf(asset).withConflict(TargetConflictPolicy.OVERWRITE, null);

        // 1) 先整理到 /20/目录甲/双目录.txt：上传暂存并删旧后，在改名处中断（留下目录甲的 PENDING 中断记录）
        failRenameToExactName.set("双目录.txt");
        assertThatThrownBy(() -> publication.publishFile(cmd, node, "/20/目录甲/双目录.txt", owner, recordWriter(node, asset)))
                .isInstanceOf(PublicationStageException.class);
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(remoteFiles.get(oldInA.id())).isNull();
        var stagedInA = remoteFiles.values().stream()
                .filter(r -> dirAId.equals(r.parent()) && r.name().startsWith(".umc-replace-"))
                .findFirst().orElseThrow();

        // 2) 同一本书整理到同一网盘节点的另一目录 /20/目录乙/双目录.txt：绝不能接错目录甲的中断记录！
        failRenameToExactName.set(null);
        var resB = publication.publishFile(cmd, node, "/20/目录乙/双目录.txt", owner, recordWriter(node, asset));
        assertThat(uploadCalls.get()).isEqualTo(2); // 必须在目录乙独立上传，绝不误用目录甲的暂存对象
        assertThat(resB.getRemotePath()).startsWith("/20/" + dirBId + "/");
        String fidB = resB.getRemotePath().substring(resB.getRemotePath().lastIndexOf('/') + 1);
        assertThat(fidB).isNotEqualTo(stagedInA.id());
        assertThat(remoteFiles.get(fidB).parent()).isEqualTo(dirBId);
        assertThat(remoteFiles.get(fidB).name()).isEqualTo("双目录.txt");
        assertThat(remoteFiles.get(oldInB.id())).isNull();
        // 目录甲的暂存对象仍原封不动留在目录甲内
        assertThat(remoteFiles.get(stagedInA.id())).isNotNull();
        assertThat(remoteFiles.get(stagedInA.id()).parent()).isEqualTo(dirAId);
        assertThat(remoteFiles.get(stagedInA.id()).name()).startsWith(".umc-replace-");

        // 3) 再重试目录甲 /20/目录甲/双目录.txt：精准接续目录甲自己的暂存对象（零重传，uploadCalls 保持 2）
        var resA = publication.publishFile(cmd, node, "/20/目录甲/双目录.txt", owner, recordWriter(node, asset));
        assertThat(uploadCalls.get()).isEqualTo(2);
        assertThat(resA.getRemotePath()).isEqualTo("/20/" + dirAId + "/" + stagedInA.id());
        assertThat(remoteFiles.get(stagedInA.id()).name()).isEqualTo("双目录.txt");
        assertThat(remoteFiles.get(fidB).name()).isEqualTo("双目录.txt");
    }

    @Test
    void host115AutoOverwriteMidUploadTargetSwapNeverDeletesNewFile() throws Exception {
        var node = create115Node("115-mid-upload-swap-node");
        var localNode = storage.createNode("local-src-mid-swap", "LOCAL", Map.of(), Map.of(), false, false);

        // ── 1A（COPY + 自动 OVERWRITE）：暂存上传期间目标被换掉 → 绝不用旧判断删新对象，转待确认；确认后复用已上传暂存零重传完成 ──
        var oldA = putRemote("20", "自动覆盖甲.txt", "旧自动目标-1".getBytes(StandardCharsets.UTF_8));
        Path inputA = Files.writeString(ROOT.resolve("auto-ow-a.txt"), "自动覆盖新正文-A");
        var assetA = createAsset("自动覆盖甲");
        var cmdA = sandboxCmd(inputA, "自动覆盖甲.txt");
        var ownerA = ownerOf(assetA).withConflict(TargetConflictPolicy.OVERWRITE, null);

        var swappedRefA = new java.util.concurrent.atomic.AtomicReference<RemoteObj>();
        onStagedUpload.set(() -> {
            remoteFiles.remove(oldA.id());
            swappedRefA.set(putRemote("20", "自动覆盖甲.txt", "上传期间用户自放新文件-A".getBytes(StandardCharsets.UTF_8)));
        });

        TargetConflictPendingException.ConflictSnapshot reaskSnapA = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> publication.publishFile(cmdA, node, "/20/自动覆盖甲.txt", ownerA, recordWriter(node, assetA)),
                TargetConflictPendingException.class).snapshot();
        RemoteObj newUserObjA = swappedRefA.get();
        assertThat(newUserObjA).isNotNull();
        assertThat(reaskSnapA.canonicalDestination()).isEqualTo("/20/" + newUserObjA.id());
        assertThat(remoteFiles.get(newUserObjA.id())).isNotNull(); // 新出现的文件未被旧判断误删！
        assertThat(remoteFiles.get(newUserObjA.id()).name()).isEqualTo("自动覆盖甲.txt");
        assertThat(assetFiles.findByAssetId(assetA.getId())).isEmpty();
        assertThat(uploadCalls.get()).isEqualTo(1);

        // 用户确认覆盖该新对象后，重试直接复用已上传核验的暂存对象（uploadCalls 保持 1），只登记一次
        var confirmedOwnerA = ownerOf(assetA).withConflict(TargetConflictPolicy.ASK, TargetConflictChoice.OVERWRITE, reaskSnapA);
        var resA = publication.publishFile(cmdA, node, "/20/自动覆盖甲.txt", confirmedOwnerA, recordWriter(node, assetA));
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(remoteFiles.get(newUserObjA.id())).isNull();
        assertThat(assetFiles.findByAssetId(assetA.getId())).hasSize(1);
        assertThat(resA.getRemotePath()).matches("/20/[0-9]+");

        // ── 1B（COPY + 自动 LARGER）：暂存上传期间目标被换成更大的文件 → 按 LARGER 重新判断为 SKIP，不删新文件、零登记 ──
        uploadCalls.set(0);
        var oldSmall = putRemote("20", "自动大文件.txt", "小旧".getBytes(StandardCharsets.UTF_8));
        Path inputMid = Files.writeString(ROOT.resolve("auto-larger.txt"), "中等长度的新输入内容-30字节左右");
        var assetB = createAsset("自动大文件");
        var cmdB = sandboxCmd(inputMid, "自动大文件.txt");
        var ownerB = ownerOf(assetB).withConflict(TargetConflictPolicy.LARGER, null);

        var swappedRefB = new java.util.concurrent.atomic.AtomicReference<RemoteObj>();
        onStagedUpload.set(() -> {
            remoteFiles.remove(oldSmall.id());
            swappedRefB.set(putRemote("20", "自动大文件.txt",
                    "上传期间新出现的更大用户文件内容-远大于本次输入字节数-绝对不能被旧判断误删-1234567890".getBytes(StandardCharsets.UTF_8)));
        });

        assertThatThrownBy(() -> publication.publishFile(cmdB, node, "/20/自动大文件.txt", ownerB, recordWriter(node, assetB)))
                .isInstanceOf(TargetConflictSkippedException.class);
        assertThat(remoteFiles.get(swappedRefB.get().id())).isNotNull(); // 新出现的更大文件安然无恙
        assertThat(assetFiles.findByAssetId(assetB.getId())).isEmpty();

        // ── 1C（MOVE + 自动 OVERWRITE）：暂存上传期间目标被换掉 → 不删新文件、保留源文件、转待确认 ──
        uploadCalls.set(0);
        var oldMove = putRemote("20", "移动自动覆盖.txt", "旧移动自动目标".getBytes(StandardCharsets.UTF_8));
        Path moveSrc = Files.writeString(ROOT.resolve("auto-move-src.txt"), "移动自动覆盖新正文");
        var assetC = createAsset("移动自动覆盖");
        var moveCmd = VfsSaveCommand.fromUri("local://" + localNode.getId() + "/" + moveSrc,
                MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE, TargetEntityType.ASSET_FILE, "移动自动覆盖.txt", SourceFileAction.MOVE);
        var moveOwner = ownerOf(assetC).withConflict(TargetConflictPolicy.OVERWRITE, null);

        var swappedRefC = new java.util.concurrent.atomic.AtomicReference<RemoteObj>();
        onStagedUpload.set(() -> {
            remoteFiles.remove(oldMove.id());
            swappedRefC.set(putRemote("20", "移动自动覆盖.txt", "移动上传期间新出现的用户文件".getBytes(StandardCharsets.UTF_8)));
        });

        TargetConflictPendingException.ConflictSnapshot moveReaskSnap = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> sourceMovePublication.publishFileDeferredResult(moveCmd, node, "/20/移动自动覆盖.txt", moveOwner, recordWriter(node, assetC)),
                TargetConflictPendingException.class).snapshot();
        assertThat(moveReaskSnap.canonicalDestination()).isEqualTo("/20/" + swappedRefC.get().id());
        assertThat(remoteFiles.get(swappedRefC.get().id())).isNotNull();
        assertThat(Files.exists(moveSrc)).isTrue();
        assertThat(assetFiles.findByAssetId(assetC.getId())).isEmpty();
    }

    @Test
    void host115SilentNoopRenameKeepsPendingWithZeroRegistrationAndRetriesOnce() throws Exception {
        var node = create115Node("115-noop-rename-node");
        var oldObj = putRemote("20", "假成功改名.txt", "旧目标内容".getBytes(StandardCharsets.UTF_8));
        Path newFile = Files.writeString(ROOT.resolve("noop-rename.txt"), "改名返回成功但最终名未落地的验证正文");
        var asset = createAsset("假成功改名");
        var cmd = sandboxCmd(newFile, "假成功改名.txt");
        var owner = ownerOf(asset).withConflict(TargetConflictPolicy.OVERWRITE, null);

        // 1) 模拟 115 /files/batch_rename 返回 state=true，但最终名实际查不到、暂存 .umc-replace-* 仍在
        silentNoopRenameToExactName.set("假成功改名.txt");
        assertThatThrownBy(() -> publication.publishFile(cmd, node, "/20/假成功改名.txt", owner, recordWriter(node, asset)))
                .isInstanceOf(PublicationStageException.class)
                .hasMessageContaining("最终文件名");
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(remoteFiles.get(oldObj.id())).isNull();
        var stagedObj = remoteFiles.values().stream()
                .filter(r -> "20".equals(r.parent()) && r.name().startsWith(".umc-replace-") && r.name().endsWith("-假成功改名.txt"))
                .findFirst().orElseThrow();
        assertThat(assetFiles.findByAssetId(asset.getId())).isEmpty(); // 最终名未核验到，严禁登记！

        // 2) 重试（恢复正常改名）：复用同一暂存对象（uploadCalls 保持 1），核验到最终名指向该对象后只登记 1 次
        silentNoopRenameToExactName.set(null);
        var res = publication.publishFile(cmd, node, "/20/假成功改名.txt", owner, recordWriter(node, asset));
        assertThat(uploadCalls.get()).isEqualTo(1);
        assertThat(res.getRemotePath()).isEqualTo("/20/" + stagedObj.id());
        assertThat(remoteFiles.get(stagedObj.id()).name()).isEqualTo("假成功改名.txt");
        assertThat(remoteFiles.values().stream().map(RemoteObj::name).toList())
                .noneMatch(n -> n.startsWith(".umc-replace-"));
        assertThat(assetFiles.findByAssetId(asset.getId())).hasSize(1);
    }

    @Test
    void host115NewSidecarOrganizeScanRescanDeduplicatesAcrossNumericAndReadablePaths() throws Exception {
        var node = create115Node("115-sidecar-rescan-node");
        Path metaRoot = Files.createDirectories(ROOT.resolve("115-lib-meta"));
        var localMetaNode = storage.createNode("local-meta-115", "LOCAL",
                Map.of(), Map.of(), false, false);

        // 115 库目录用数字对象路径 /20（可读名「作品」），入库后作品路径为 /20/<dirId>/<fileId>，与伴生中的可读路径「三体/三体.txt」明确不同
        MediaLibrary lib = libraries.saveAndFlush(MediaLibrary.builder()
                .name("115测试库").allowedMediaTypes(List.of("BOOK")).displayOrder(1)
                .metadataRetention(com.unifiedmedia.cms.library.model.LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(localMetaNode.getId()).formalMetadataRoot(metaRoot.toString())
                .localMetadataRoot(metaRoot.toString()).build());
        MediaLibraryDirectory dir = libraryDirectories.saveAndFlush(MediaLibraryDirectory.builder()
                .libraryId(lib.getId()).storageNodeId(node.getId())
                .rootPath("/20").role("MEDIA_FORMAL").displayName("作品").build());

        Path srcBook = Files.writeString(ROOT.resolve("santi-115.txt"), "书名：三体\n作者：刘慈欣\n\n第一章 科学边界\n测试正文。");
        String sha256 = DigestUtil.computeContentHash(srcBook);
        var asset = createAsset("三体");
        // 1) 通过真实 115 插件发布原书到 /20/三体/三体.txt → 得到数字对象路径 /20/<dirId>/<fileId>
        var cmd = sandboxCmd(srcBook, "三体.txt");
        var published = publication.publishFile(cmd, node, "/20/三体/三体.txt", ownerOf(asset), recordWriter(node, asset));
        assertThat(published.getRemotePath()).matches("/20/[0-9]+/[0-9]+"); // 明确为数字路径，与「三体/三体.txt」完全不同
        var publishedFile = assetFiles.findByAssetId(asset.getId()).get(0);

        var workMeta = new BookWorkMetadata();
        workMeta.setAssetId(asset.getId());
        workMeta.setTitle("三体");
        workMeta.setAuthors(List.of("刘慈欣"));
        workMeta = bookWorkMetadata.saveAndFlush(workMeta);
        var version = contentVersions.saveAndFlush(AssetContentVersion.builder()
                .assetId(asset.getId()).documentFileId(publishedFile.getId())
                .contentHash(sha256).registrationHash(sha256)
                .registrationIdentity(Map.of("rawHash", sha256))
                .logicalName("三体.txt").sourceFormat("TXT").charsetName("UTF-8")
                .lineCount(4).nonWhitespaceCharCount(20)
                .chapterCatalog(com.unifiedmedia.cms.pipeline.payload.ChapterCatalog.of(sha256, List.of(), false))
                .metadata(workMeta).build());
        publishedFile.setContentVersionId(version.getId());
        assetFiles.saveAndFlush(publishedFile);
        asset.setSelectedContentVersionId(version.getId());
        assets.saveAndFlush(asset);

        // 2) 登记入库并同步三层新伴生（work.json + 三体.txt.json），再人工改名并锁字段
        var plan = new com.unifiedmedia.cms.product.BookTaskPublicationWorkflow.Plan(
                List.of(), com.unifiedmedia.cms.pipeline.core.PublicationPolicy.defaultPolicy(),
                node.getId(), "/20", Map.of(), "{{asset.title}}/{{material.fileName}}", SourceFileAction.COPY);
        UUID groupId = libraryIndexer.register(asset.getId(), version.getId(), plan).orElseThrow();
        assertThat(libraryIndexer.sync(groupId, version.getId())).isTrue();
        collectionMetadata.manualAdopt(groupId, Map.of("title", "三体·115人工精校", "publisher", "重庆出版社"), List.of("title", "publisher"));

        // 确认 115 远端写出的只有新三层伴生（work.json + 三体.txt.json），无 book.manifest.json
        assertThat(remoteFiles.values().stream().map(RemoteObj::name).toList())
                .contains("work.json", "三体.txt.json")
                .doesNotContain("book.manifest.json");

        // 3) 首次扫描 + 二次重扫：按规范数字对象地址 + 指纹命中既有版本组，绝不重复建作品或版本组，且人工资料与锁完整保留
        var scan1 = directoryScanner.scan(lib.getId(), dir.getId(), () -> {}, p -> {});
        assertThat(scan1.get("errors")).isEqualTo(List.of());
        assertThat(((Number) scan1.get("manifests")).intValue()).isEqualTo(1);
        assertThat(((Number) scan1.get("restored")).intValue()).isZero();
        assertThat(((Number) scan1.get("skipped")).intValue()).isEqualTo(1);
        assertThat(((Number) scan1.get("failed")).intValue()).isZero();

        var scan2 = directoryScanner.scan(lib.getId(), dir.getId(), () -> {}, p -> {});
        assertThat(((Number) scan2.get("restored")).intValue()).isZero();
        assertThat(((Number) scan2.get("skipped")).intValue()).isEqualTo(1);
        assertThat(((Number) scan2.get("failed")).intValue()).isZero();

        var allGroups = groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib.getId());
        assertThat(allGroups).hasSize(1);
        assertThat(allGroups.get(0).getId()).isEqualTo(groupId);
        assertThat(allGroups.get(0).getAdoptedMetadata().get("title")).isEqualTo("三体·115人工精校");
        assertThat(allGroups.get(0).getLockedFields()).contains("title", "publisher");
        assertThat(collectionFiles.findByGroupIdOrderByPositionAsc(groupId)).hasSize(1);
    }

    @Test
    void host115LatestChecksOwnershipProtectsSharedAndReasksOnMidUploadSwap() throws Exception {
        var node = create115Node("115-latest-ownership-node");
        var localNode = storage.createNode("local-src-latest-move", "LOCAL",
                Map.of(), Map.of(), false, false);

        // ── 1) 陌生/未登记同名文件：COPY + LATEST 与 MOVE + LATEST 都必须转 ASK，绝不盲目覆盖 ──
        var strangerObj = putRemote("20", "陌生同名.txt", "用户自己放在115上的文件".getBytes(StandardCharsets.UTF_8));
        Path copySrc1 = Files.writeString(ROOT.resolve("latest-stranger-copy.txt"), "待整理新正文-陌生同名");
        Path moveSrc1 = Files.writeString(ROOT.resolve("latest-stranger-move.txt"), "待移动新正文-陌生同名");
        var asset1 = createAsset("陌生同名作品");
        var latestOwner1 = ownerOf(asset1).withConflict(TargetConflictPolicy.LATEST, null);

        uploadCalls.set(0);
        assertThatThrownBy(() -> publication.publishFile(
                sandboxCmd(copySrc1, "陌生同名.txt"), node, "/20/陌生同名.txt", latestOwner1, recordWriter(node, asset1)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> assertThat(((TargetConflictPendingException) ex).snapshot().canonicalDestination())
                        .isEqualTo("/20/" + strangerObj.id()));
        assertThat(uploadCalls.get()).isZero();
        assertThat(remoteFiles.get(strangerObj.id())).isNotNull();

        var moveCmd1 = VfsSaveCommand.fromUri("local://" + localNode.getId() + "/" + moveSrc1,
                MediaCategory.BOOK, AssetRole.ORIGINAL_SOURCE, TargetEntityType.ASSET_FILE, "陌生同名.txt", SourceFileAction.MOVE);
        assertThatThrownBy(() -> sourceMovePublication.publishFileDeferredResult(
                moveCmd1, node, "/20/陌生同名.txt", latestOwner1, recordWriter(node, asset1)))
                .isInstanceOf(TargetConflictPendingException.class);
        assertThat(uploadCalls.get()).isZero();
        assertThat(remoteFiles.get(strangerObj.id())).isNotNull();
        assertThat(Files.exists(moveSrc1)).isTrue();

        // ── 2) 被另一作品共享/占用的同名文件：LATEST 必须走归属保护，绝不覆盖 ──
        var otherWorkObj = putRemote("20", "他作占用.txt", "另一作品已入库的原件".getBytes(StandardCharsets.UTF_8));
        var otherAsset = createAsset("另一作品");
        assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(otherAsset.getId()).storageNodeId(node.getId()).remotePath("/20/" + otherWorkObj.id())
                .fileName("他作占用.txt").fileSize((long) otherWorkObj.bytes().length)
                .contentHash(DigestUtil.computeBytesHash(otherWorkObj.bytes()))
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());

        Path copySrc2 = Files.writeString(ROOT.resolve("latest-other-copy.txt"), "本作品试图写入同名位置");
        var myAsset2 = createAsset("本作品-共享冲突");
        var latestOwner2 = ownerOf(myAsset2).withConflict(TargetConflictPolicy.LATEST, null);
        assertThatThrownBy(() -> publication.publishFile(
                sandboxCmd(copySrc2, "他作占用.txt"), node, "/20/他作占用.txt", latestOwner2, recordWriter(node, myAsset2)))
                .isInstanceOf(VerifiedFilePublication.ExistingTargetProtectedException.class);
        assertThat(remoteFiles.get(otherWorkObj.id())).isNotNull();

        // ── 3) 本作品独占旧原件，但暂存上传期间目标被外部替换为新对象 → 绝不删新对象，转 ASK ──
        byte[] oldOwnedBytes3 = "本作品旧原件-被换前".getBytes(StandardCharsets.UTF_8);
        var oldOwnedObj3 = putRemote("20", "中途换包.txt", oldOwnedBytes3);
        var asset3 = createAsset("中途换包作品");
        assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset3.getId()).storageNodeId(node.getId()).remotePath("/20/" + oldOwnedObj3.id())
                .fileName("中途换包.txt").fileSize((long) oldOwnedBytes3.length)
                .contentHash(DigestUtil.computeBytesHash(oldOwnedBytes3))
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());

        Path newSrc3 = Files.writeString(ROOT.resolve("latest-swap-v2.txt"), "本作品新原件-v2正文");
        var swappedObjHolder = new java.util.concurrent.atomic.AtomicReference<RemoteObj>();
        onStagedUpload.set(() -> {
            remoteFiles.remove(oldOwnedObj3.id());
            swappedObjHolder.set(putRemote("20", "中途换包.txt", "上传中途新出现的外部文件".getBytes(StandardCharsets.UTF_8)));
        });
        var latestOwner3 = ownerOf(asset3).withConflict(TargetConflictPolicy.LATEST, null);
        assertThatThrownBy(() -> publication.publishFile(
                sandboxCmd(newSrc3, "中途换包.txt"), node, "/20/中途换包.txt", latestOwner3, recordWriter(node, asset3)))
                .isInstanceOf(TargetConflictPendingException.class)
                .satisfies(ex -> assertThat(((TargetConflictPendingException) ex).snapshot().canonicalDestination())
                        .isEqualTo("/20/" + swappedObjHolder.get().id()));
        assertThat(remoteFiles.get(swappedObjHolder.get().id())).isNotNull(); // 新出现的文件绝不被旧判断删除

        // ── 4) 本作品独占旧原件且目标未变 → LATEST 安全覆盖，原地更新 DB 登记（零重复行） ──
        byte[] oldOwnedBytes4 = "本作品旧原件-正常升级".getBytes(StandardCharsets.UTF_8);
        var oldOwnedObj4 = putRemote("20", "本作品升级.txt", oldOwnedBytes4);
        var asset4 = createAsset("本作品升级");
        var oldRow4 = assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset4.getId()).storageNodeId(node.getId()).remotePath("/20/" + oldOwnedObj4.id())
                .fileName("本作品升级.txt").fileSize((long) oldOwnedBytes4.length)
                .contentHash(DigestUtil.computeBytesHash(oldOwnedBytes4))
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());

        Path newSrc4 = Files.writeString(ROOT.resolve("latest-upgrade-v2.txt"), "本作品升级后的最新正文-v2");
        String newHash4 = DigestUtil.computeContentHash(newSrc4);
        var latestOwner4 = ownerOf(asset4).withConflict(TargetConflictPolicy.LATEST, null);
        var upgraded = publication.publishFile(
                sandboxCmd(newSrc4, "本作品升级.txt"), node, "/20/本作品升级.txt", latestOwner4, recordWriter(node, asset4));
        assertThat(remoteFiles.get(oldOwnedObj4.id())).isNull();
        String newFid4 = upgraded.getRemotePath().substring(upgraded.getRemotePath().lastIndexOf('/') + 1);
        assertThat(remoteFiles.get(newFid4).name()).isEqualTo("本作品升级.txt");
        var rows4 = assetFiles.findByAssetId(asset4.getId());
        assertThat(rows4).hasSize(1);
        assertThat(rows4.get(0).getId()).isEqualTo(oldRow4.getId());
        assertThat(rows4.get(0).getRemotePath()).isEqualTo("/20/" + newFid4);
        assertThat(rows4.get(0).getContentHash()).isEqualTo(newHash4);
    }

    @Test
    void host115OldOriginalCleanupChecksStableIdentityHandlesUnreachableAndAbsent() {
        var node = create115Node("115-old-original-cleanup-node");
        var asset = createAsset("115异址旧原件清理");

        // 1) 115 读取暂时不可用（UNAVAILABLE）→ 绝不误判为不存在，保留远端对象与 DB 登记；恢复后按稳定对象 ID 核对并清理
        byte[] bytes1 = "115异址旧原件-1".getBytes(StandardCharsets.UTF_8);
        var obj1 = putRemote("20", "旧原件一.txt", bytes1);
        String hash1 = DigestUtil.computeBytesHash(bytes1);
        var row1 = assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset.getId()).storageNodeId(node.getId()).remotePath("/20/" + obj1.id())
                .fileName("旧原件一.txt").fileSize((long) bytes1.length).contentHash(hash1)
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());
        var pending1 = List.of(new com.unifiedmedia.cms.product.BookOriginalPublication.PendingPreviousOriginal(
                row1.getId(), node.getId(), row1.getRemotePath(), hash1, row1.getFileSize()));

        failGetInfo.set(true);
        assertThatThrownBy(() -> bookOriginalPublication.completePreviousOriginalCleanup(asset.getId(), pending1))
                .isInstanceOf(com.unifiedmedia.cms.product.BookOriginalPublication.OldOriginalCleanupException.class);
        assertThat(remoteFiles.get(obj1.id())).isNotNull();
        assertThat(assetFiles.findById(row1.getId())).isPresent();

        failGetInfo.set(false);
        bookOriginalPublication.completePreviousOriginalCleanup(asset.getId(), pending1);
        assertThat(remoteFiles.get(obj1.id())).isNull();
        assertThat(assetFiles.findById(row1.getId())).isEmpty();

        // 2) 115 确认不存在（errno 20004 → NOT_FOUND）→ 允许安全清理旧登记
        byte[] bytes2 = "115异址旧原件-已缺失".getBytes(StandardCharsets.UTF_8);
        String hash2 = DigestUtil.computeBytesHash(bytes2);
        var row2 = assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset.getId()).storageNodeId(node.getId()).remotePath("/20/999888")
                .fileName("已缺失.txt").fileSize((long) bytes2.length).contentHash(hash2)
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());
        var pending2 = List.of(new com.unifiedmedia.cms.product.BookOriginalPublication.PendingPreviousOriginal(
                row2.getId(), node.getId(), row2.getRemotePath(), hash2, row2.getFileSize()));
        bookOriginalPublication.completePreviousOriginalCleanup(asset.getId(), pending2);
        assertThat(assetFiles.findById(row2.getId())).isEmpty();

        // 3) 115 实时对象大小与登记不一致（对象异常变化）→ 保留远端对象与登记并报具体原因
        byte[] bytes3 = "115异址旧原件-被改变".getBytes(StandardCharsets.UTF_8);
        var obj3 = putRemote("20", "大小变化.txt", bytes3);
        String hash3 = DigestUtil.computeBytesHash(bytes3);
        var row3 = assetFiles.saveAndFlush(AssetFile.builder()
                .assetId(asset.getId()).storageNodeId(node.getId()).remotePath("/20/" + obj3.id())
                .fileName("大小变化.txt").fileSize((long) bytes3.length + 100L).contentHash(hash3)
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").publicationState("VALID")
                .mediaDetails(Map.of("assetRole", AssetRole.ORIGINAL_SOURCE.name())).build());
        var pending3 = List.of(new com.unifiedmedia.cms.product.BookOriginalPublication.PendingPreviousOriginal(
                row3.getId(), node.getId(), row3.getRemotePath(), hash3, row3.getFileSize()));
        assertThatThrownBy(() -> bookOriginalPublication.completePreviousOriginalCleanup(asset.getId(), pending3))
                .isInstanceOf(com.unifiedmedia.cms.product.BookOriginalPublication.OldOriginalCleanupException.class)
                .hasMessageContaining("大小与登记不一致");
        assertThat(remoteFiles.get(obj3.id())).isNotNull();
        assertThat(assetFiles.findById(row3.getId())).isPresent();
    }
}
