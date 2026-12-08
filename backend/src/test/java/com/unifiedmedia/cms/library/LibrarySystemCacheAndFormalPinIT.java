package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryKeys;
import com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance;
import com.unifiedmedia.cms.library.store.LibraryMetadataCachePolicy;
import com.unifiedmedia.cms.library.store.LibraryMetadataCacheSettingsService;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 资源库可重建副本接入系统缓存策略＋正式位置变更只影响后续写入（REQ-LIBRARY-01 2026-11-19）。
 *
 * <p>真实 PostgreSQL＋真实本地 IO：副本写到系统受管缓存目录；系统回收按容量/过期逐组释放，
 * 未同步组受保护保留；回收后从正式位置回读并回填。正式位置从 A 改到 B 时，既有组固定 A 继续读写，
 * B 不出现旧清单，新组写入 B。不触碰主库、主系统或用户原件。
 *
 * <p>回收回归（2026-11-19 修复）：保留天数 0 只按容量回收（不再因过期边界误判整批释放）；
 * 容量与过期用生产策略入口分别验证，断言实际缓存文件与剩余字节数；跨库释放按全局最久未用排序。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LibrarySystemCacheAndFormalPinIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibrarySystemCacheAndFormalPinIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_lib_cache_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibrarySystemCacheAndFormalPinIT::dropDb));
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
        r.add("cms.library.cache.root",
                () -> Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_NAME).toString());
    }

    @TempDir static Path temp;

    static Path localRoot, formalA, formalB, legacyCache;
    static StorageNode nodeA, nodeB;
    static MediaLibrary library;
    static CollectionGroup syncedGroup, pendingGroup, newGroup;

    @Autowired CollectionMetadataService metadata;
    @Autowired LibraryStoreFactory stores;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired StorageNodeRepository nodeRepo;
    @Autowired LibraryMetadataCacheSettingsService cacheSettings;
    @Autowired LibraryMetadataCacheMaintenance cacheMaintenance;

    @BeforeAll
    static void prepare() throws Exception {
        localRoot = Files.createDirectories(temp.resolve("library-local"));
        formalA = Files.createDirectories(temp.resolve("formal-a"));
        formalB = Files.createDirectories(temp.resolve("formal-b"));
        legacyCache = Files.createDirectories(localRoot.resolve("cache"));
    }

    private StorageNode localNode(String name, Path root) {
        return nodeRepo.save(StorageNode.builder().name(name).providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + root + "\"}").isReadonly(false).build());
    }

    private MediaLibrary newLibrary(String name) {
        return libraryRepo.save(MediaLibrary.builder()
                .name(name).allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention(LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(nodeA.getId()).formalMetadataRoot(formalA.toString())
                .localMetadataRoot(localRoot.toString())
                .displayOrder(0).isDefault(false).build());
    }

    private CollectionGroup createGroup(MediaLibrary lib, String groupKey, String title) {
        return groupRepo.save(CollectionGroup.builder()
                .libraryId(lib.getId()).workKey(groupKey).groupKey(groupKey)
                .organizationMode("SINGLE").title(title)
                .versionTraits(new HashMap<>()).sourceSnapshot(new HashMap<>(Map.of("mediaType", "BOOK")))
                .adoptedMetadata(new HashMap<>()).lockedFields(new ArrayList<>())
                .automationLocked(false).metadataRevision(1)
                .syncState(LibraryEnums.SyncState.SYNCED).status("ACTIVE").build());
    }

    private String rel(MediaLibrary lib, CollectionGroup group) {
        return LibraryKeys.manifestRelativePath(lib.getId(), lib.getName(), group.getWorkKey(), group.getGroupKey());
    }

    @Test @Order(1)
    void rebuildableCopiesLiveInSystemCacheAndAreReclaimedWithoutLosingProtectedOnes() throws Exception {
        nodeA = localNode("formal-a-node", formalA);
        library = newLibrary("系统缓存库");
        syncedGroup = createGroup(library, "work-cache-1", "系统缓存组一");
        pendingGroup = createGroup(library, "work-cache-2", "系统缓存组二");

        // 人工锁与采用资料：清缓存后必须仍在
        syncedGroup.getLockedFields().add("title");
        syncedGroup.getAdoptedMetadata().put("title", "人工题名-缓存");
        groupRepo.save(syncedGroup);
        assertThat(metadata.syncManifest(syncedGroup.getId()).get("syncState")).isEqualTo("SYNCED");
        assertThat(metadata.syncManifest(pendingGroup.getId()).get("syncState")).isEqualTo("SYNCED");

        var cache = stores.cache(library);
        String rel1 = rel(library, syncedGroup), rel2 = rel(library, pendingGroup);
        assertThat(cache.isCached(rel1)).isTrue();
        assertThat(cache.isCached(rel2)).isTrue();
        // 副本写到系统受管目录，而不是库本地目录下的历史 cache/
        assertThat(cache.cacheRoot()).startsWith(Path.of(System.getProperty("java.io.tmpdir"), "umc-lib-cache-" + DB_NAME));
        assertThat(Files.exists(legacyCache.resolve(rel1))).isFalse();
        // 正式位置按组解析，A 上已有清单
        assertThat(Files.exists(formalA.resolve(rel1))).isTrue();

        // 组二转为待同步：系统回收必须保护它
        pendingGroup.setSyncState(LibraryEnums.SyncState.PENDING_SYNC);
        groupRepo.save(pendingGroup);

        // 容量调到 0 触发回收（与设置页保存后的生产回收同一保护口径）；cutoff 取 MIN＝不按时间过期
        Map<String, Object> sweep = metadata.sweepCache(library.getId(), Long.MIN_VALUE, 0L);
        assertThat((int) sweep.get("evictedGroups")).isEqualTo(1);
        assertThat((int) sweep.get("protected")).isEqualTo(1);
        assertThat(sweep.get("protectedGroups")).asString().contains(pendingGroup.getGroupKey());
        assertThat(cache.isCached(rel1)).isFalse();
        assertThat(cache.isCached(rel2)).isTrue();

        // 回收后重新读取：从正式位置回读并回填，人工题名与锁仍在
        var reloaded = metadata.readManifest(syncedGroup.getId());
        assertThat(reloaded.group().adoptedMetadata()).containsEntry("title", "人工题名-缓存");
        assertThat(reloaded.group().lockedFields()).contains("title");
        assertThat(cache.isCached(rel1)).isTrue();
        // 受保护组始终可读
        assertThat(metadata.readManifest(pendingGroup.getId()).group().groupKey())
                .isEqualTo(pendingGroup.getGroupKey());
    }

    @Test @Order(2)
    void legacyCacheRemainsReadableWithoutMovingDirectories() throws Exception {
        String rel1 = rel(library, syncedGroup);
        // 只在旧历史位置放一份可识别内容：读侧必须能按相对路径找到它
        Files.createDirectories(legacyCache.resolve(rel1).getParent());
        Files.writeString(legacyCache.resolve(rel1), "LEGACY-CACHE-MARKER", StandardCharsets.UTF_8);
        stores.cache(library).evict(rel1);

        byte[] bytes = metadata.readManifestBytes(syncedGroup.getId());
        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo("LEGACY-CACHE-MARKER");
        // 兼容读取不搬迁旧目录：原文件仍在历史位置
        assertThat(Files.exists(legacyCache.resolve(rel1))).isTrue();
        Files.deleteIfExists(legacyCache.resolve(rel1));
    }

    @Test @Order(3)
    void changingFormalLocationOnlyAffectsSubsequentWrites() throws Exception {
        nodeB = localNode("formal-b-node", formalB);
        String rel1 = rel(library, syncedGroup);

        MediaLibrary updated = metadata.updateFormalLocation(library.getId(), nodeB.getId(), formalB.toString());
        assertThat(updated.getFormalMetadataRoot()).isEqualTo(formalB.toString());

        // 历史资料不复制：A 保留原清单，B 没有旧清单
        assertThat(Files.exists(formalA.resolve(rel1))).isTrue();
        assertThat(Files.exists(formalB.resolve(rel1))).isFalse();
        CollectionGroup pinned = groupRepo.findById(syncedGroup.getId()).orElseThrow();
        assertThat(pinned.isFormalLocationPinned()).isTrue();
        assertThat(pinned.getFormalStorageNodeId()).isEqualTo(nodeA.getId());
        assertThat(pinned.getFormalMetadataRoot()).isEqualTo(formalA.toString());

        // 清空可释放副本后，旧资料仍从 A 回读
        stores.cache(library).evict(rel1);
        assertThat(metadata.readManifest(syncedGroup.getId()).group().groupKey())
                .isEqualTo(syncedGroup.getGroupKey());

        // 新入库组没有固定位置：写入新位置 B
        newGroup = createGroup(library, "work-cache-3", "系统缓存组三");
        assertThat(metadata.syncManifest(newGroup.getId()).get("syncState")).isEqualTo("SYNCED");
        String rel3 = rel(library, newGroup);
        assertThat(Files.exists(formalB.resolve(rel3))).isTrue();
        assertThat(Files.exists(formalA.resolve(rel3))).isFalse();
        assertThat(groupRepo.findById(newGroup.getId()).orElseThrow().isFormalLocationPinned()).isFalse();

        // 清缓存后两份资料各自回到正确位置
        stores.cache(library).evict(rel1);
        stores.cache(library).evict(rel3);
        assertThat(metadata.readManifest(syncedGroup.getId()).group().groupKey()).isEqualTo(syncedGroup.getGroupKey());
        assertThat(metadata.readManifest(newGroup.getId()).group().groupKey()).isEqualTo(newGroup.getGroupKey());
        assertThat(Files.exists(formalA.resolve(rel1))).isTrue();
        assertThat(Files.exists(formalB.resolve(rel3))).isTrue();
        assertThat(Files.exists(formalA.resolve(rel3))).isFalse();
    }

    /**
     * 正式位置隔离与建库同一条口径（2026-11-19 独立复核补）：
     * 编辑正式位置比对整条系统缓存根，库 A 不能把正式资料改到库 B 的系统缓存子目录，反向同样拒绝。
     */
    @Test @Order(4)
    void formalLocationCannotLandInsideAnotherLibrarySystemCache() throws Exception {
        Path localB1 = Files.createDirectories(temp.resolve("local-b1"));
        Path formalB1 = Files.createDirectories(temp.resolve("formal-b1"));
        Path localB2 = Files.createDirectories(temp.resolve("local-b2"));
        Path formalB2 = Files.createDirectories(temp.resolve("formal-b2"));
        StorageNode nodeB1 = localNode("formal-b1-node", formalB1);
        StorageNode nodeB2 = localNode("formal-b2-node", formalB2);
        MediaLibrary libB1 = libraryRepo.save(MediaLibrary.builder()
                .name("隔离反例库B1").allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention(LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(nodeB1.getId()).formalMetadataRoot(formalB1.toString())
                .localMetadataRoot(localB1.toString())
                .displayOrder(0).isDefault(false).build());
        MediaLibrary libB2 = libraryRepo.save(MediaLibrary.builder()
                .name("隔离反例库B2").allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention(LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(nodeB2.getId()).formalMetadataRoot(formalB2.toString())
                .localMetadataRoot(localB2.toString())
                .displayOrder(0).isDefault(false).build());

        Path cacheBase = stores.cacheBase();
        Path cacheOfB1 = cacheBase.resolve(libB1.getId().toString());
        Path cacheOfB2 = cacheBase.resolve(libB2.getId().toString());

        // 反例 1：B1 想把正式位置改到 B2 的系统缓存子目录
        IllegalArgumentException intoOtherCache = assertThrows(IllegalArgumentException.class,
                () -> metadata.updateFormalLocation(libB1.getId(), nodeB2.getId(),
                        cacheOfB2.resolve("manifests").toString()));
        assertThat(intoOtherCache.getMessage()).contains("缓存");
        assertThat(libraryRepo.findById(libB1.getId()).orElseThrow().getFormalMetadataRoot())
                .isEqualTo(formalB1.toString());

        // 反例 2：反向，B2 改到 B1 的系统缓存子目录同样拒绝
        IllegalArgumentException reverse = assertThrows(IllegalArgumentException.class,
                () -> metadata.updateFormalLocation(libB2.getId(), nodeB1.getId(),
                        cacheOfB1.resolve("covers").toString()));
        assertThat(reverse.getMessage()).contains("缓存");
        assertThat(libraryRepo.findById(libB2.getId()).orElseThrow().getFormalMetadataRoot())
                .isEqualTo(formalB2.toString());

        // 反例 3：直接指到系统缓存根本身也拒绝
        assertThrows(IllegalArgumentException.class,
                () -> metadata.updateFormalLocation(libB1.getId(), nodeB1.getId(), cacheBase.toString()));

        // 正例仍在：A→B 的合法变更第 3 项已验证（历史清单留 A、新组写 B），此处确认库状态未被反例污染
        assertThat(libraryRepo.findById(library.getId()).orElseThrow().getFormalMetadataRoot())
                .isEqualTo(formalB.toString());
        // 反例不搬运任何文件
        assertThat(Files.exists(formalB1.resolve("manifests"))).isFalse();
        assertThat(Files.exists(formalB2.resolve("covers"))).isFalse();
    }

    /**
     * 统一预算回归改走生产策略入口（2026-11-19 回收反例修复）：
     * 设置保存在 app_settings、由 {@link LibraryMetadataCacheMaintenance#sweep} 按系统策略结算，
     * 断言实际缓存文件与剩余字节数，不再把 cutoff 传成 Long.MAX_VALUE 让容量分支失去区分力。
     * 彼此隔离的样本：每个场景开始前清掉其他库的缓存文件，统一预算只由本场景样本构成。
     */
    private void clearOtherLibraryCaches(Set<UUID> keepLibraryIds) {
        for (MediaLibrary lib : libraryRepo.findAll()) {
            if (keepLibraryIds.contains(lib.getId())) continue;
            for (CollectionGroup group : groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib.getId())) {
                stores.cache(lib).evict(rel(lib, group));
                Object cover = group.getAdoptedMetadata().get("coverRelativePath");
                if (cover instanceof String coverRel && !coverRel.isBlank()) stores.cache(lib).evict(coverRel);
            }
        }
    }

    private long systemCacheTotal() {
        long total = 0;
        for (MediaLibrary lib : libraryRepo.findAll()) total += cacheBytes(lib);
        return total;
    }

    /** 控制副本的最近使用时间（容量回收按它排序），不动文件内容与正式区。 */
    private void setCacheMtime(MediaLibrary lib, CollectionGroup group, long epochMillis) throws Exception {
        Files.setLastModifiedTime(stores.cache(lib).cacheRoot().resolve(rel(lib, group)),
                java.nio.file.attribute.FileTime.fromMillis(epochMillis));
    }

    private long manifestCacheBytes(MediaLibrary lib, CollectionGroup group) throws Exception {
        return Files.size(stores.cache(lib).cacheRoot().resolve(rel(lib, group)));
    }

    private MediaLibrary isolatedLibrary(String name, Path local, Path formal, StorageNode node) {
        return libraryRepo.save(MediaLibrary.builder()
                .name(name).allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention(LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(node.getId()).formalMetadataRoot(formal.toString())
                .localMetadataRoot(local.toString())
                .displayOrder(0).isDefault(false).build());
    }

    /**
     * 场景一：保留天数为 0、总量未超限——只按容量回收，正常副本一个都不能被误判过期。
     * 修复前 expiryCutoffMillis 在保留天数 0 时返回 Long.MAX_VALUE，全部副本满足
     * lastUsed &lt; cutoff 而被整批回收；本用例在修复前必然失败。
     */
    @Test @Order(5)
    void zeroRetentionUnderBudgetKeepsEveryRebuildableCopy() throws Exception {
        Path local = Files.createDirectories(temp.resolve("zero-local"));
        Path formal = Files.createDirectories(temp.resolve("zero-formal"));
        StorageNode node = localNode("zero-formal-node", formal);
        MediaLibrary lib = isolatedLibrary("零保留天数库", local, formal, node);
        CollectionGroup e1 = createGroup(lib, "zero-e1", "零保留样本一");
        CollectionGroup e2 = createGroup(lib, "zero-e2", "零保留样本二");
        assertThat(metadata.syncManifest(e1.getId()).get("syncState")).isEqualTo("SYNCED");
        assertThat(metadata.syncManifest(e2.getId()).get("syncState")).isEqualTo("SYNCED");
        clearOtherLibraryCaches(Set.of(lib.getId()));
        long total = systemCacheTotal();
        assertThat(total).isGreaterThan(0L);

        // 生产策略入口：保存保留天数 0 的系统缓存策略并立即回收一次
        cacheSettings.save(new LibraryMetadataCachePolicy(true, total, 0, true));
        LibraryMetadataCacheMaintenance.SweepReport report = cacheMaintenance.sweep();
        assertThat(report.state()).isEqualTo("DONE");
        assertThat(report.evictedGroups()).isZero();
        assertThat(report.evictedFiles()).isZero();
        assertThat(report.evictedBytes()).isZero();
        assertThat(report.remainingBytes()).isEqualTo(total);
        assertThat(report.overBudget()).isFalse();
        // 实际文件与库行登记均未动
        Path root = stores.cache(lib).cacheRoot();
        assertThat(Files.exists(root.resolve(rel(lib, e1)))).isTrue();
        assertThat(Files.exists(root.resolve(rel(lib, e2)))).isTrue();
        assertThat(groupRepo.findById(e1.getId()).orElseThrow().getCachedManifestPath()).isNotNull();
        assertThat(metadata.readManifest(e1.getId()).group().groupKey()).isEqualTo("zero-e1");
    }

    /**
     * 场景二：两库各自未超限、合计超限、样本均未过期——回收到预算内即停，受保护副本保留。
     * 库 G 的两组用长题名放大字节数，保证“各自在额度内”与“需要释放恰好两份”同时成立。
     */
    @Test @Order(6)
    void capacitySweepStopsAtUnifiedBudgetAndKeepsProtectedCopies() throws Exception {
        Path localF = Files.createDirectories(temp.resolve("cap-local-f"));
        Path formalF = Files.createDirectories(temp.resolve("cap-formal-f"));
        Path localG = Files.createDirectories(temp.resolve("cap-local-g"));
        Path formalG = Files.createDirectories(temp.resolve("cap-formal-g"));
        StorageNode nodeF = localNode("cap-formal-f-node", formalF);
        StorageNode nodeG = localNode("cap-formal-g-node", formalG);
        MediaLibrary libF = isolatedLibrary("容量预算库F", localF, formalF, nodeF);
        MediaLibrary libG = isolatedLibrary("容量预算库G", localG, formalG, nodeG);
        String longTitle = "受".repeat(400);
        CollectionGroup f1 = createGroup(libF, "cap-f1", "容量F一");
        CollectionGroup f2 = createGroup(libF, "cap-f2", "容量F二");
        CollectionGroup g1 = createGroup(libG, "cap-g1", longTitle + "容量G一");
        CollectionGroup g2 = createGroup(libG, "cap-g2", longTitle + "容量G二");
        for (CollectionGroup group : List.of(f1, f2, g1, g2)) {
            assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");
        }
        // G 的第二组待同步：统一预算回收必须保护它
        g2.setSyncState(LibraryEnums.SyncState.PENDING_SYNC);
        groupRepo.save(g2);
        long now = System.currentTimeMillis();
        setCacheMtime(libF, f1, now - 3 * 60 * 60 * 1000L);
        setCacheMtime(libF, f2, now - 2 * 60 * 60 * 1000L);
        setCacheMtime(libG, g1, now - 60 * 60 * 1000L);
        clearOtherLibraryCaches(Set.of(libF.getId(), libG.getId()));
        long bytesF1 = manifestCacheBytes(libF, f1), bytesF2 = manifestCacheBytes(libF, f2);
        long bytesG1 = manifestCacheBytes(libG, g1), bytesG2 = manifestCacheBytes(libG, g2);
        // 预算＝G 库全部字节＋1：两库各自在额度内，合计超限，且释放最旧两份（F1、F2）后恰好回到预算内
        long budget = bytesG1 + bytesG2 + 1;
        assertThat(bytesF1 + bytesF2).isLessThanOrEqualTo(budget);
        assertThat(bytesG1 + bytesG2).isLessThanOrEqualTo(budget);
        assertThat(bytesF1 + bytesF2 + bytesG1 + bytesG2).isGreaterThan(budget);

        cacheSettings.save(new LibraryMetadataCachePolicy(true, budget, 0, true));
        LibraryMetadataCacheMaintenance.SweepReport report = cacheMaintenance.sweep();
        assertThat(report.state()).isEqualTo("DONE");
        // 回收到预算内即停：释放最旧的 F1、F2 两份后停止，不再多删
        assertThat(report.evictedGroups()).isEqualTo(2);
        assertThat(report.evictedFiles()).isEqualTo(2);
        assertThat(report.evictedBytes()).isEqualTo(bytesF1 + bytesF2);
        assertThat(report.remainingBytes()).isEqualTo(bytesG1 + bytesG2);
        assertThat(report.overBudget()).isFalse();
        assertThat(report.protectedGroups()).isGreaterThanOrEqualTo(1);
        // 实际文件断言：F1/F2 缓存文件已删，未过期的 G1 与受保护的 G2 仍在
        Path rootF = stores.cache(libF).cacheRoot(), rootG = stores.cache(libG).cacheRoot();
        assertThat(Files.exists(rootF.resolve(rel(libF, f1)))).isFalse();
        assertThat(Files.exists(rootF.resolve(rel(libF, f2)))).isFalse();
        assertThat(Files.exists(rootG.resolve(rel(libG, g1)))).isTrue();
        assertThat(Files.exists(rootG.resolve(rel(libG, g2)))).isTrue();
        assertThat(groupRepo.findById(f1.getId()).orElseThrow().getCachedManifestPath()).isNull();
        assertThat(groupRepo.findById(g1.getId()).orElseThrow().getCachedManifestPath()).isNotNull();
        // 幸存副本回读正常
        assertThat(metadata.readManifest(g1.getId()).group().groupKey()).isEqualTo("cap-g1");
    }

    /**
     * 场景三：开启非零保留天数、总量未超限——只回收已过期且可重建的副本；
     * 未过期的副本与时间上已过期但受保护（待同步）的副本都保留。
     */
    @Test @Order(7)
    void retentionDaysSweepEvictsOnlyExpiredRebuildableCopies() throws Exception {
        Path local = Files.createDirectories(temp.resolve("ret-local"));
        Path formal = Files.createDirectories(temp.resolve("ret-formal"));
        StorageNode node = localNode("ret-formal-node", formal);
        MediaLibrary lib = isolatedLibrary("保留天数库", local, formal, node);
        CollectionGroup stale = createGroup(lib, "ret-stale", "已过期可重建样本");
        CollectionGroup fresh = createGroup(lib, "ret-fresh", "未过期样本");
        CollectionGroup staleProtected = createGroup(lib, "ret-protected", "已过期但待同步样本");
        for (CollectionGroup group : List.of(stale, fresh, staleProtected)) {
            assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");
        }
        staleProtected.setSyncState(LibraryEnums.SyncState.PENDING_SYNC);
        groupRepo.save(staleProtected);
        long now = System.currentTimeMillis();
        setCacheMtime(lib, stale, now - 10L * 24 * 60 * 60 * 1000);
        setCacheMtime(lib, staleProtected, now - 10L * 24 * 60 * 60 * 1000);
        setCacheMtime(lib, fresh, now);
        clearOtherLibraryCaches(Set.of(lib.getId()));
        long bytesStale = manifestCacheBytes(lib, stale);
        long bytesFresh = manifestCacheBytes(lib, fresh);
        long bytesProtected = manifestCacheBytes(lib, staleProtected);
        long budget = bytesStale + bytesFresh + bytesProtected;
        assertThat(budget).isGreaterThan(0L);

        cacheSettings.save(new LibraryMetadataCachePolicy(true, budget, 7, true));
        LibraryMetadataCacheMaintenance.SweepReport report = cacheMaintenance.sweep();
        assertThat(report.state()).isEqualTo("DONE");
        assertThat(report.evictedGroups()).isEqualTo(1);
        assertThat(report.evictedBytes()).isEqualTo(bytesStale);
        assertThat(report.remainingBytes()).isEqualTo(bytesFresh + bytesProtected);
        assertThat(report.overBudget()).isFalse();
        Path root = stores.cache(lib).cacheRoot();
        assertThat(Files.exists(root.resolve(rel(lib, stale)))).isFalse();
        assertThat(Files.exists(root.resolve(rel(lib, fresh)))).isTrue();
        assertThat(Files.exists(root.resolve(rel(lib, staleProtected)))).isTrue();
        assertThat(metadata.readManifest(fresh.getId()).group().groupKey()).isEqualTo("ret-fresh");
    }

    /**
     * 场景四：跨库全局最久未用先释放。A旧 → B中 → A新 三份样本、需要腾出两份时，
     * 必须释放 A旧 与 B中、保留 A新——按库分批处理会先删 A 库较新的 A新 而留下 B 库更旧的 B中。
     */
    @Test @Order(8)
    void crossLibraryEvictionFollowsGlobalLeastRecentlyUsedOrder() throws Exception {
        Path localA = Files.createDirectories(temp.resolve("order-local-a"));
        Path formalA2 = Files.createDirectories(temp.resolve("order-formal-a"));
        Path localB = Files.createDirectories(temp.resolve("order-local-b"));
        Path formalB2 = Files.createDirectories(temp.resolve("order-formal-b"));
        StorageNode nodeA2 = localNode("order-formal-a-node", formalA2);
        StorageNode nodeB2 = localNode("order-formal-b-node", formalB2);
        MediaLibrary libA = isolatedLibrary("跨库顺序库甲", localA, formalA2, nodeA2);
        MediaLibrary libB = isolatedLibrary("跨库顺序库乙", localB, formalB2, nodeB2);
        CollectionGroup oldInA = createGroup(libA, "order-a-old", "跨库顺序样本一");
        CollectionGroup middleInB = createGroup(libB, "order-b-mid", "跨库顺序样本二");
        CollectionGroup newestInA = createGroup(libA, "order-a-new", "跨库顺序样本三");
        for (CollectionGroup group : List.of(oldInA, middleInB, newestInA)) {
            assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");
        }
        long now = System.currentTimeMillis();
        setCacheMtime(libA, oldInA, now - 3 * 60 * 60 * 1000L);
        setCacheMtime(libB, middleInB, now - 2 * 60 * 60 * 1000L);
        setCacheMtime(libA, newestInA, now - 60 * 60 * 1000L);
        clearOtherLibraryCaches(Set.of(libA.getId(), libB.getId()));
        long bytesOld = manifestCacheBytes(libA, oldInA);
        long bytesMid = manifestCacheBytes(libB, middleInB);
        long bytesNew = manifestCacheBytes(libA, newestInA);
        // 预算＝A新字节＋1：仅释放最旧一份不够，必须腾两份
        long budget = bytesNew + 1;
        assertThat(bytesOld + bytesMid + bytesNew).isGreaterThan(budget);
        assertThat(bytesMid + bytesNew).isGreaterThan(budget);

        cacheSettings.save(new LibraryMetadataCachePolicy(true, budget, 0, true));
        LibraryMetadataCacheMaintenance.SweepReport report = cacheMaintenance.sweep();
        assertThat(report.state()).isEqualTo("DONE");
        // 全局顺序 A旧 → B中 → A新：释放前两份，保留 A新
        assertThat(report.evictedGroups()).isEqualTo(2);
        assertThat(report.evictedBytes()).isEqualTo(bytesOld + bytesMid);
        assertThat(report.remainingBytes()).isEqualTo(bytesNew);
        assertThat(report.overBudget()).isFalse();
        Path rootA = stores.cache(libA).cacheRoot(), rootB = stores.cache(libB).cacheRoot();
        assertThat(Files.exists(rootA.resolve(rel(libA, oldInA)))).isFalse();
        assertThat(Files.exists(rootB.resolve(rel(libB, middleInB)))).isFalse();
        assertThat(Files.exists(rootA.resolve(rel(libA, newestInA)))).isTrue();
        assertThat(groupRepo.findById(newestInA.getId()).orElseThrow().getCachedManifestPath()).isNotNull();
        assertThat(groupRepo.findById(middleInB.getId()).orElseThrow().getCachedManifestPath()).isNull();
    }

    /**
     * 受保护副本本身已超额度：保留数据，并如实报告仍超限（不能把“回收跑完”写成“已合规”）。
     * 同样走生产策略入口，不再把 cutoff 传成 Long.MAX_VALUE。
     */
    @Test @Order(9)
    void protectedCopiesOverBudgetAreKeptAndReportedAsStillOver() throws Exception {
        long total = 0;
        for (MediaLibrary lib : libraryRepo.findAll()) {
            for (CollectionGroup group : groupRepo.findByLibraryIdOrderByTitleAscCreatedAtAsc(lib.getId())) {
                group.setSyncState(LibraryEnums.SyncState.PENDING_SYNC);
                groupRepo.save(group);
            }
            total += cacheBytes(lib);
        }
        assertThat(total).isGreaterThan(0L);

        cacheSettings.save(new LibraryMetadataCachePolicy(true, 1L, 0, true));
        LibraryMetadataCacheMaintenance.SweepReport report = cacheMaintenance.sweep();
        assertThat(report.state()).isEqualTo("DONE");
        assertThat(report.evictedGroups()).isZero();
        assertThat(report.overBudget()).isTrue();
        assertThat(report.overBudgetBytes()).isGreaterThan(0L);
        assertThat(report.remainingBytes()).isEqualTo(total);

        long after = 0;
        for (MediaLibrary lib : libraryRepo.findAll()) after += cacheBytes(lib);
        assertThat(after).isEqualTo(total);
    }

    private long cacheBytes(MediaLibrary lib) {
        return stores.cache(lib).files().stream()
                .mapToLong(com.unifiedmedia.cms.library.store.LocalMetadataCache.Entry::bytes).sum();
    }
}
