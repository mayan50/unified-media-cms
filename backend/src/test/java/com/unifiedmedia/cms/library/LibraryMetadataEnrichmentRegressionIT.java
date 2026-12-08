package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.dto.LibraryViews.FileView;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupDetail;
import com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.CollectionQueryService;
import com.unifiedmedia.cms.library.service.LibraryKeys;
import com.unifiedmedia.cms.library.service.LibraryMetadataEnrichmentService;
import com.unifiedmedia.cms.library.sim.ControlledLibrarySearchProvider;
import com.unifiedmedia.cms.library.store.LocalMetadataCache;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 返工 R1/R5/R6/R7 + S1 端到端集成回归（一次性业务库 + 真实本地 IO）。
 * R1：真实 SPI 刮削链路、来源一致性、证据与人工补丁分离；R5：锁全量集合语义；
 * R6：VERIFIED/HASH_MISMATCH/MISSING/REMOTE_PRESENT_UNVERIFIED 如实标注；
 * R7：清单回读来源 CACHE/FORMAL/UNAVAILABLE；S1：配置损坏时淘汰 fail-closed。
 * TEST_REMOTE 适配器仅为测试内存假实现（无网络），证据中按“受控模拟”归类。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibraryMetadataEnrichmentRegressionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryMetadataEnrichmentRegressionIT {

    /** 受控模拟远端适配器：只证明“存在但未 hash 核验”的标注分支，不发生任何网络访问。 */
    static class SimulatedRemoteStorageAdapter implements StorageAdapter {
        @Override public String supports() { return "TEST_REMOTE"; }
        @Override public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries) { return com.unifiedmedia.cms.pipeline.core.ListingSample.complete(List.of()); }
        @Override public Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId) {
            throw new UnsupportedOperationException("受控模拟：包 A 不下载远端文件");
        }
        @Override public void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath) {
            throw new UnsupportedOperationException("受控模拟：包 A 不上传远端文件");
        }
        @Override public boolean exists(StorageConnection node, String relativePath) { return true; }
    }

    /** 受控模拟故障适配器：exists 抛错，证明详情把核验异常如实收敛为 UNREADABLE 而非假链接。 */
    static class SimulatedErrorStorageAdapter implements StorageAdapter {
        @Override public String supports() { return "TEST_ERROR"; }
        @Override public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries) { return com.unifiedmedia.cms.pipeline.core.ListingSample.complete(List.of()); }
        @Override public Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId) {
            throw new UnsupportedOperationException("受控模拟：故障适配器不提供下载");
        }
        @Override public void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath) {
            throw new UnsupportedOperationException("受控模拟：故障适配器不提供上传");
        }
        @Override public boolean exists(StorageConnection node, String relativePath) {
            throw new IllegalStateException("受控模拟：节点暂不可读");
        }
    }

    @TestConfiguration
    static class TestAdapters {
        @Bean
        StorageAdapter simulatedRemoteStorageAdapter() {
            return new SimulatedRemoteStorageAdapter();
        }

        @Bean
        StorageAdapter simulatedErrorStorageAdapter() {
            return new SimulatedErrorStorageAdapter();
        }
    }

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_library_meta_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryMetadataEnrichmentRegressionIT::dropDb));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建一次性测试数据库", e);
        }
    }

    static void dropDb() {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS " + DB_NAME);
        } catch (Exception ignored) { }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> ADMIN_URL.replaceAll("/[^/]*$", "/" + DB_NAME));
        r.add("spring.datasource.username", () -> ADMIN_USER);
        r.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.library.cache.root", () -> java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_NAME).toString());
        // 生产注册器默认关闭；本类直接手工注册受控提供者，验证完随上下文一起销毁。
        r.add("umc.library.controlled-scraper.enabled", () -> "false");
    }

    @TempDir static Path temp;
    static Path sourceRoot, formalRoot, localMeta, novelFile;
    static UUID libraryId, sourceDirId, groupId, entryId, assetFileId;
    static String contentSha;
    static StorageNode localNode, formalNode;

    @Autowired com.unifiedmedia.cms.library.service.MediaLibraryService libraryService;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired CollectionQueryService queryService;
    @Autowired CollectionMetadataService metadataService;
    @Autowired LibraryMetadataEnrichmentService enrichmentService;
    @Autowired SearchProviderRegistry providerRegistry;
    @Autowired LibraryStoreFactory storeFactory;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired CollectionEntryRepository entryRepo;
    @Autowired CollectionFileRepository fileRepo;
    @Autowired AssetFileRepository assetFileRepo;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private final ControlledLibrarySearchProvider controlledProvider = new ControlledLibrarySearchProvider();

    @Test @Order(1)
    void prepareLibraryAndScannedGroup() throws Exception {
        sourceRoot = Files.createDirectories(temp.resolve("source"));
        formalRoot = Files.createDirectories(temp.resolve("formal"));
        localMeta = Files.createDirectories(temp.resolve("meta"));
        novelFile = Files.writeString(sourceRoot.resolve("孤城落日.txt"), "孤城落日 占位正文，用于元数据回归。\n");

        localNode = storageNodeRepo.save(StorageNode.builder().name("meta-local").providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + sourceRoot + "\"}").isReadonly(false).build());
        formalNode = storageNodeRepo.save(StorageNode.builder().name("meta-formal").providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + formalRoot + "\"}").isReadonly(false).build());

        MediaLibrary library = libraryService.createLibrary("元数据回归库", List.of("BOOK"), Map.of(),
                LibraryEnums.Retention.LONG_TERM, formalNode.getId(), formalRoot.toString(), localMeta.toString());
        libraryId = library.getId();
        sourceDirId = libraryService.addDirectory(libraryId, localNode.getId(), sourceRoot.toString(),
                LibraryEnums.DirectoryRole.SOURCE, "src").getId();

        var job = LibraryScanTestSupport.runScan(jobService, scanJobs, libraryId, sourceDirId, null, LibraryEnums.IngestMode.IN_PLACE, LibraryEnums.ScanTrigger.MANUAL);
        assertThat(job.getStatus()).isEqualTo(LibraryEnums.ScanStatus.SUCCESS);
        CollectionGroup group = groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId).get(0);
        groupId = group.getId();
        CollectionEntry entry = entryRepo.findByGroupIdOrderByPositionAsc(groupId).get(0);
        entryId = entry.getId();
        CollectionFile cf = fileRepo.findByGroupIdOrderByPositionAsc(groupId).get(0);
        assetFileId = cf.getAssetFileId();
        contentSha = cf.getContentSha256();
    }

    // ---------------------------------------------------------------- R6

    @Test @Order(2)
    void r6FileAccessStatesAreHonestVerifiedMismatchMissingAndRemoteUnverified() throws Exception {
        GroupDetail detail = queryService.detail(groupId);
        FileView verified = detail.entries().get(0).files().get(0);
        assertThat(verified.accessState()).isEqualTo("VERIFIED");
        assertThat(verified.contentAccessible()).isTrue();
        assertThat(verified.openUrl()).contains("/api/vfs/proxy");
        assertThat(verified.vfsUri()).startsWith("local://");

        // 篡改实体文件：登记 hash 与现状不符 → HASH_MISMATCH，绝不提供打开入口。
        Files.writeString(novelFile, "被篡改后的不同字节内容。\n");
        FileView mismatched = queryService.detail(groupId).entries().get(0).files().get(0);
        assertThat(mismatched.accessState()).isEqualTo("HASH_MISMATCH");
        assertThat(mismatched.contentAccessible()).isFalse();
        assertThat(mismatched.openUrl()).isNull();

        // 实体文件缺失 → MISSING，同样不伪造链接。
        Files.deleteIfExists(novelFile);
        FileView missing = queryService.detail(groupId).entries().get(0).files().get(0);
        assertThat(missing.accessState()).isEqualTo("MISSING");
        assertThat(missing.contentAccessible()).isFalse();
        assertThat(missing.openUrl()).isNull();

        // 受控模拟远端：存在性可查但包 A 不做下载 hash 核验 → REMOTE_PRESENT_UNVERIFIED，如实标注。
        StorageNode remoteNode = storageNodeRepo.save(StorageNode.builder().name("sim-remote")
                .providerType("TEST_REMOTE").connectionConfig("{}").isReadonly(false).build());
        AssetFile remoteAf = assetFileRepo.save(AssetFile.builder()
                .assetId(groupRepo.findById(groupId).orElseThrow().getAssetId())
                .storageNodeId(remoteNode.getId()).remotePath("/remote/孤城落日.epub").fileName("孤城落日.epub")
                .fileSize(42L).mimeType("application/epub+zip").mediaCategory("BOOK").mediaFormat("EPUB")
                .mediaDetails(new HashMap<>()).contentHash(contentSha).resourceState("AVAILABLE")
                .resourceCheckedAt(java.time.LocalDateTime.now()).build());
        CollectionFile remoteLink = fileRepo.save(CollectionFile.builder().groupId(groupId).entryId(entryId).assetFileId(remoteAf.getId())
                .fileRole(LibraryEnums.CollectionFileRole.FORMAL_MEDIA).position(1).contentSha256(contentSha).build());
        FileView remote = allFileViews().stream()
                .filter(f -> "REMOTE_PRESENT_UNVERIFIED".equals(f.accessState())).findFirst().orElseThrow();
        assertThat(remote.contentAccessible()).isTrue();
        assertThat(remote.openUrl()).contains("/api/vfs/proxy");
        assertThat(remote.vfsUri()).startsWith("test_remote://");

        // 节点登记行缺失 → NODE_MISSING：不猜适配器、不造假链接。
        // 生产表 V77 起对 storage_node_id 做 ON DELETE RESTRICT，正常流程不可达；该分支是为
        // V77 前遗留行/库级恢复不一致准备的防御口径。一次性测试库内临时撤下约束模拟该不变量被破坏，
        // 测试库随类销毁，不改变任何生产迁移。
        jdbcTemplate.execute("ALTER TABLE asset_files DROP CONSTRAINT fk_file_storage");
        AssetFile orphanAf = assetFileRepo.save(AssetFile.builder()
                .assetId(groupRepo.findById(groupId).orElseThrow().getAssetId())
                .storageNodeId(UUID.randomUUID()).remotePath("/gone/node-missing.txt").fileName("node-missing.txt")
                .fileSize(7L).mimeType("text/plain").mediaCategory("BOOK").mediaFormat("TXT")
                .mediaDetails(new HashMap<>()).contentHash(contentSha).resourceState("AVAILABLE")
                .resourceCheckedAt(java.time.LocalDateTime.now()).build());
        CollectionFile orphanLink = fileRepo.save(CollectionFile.builder().groupId(groupId).entryId(entryId)
                .assetFileId(orphanAf.getId())
                .fileRole(LibraryEnums.CollectionFileRole.FORMAL_MEDIA).position(2).contentSha256(contentSha).build());
        FileView nodeMissing = allFileViews().stream()
                .filter(f -> "NODE_MISSING".equals(f.accessState())).findFirst().orElseThrow();
        assertThat(nodeMissing.contentAccessible()).isFalse();
        assertThat(nodeMissing.openUrl()).isNull();
        assertThat(nodeMissing.vfsUri()).isNull();
        // 撤掉人为破坏的遗留行：后续 R5/R1/R7 的清单同步要求组内物理定位全部可解析。
        fileRepo.deleteById(orphanLink.getId());
        assetFileRepo.deleteById(orphanAf.getId());

        // 受控模拟故障节点：核验本身抛错 → UNREADABLE，异常被如实收敛而不是放过可打开链接。
        StorageNode errorNode = storageNodeRepo.save(StorageNode.builder().name("sim-error")
                .providerType("TEST_ERROR").connectionConfig("{}").isReadonly(false).build());
        AssetFile errorAf = assetFileRepo.save(AssetFile.builder()
                .assetId(groupRepo.findById(groupId).orElseThrow().getAssetId())
                .storageNodeId(errorNode.getId()).remotePath("/error/unreadable.txt").fileName("unreadable.txt")
                .fileSize(9L).mimeType("text/plain").mediaCategory("BOOK").mediaFormat("TXT")
                .mediaDetails(new HashMap<>()).contentHash(contentSha).resourceState("AVAILABLE")
                .resourceCheckedAt(java.time.LocalDateTime.now()).build());
        CollectionFile errorLink = fileRepo.save(CollectionFile.builder().groupId(groupId).entryId(entryId).assetFileId(errorAf.getId())
                .fileRole(LibraryEnums.CollectionFileRole.FORMAL_MEDIA).position(3).contentSha256(contentSha).build());
        FileView unreadable = allFileViews().stream()
                .filter(f -> "UNREADABLE".equals(f.accessState())).findFirst().orElseThrow();
        assertThat(unreadable.contentAccessible()).isFalse();
        assertThat(unreadable.openUrl()).isNull();
        // 撤下 R6 全部模拟行（与孤儿行同款处理）：远端/故障节点故意不登记任何库目录，
        // 其行落在登记根之外，断言完即删——清单导出对登记根外的定位按可携带口径如实拒绝
        // （rootRelativePath 严格化，87a5ebde 起），留着这些行会让 SYNC 永久 PENDING、
        // 淘汰把待同步组当受保护跳过，后续 R5/R7/S1 全部断链。
        fileRepo.deleteById(remoteLink.getId());
        assetFileRepo.deleteById(remoteAf.getId());
        fileRepo.deleteById(errorLink.getId());
        assetFileRepo.deleteById(errorAf.getId());
    }

    private List<FileView> allFileViews() {
        GroupDetail detail = queryService.detail(groupId);
        List<FileView> all = new ArrayList<>(detail.looseFiles());
        detail.entries().forEach(e -> all.addAll(e.files()));
        return all;
    }

    // ---------------------------------------------------------------- R5

    @Test @Order(3)
    void r5LocksUseFullSetSemanticsSoRemovingALockActuallyUnlocks() {
        // 先锁 title，自动写入必须被跳过。
        metadataService.lockFields(groupId, List.of("title"), false);
        var skipped = metadataService.automatedAdopt(groupId,
                Map.of("title", "不应落库的自动题名", "summary", "R5 简介"), Map.of("source", "r5-test"));
        assertThat((List<String>) skipped.get("lockedSkipped")).contains("title");
        assertThat(queryService.detail(groupId).adoptedMetadata()).doesNotContainKey("title");

        // 全量集合传空：锁被真正移除（审查反例：旧实现只增不减）。
        metadataService.lockFields(groupId, List.of(), false);
        assertThat(queryService.detail(groupId).lockedFields()).isEmpty();
        var afterUnlock = metadataService.automatedAdopt(groupId,
                Map.of("title", "解锁后可写题名"), Map.of("source", "r5-test-2"));
        assertThat((List<String>) afterUnlock.get("lockedSkipped")).doesNotContain("title");
        assertThat(queryService.detail(groupId).adoptedMetadata()).containsEntry("title", "解锁后可写题名");

        // 集合替换：[title, summary] → [summary]，title 必须从锁集合消失。
        metadataService.lockFields(groupId, List.of("title", "summary"), false);
        metadataService.lockFields(groupId, List.of("summary"), false);
        assertThat(queryService.detail(groupId).lockedFields()).containsExactly("summary");
        metadataService.lockFields(groupId, List.of(), false);
    }

    // ---------------------------------------------------------------- R1

    @Test @Order(4)
    void r1ScraperGoesThroughRealSpiAndEvidenceNeverMasqueradesAsManualPatch() {
        providerRegistry.register(controlledProvider);
        try {
            List<Map<String, Object>> sources = enrichmentService.sources(groupId);
            assertThat(sources).anyMatch(s -> ControlledLibrarySearchProvider.SOURCE.equals(s.get("source")));
            Map<String, Object> sourceInfo = sources.stream()
                    .filter(s -> ControlledLibrarySearchProvider.SOURCE.equals(s.get("source"))).findFirst().orElseThrow();
            assertThat(sourceInfo.get("requiresCookie")).isEqualTo(false);

            List<ScraperSearchResult> results = enrichmentService.search(groupId, ControlledLibrarySearchProvider.SOURCE, null);
            assertThat(results).hasSize(2);
            ScraperSearchResult first = results.get(0);
            assertThat(first.getAssetDraft()).isNotNull();
            assertThat(first.getWarnings()).anyMatch(w -> w.contains("模拟"));
            assertThat(first.getExternalUrl()).contains("source.invalid");

            // 来源一致性：请求 source 与 result.source 不一致一律拒绝。
            assertThatThrownBy(() -> enrichmentService.adopt(groupId, "unknown-source", first))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("必须一致");

            // 锁语义：title 锁定时刮削采用不得覆盖 title，但其他字段正常落库且证据持久化。
            metadataService.lockFields(groupId, List.of("title"), false);
            var adoptResult = enrichmentService.adopt(groupId, ControlledLibrarySearchProvider.SOURCE, first);
            assertThat((List<String>) adoptResult.get("lockedSkipped")).contains("title");
            GroupDetail after = queryService.detail(groupId);
            assertThat(after.adoptedMetadata()).containsKey("summary");
            assertThat(after.sourceSnapshot()).containsKeys("scrapeSource", "scrapeExternalId", "scrapedAt");
            assertThat(after.sourceSnapshot().get("scrapeSource")).isEqualTo(ControlledLibrarySearchProvider.SOURCE);
            metadataService.lockFields(groupId, List.of(), false);

            // 人工 key/value 补丁不得写入刮削证据：快照键集合在人工采用前后保持不变，
            // 既有刮削证据原样保留；人工值只进 adoptedMetadata，不产生任何新的 scrape* 键。
            Set<String> beforeKeys = new HashSet<>(queryService.detail(groupId).sourceSnapshot().keySet());
            String evidenceUrlBefore = (String) queryService.detail(groupId).sourceSnapshot().get("scrapeExternalUrl");
            metadataService.manualAdopt(groupId, Map.of("summary", "纯人工修改，与刮削无关"), List.of());
            GroupDetail afterManual = queryService.detail(groupId);
            assertThat(new HashSet<>(afterManual.sourceSnapshot().keySet())).isEqualTo(beforeKeys);
            assertThat(afterManual.sourceSnapshot().get("scrapeExternalUrl")).isEqualTo(evidenceUrlBefore);
            assertThat(afterManual.adoptedMetadata()).containsEntry("summary", "纯人工修改，与刮削无关");
        } finally {
            providerRegistry.unregister(ControlledLibrarySearchProvider.SOURCE);
        }
        assertThat(enrichmentService.sources(groupId))
                .noneMatch(s -> ControlledLibrarySearchProvider.SOURCE.equals(s.get("source")));
    }

    // ---------------------------------------------------------------- S1（端到端）

    @Test @Order(5)
    void s1EvictionFailsClosedWhenPathsOverlapAndNeverTouchesFormalManifest() {
        MediaLibrary relLibrary = libraryRepo.findById(libraryId).orElseThrow();
        CollectionGroup relGroup = groupRepo.findById(groupId).orElseThrow();
        String rel = LibraryKeys.manifestRelativePath(relLibrary.getId(), relLibrary.getName(),
                relGroup.getWorkKey(), relGroup.getGroupKey());
        Path formalManifest = formalRoot.resolve(rel);
        assertThat(Files.exists(formalManifest)).isTrue();

        MediaLibrary library = libraryRepo.findById(libraryId).orElseThrow();
        String originalLocalRoot = library.getLocalMetadataRoot();
        library.setLocalMetadataRoot(formalRoot.toString());
        libraryRepo.save(library);
        try {
            assertThatThrownBy(() -> metadataService.evictCache(libraryId))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("物理隔离");
            // fail-closed 的直接证据：正式清单未被删除。
            assertThat(Files.exists(formalManifest)).isTrue();
        } finally {
            MediaLibrary restored = libraryRepo.findById(libraryId).orElseThrow();
            restored.setLocalMetadataRoot(originalLocalRoot);
            libraryRepo.save(restored);
        }
        // 配置恢复后淘汰正常工作：组处于 SYNCED、正式副本可读，缓存被真实释放。
        Map<String, Object> eviction = metadataService.evictCache(libraryId);
        assertThat((int) eviction.get("evicted")).isGreaterThanOrEqualTo(1);
        assertThat(Files.exists(formalManifest)).isTrue();
    }

    // ---------------------------------------------------------------- R7

    @Test @Order(6)
    void r7DetailReadsManifestFromCacheThenFormalThenReportsUnavailable() throws Exception {
        // 显式建立已知起点：同步同时落正式位置与缓存，不依赖前序测试的缓存残留。
        assertThat(metadataService.syncManifest(groupId).get("syncState"))
                .isEqualTo(LibraryEnums.SyncState.SYNCED);
        // 初始：缓存命中。
        GroupDetail cached = queryService.detail(groupId);
        assertThat(cached.metadataReadSource()).isEqualTo("CACHE");
        assertThat(cached.manifestReadMatchesDb()).isTrue();
        assertThat(cached.manifestReadSha256()).isNotBlank();

        // 淘汰缓存：详情强制回读正式位置并回填缓存。
        metadataService.evictCache(libraryId);
        GroupDetail fromFormal = queryService.detail(groupId);
        assertThat(fromFormal.metadataReadSource()).isEqualTo("FORMAL");
        assertThat(fromFormal.manifestReadMatchesDb()).isTrue();
        GroupDetail backfilled = queryService.detail(groupId);
        assertThat(backfilled.metadataReadSource()).isEqualTo("CACHE");

        // 缓存与正式同时缺失：UNAVAILABLE，明确标注且不伪装成功。
        metadataService.evictCache(libraryId);
        LocalMetadataCache cache = storeFactory.cache(libraryRepo.findById(libraryId).orElseThrow());
        MediaLibrary relLibrary = libraryRepo.findById(libraryId).orElseThrow();
        CollectionGroup relGroup = groupRepo.findById(groupId).orElseThrow();
        assertThat(cache.isCached(LibraryKeys.manifestRelativePath(relLibrary.getId(), relLibrary.getName(),
                relGroup.getWorkKey(), relGroup.getGroupKey()))).isFalse();
        String rel = LibraryKeys.manifestRelativePath(relLibrary.getId(), relLibrary.getName(),
                relGroup.getWorkKey(), relGroup.getGroupKey());
        Files.deleteIfExists(formalRoot.resolve(rel));
        GroupDetail unavailable = queryService.detail(groupId);
        assertThat(unavailable.metadataReadSource()).isEqualTo("UNAVAILABLE");
        assertThat(unavailable.manifestReadSha256()).isNull();
        assertThat(unavailable.manifestReadMatchesDb()).isFalse();
    }

    // ---------------------------------------------------------------- 卡片浏览摘要

    @Test @Order(7)
    void browseSummaryCarriesAuthorCoverAndLibraryName() {
        // 卡片浏览不触发每卡一次详情请求：作者／封面存在性直接来自库内已采用资料的单行读取。
        List<GroupSummary> before = queryService.browse(libraryId, null);
        GroupSummary mine = before.stream().filter(g -> g.id().equals(groupId)).findFirst().orElseThrow();
        assertThat(mine.libraryName()).isEqualTo(libraryRepo.findById(libraryId).orElseThrow().getName());
        assertThat(mine.hasCover()).isFalse();

        metadataService.storeCover(groupId, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47}, "png");
        metadataService.manualAdopt(groupId, Map.of("author", "卡片摘要作者"), List.of());

        List<GroupSummary> after = queryService.browse(libraryId, null);
        GroupSummary updated = after.stream().filter(g -> g.id().equals(groupId)).findFirst().orElseThrow();
        assertThat(updated.hasCover()).isTrue();
        assertThat(updated.author()).isEqualTo("卡片摘要作者");
    }
}
