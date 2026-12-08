package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryKeys;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

/**
 * 统一预算整批回收的三个并发收口（REQ-LIBRARY-01 复核 P2 收口，2026-11-19）。
 *
 * <p>用真实 PostgreSQL、真实临时文件与生产回收/读取路径（{@code sweepAll}＋{@code readManifestBytes}），
 * 以 Mockito spy 在协调器与组仓库入口放可控同步点（不用 sleep 碰时序），确定性固定三个交错：
 * <ul>
 *   <li><b>盘点窗口回填漏计</b>：盘点完成后、批次加锁前，普通读取用生产路径回填一份新副本。
 *       旧实现按盘点口径结算——窗口副本不计入，结果回到预算内的结论失真，磁盘实际仍超限。
 *       修复后批内重扫本地缓存索引：窗口副本计入容量决策与结算，remainingBytes／overBudget
 *       与磁盘一致；预算内即停，窗口副本本身不参与本轮删除。</li>
 *   <li><b>批中读不得复活刚删副本</b>：放行时机在「首份副本已删除且批次确实持有写锁」——
 *       组仓库首候选登记保存前后（保存接口方法不能 callRealMethod，经未打桩的 {@code saveAll}
 *       委托真实仓库，持久化路径不变）。读者此刻进入只能等整批结束：正式资料照常回读、
 *       回填确实发起但被世代门控丢弃；世代只在整批结束、释放写锁前统一推进（按库隔离），
 *       不会因某库世代提前推进而放行中途读者。回退为「每组删除后即推进世代」的实现即红。</li>
 *   <li><b>部分删除失败也必须使旧回填失效</b>：首份删除成功、第二份同组清单已删而封面删除
 *       抛错（真实文件系统权限：封面目录去写权限）。受影响库在首个有副作用的删除前登记，
 *       异常退出同样在释放写锁前推进世代——批中旧读请求不能复活已删副本；结果如实结算
 *       （已删文件、剩余占用与磁盘一致）并保留原始原因，状态 FAILED，不声称副本全未变化。</li>
 *   <li><b>多根部分删除的异常路径结算</b>（复核 P2 收口二）：同一相对路径在系统缓存与旧库
 *       历史缓存各有一份副本，系统位置删除成功、历史位置删除失败。旧实现把「已删 1 个文件、
 *       释放 0 字节、剩余按清理前最大值口径」当结算——磁盘实际只剩历史小副本。修复后异常路径
 *       也结算已发生的删除：文件数按实际删除件数、预算字节按同一口径（同一相对路径取最大值）
 *       比较清理前后，剩余占用与磁盘一致，失败原因保留。</li>
 *   <li><b>世代推进窗口内的读取不得复活刚删副本</b>（复核 P2 收口二）：批次删除全部完成后、
 *       释放写锁前逐库推进世代——「A 已推进、B 尚未推进、写锁仍持有」时发起的 A 库读取，
 *       旧实现拿到已推进的新世代，解锁后回填被放行，把刚删副本写回。修复后写锁持有期间发起的
 *       读取一律拿不可回填票根：正式资料照常回读、回填确实发起但被丢弃；批次真正解锁后
 *       发起的新读取照常回填。同步点卡在首个 {@code advanceAffectedEpoch} 真实推进后。</li>
 * </ul>
 * 线程错误一律传回主测试断言；临时缓存根放在随测试类清理的 {@link TempDir} 下。
 * 本用例不依赖元数据 Redis：查询缓存禁用、连接地址置空（懒连接不发起任何调用）。
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestExecutionListeners(listeners = LibraryCacheSweepBatchConcurrencyIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LibraryCacheSweepBatchConcurrencyIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_lib_sweep_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(LibraryCacheSweepBatchConcurrencyIT::dropDb));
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
        // 本用例不需要元数据 Redis：查询缓存禁用、连接地址置空（懒连接不会发起任何 Redis 调用）。
        r.add("cms.metadata-cache.enabled", () -> "false");
        r.add("cms.metadata-cache.redis-host", () -> "");
        // 临时缓存根放在随测试类自动清理的 TempDir 下，不散落系统临时目录。
        r.add("cms.library.cache.root", () -> temp.resolve("system-cache-root").toString());
    }

    /** 静态 TempDir 在首个测试加载 Spring 上下文前就绪，缓存根随类清理。 */
    @TempDir static Path temp;

    @Autowired CollectionMetadataService metadata;
    @Autowired LibraryStoreFactory stores;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired StorageNodeRepository nodeRepo;
    @org.springframework.boot.test.mock.mockito.SpyBean CollectionGroupRepository groupRepo;
    @org.springframework.boot.test.mock.mockito.SpyBean LibraryCacheCoordinator cacheCoordinator;

    // ------------------------------------------------------------------ 交错一：盘点窗口回填漏计

    /**
     * 盘点（含慢速远端保护校验）在锁外完成，批次加锁前是窗口期：此刻普通读取回填 A 库新副本。
     * 旧实现按盘点口径结算：只删 B、报 remainingBytes=0、overBudget=false，磁盘实际仍有 A 副本。
     * 修复后批内重扫本地缓存索引：窗口副本计入本轮占用——容量决策与最终结算同用批内有效占用。
     */
    @Test @Order(1)
    void censusWindowBackfillBeforeLockIsCountedAndSettlementMatchesDisk() throws Exception {
        Path formal = Files.createDirectories(temp.resolve("w1-formal"));
        StorageNode node = localNode("w1-formal-node", formal);
        MediaLibrary libA = newLibrary("窗口回填库A", temp.resolve("w1-local-a"), formal, node);
        MediaLibrary libB = newLibrary("窗口回填库B", temp.resolve("w1-local-b"), formal, node);
        CollectionGroup groupA = createGroup(libA, "w1-a", "窗口A组");
        CollectionGroup groupB1 = createGroup(libB, "w1-b1", "窗口B组一");
        CollectionGroup groupB2 = createGroup(libB, "w1-b2", "窗口B组二");
        assertThat(metadata.syncManifest(groupA.getId()).get("syncState")).isEqualTo("SYNCED");
        assertThat(metadata.syncManifest(groupB1.getId()).get("syncState")).isEqualTo("SYNCED");
        assertThat(metadata.syncManifest(groupB2.getId()).get("syncState")).isEqualTo("SYNCED");
        // 盘点开始时 A 只有正式副本、没有缓存副本：A 不进候选；读者将在窗口期把它回填出来。
        assertThat(stores.cache(libA).evict(rel(libA, groupA))).isTrue();

        byte[] manifestA = Files.readAllBytes(formal.resolve(rel(libA, groupA)));
        Path fileB1 = stores.cache(libB).cacheRoot().resolve(rel(libB, groupB1));
        Path fileB2 = stores.cache(libB).cacheRoot().resolve(rel(libB, groupB2));
        long b1Bytes = Files.size(fileB1), b2Bytes = Files.size(fileB2);
        setOlder(fileB1, 4000);
        setOlder(fileB2, 2000);
        long budget = b2Bytes;

        CountDownLatch censusDone = new CountDownLatch(1);
        CountDownLatch readerDone = new CountDownLatch(1);
        doAnswer(invocation -> {
            // 窗口期：盘点已完成、批次尚未加锁——放行读者完成回填，再让批次进入排他临界区。
            censusDone.countDown();
            assertThat(readerDone.await(30, TimeUnit.SECONDS))
                    .as("窗口期读者应完成生产读取路径的回填").isTrue();
            return invocation.callRealMethod();
        }).when(cacheCoordinator).runBatchEviction(any(), any(Runnable.class));

        AtomicReference<Map<String, Object>> sweepReport = new AtomicReference<>();
        AtomicReference<byte[]> windowRead = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread sweep = new Thread(() -> {
            try { sweepReport.set(metadata.sweepAll(Long.MIN_VALUE, budget)); }
            catch (Throwable t) { failure.set(t); }
        });
        Thread reader = new Thread(() -> {
            try {
                assertThat(censusDone.await(30, TimeUnit.SECONDS)).isTrue();
                windowRead.set(metadata.readManifestBytes(groupA.getId()));
                readerDone.countDown();
            } catch (Throwable t) { failure.set(t); }
        });
        sweep.start();
        reader.start();
        sweep.join(60_000);
        reader.join(60_000);
        assertThat(failure.get()).as("并发交错不得抛错").isNull();
    assertThat(windowRead.get()).as("窗口期读取必须回读正式资料").containsExactly(manifestA);

    Map<String, Object> report = sweepReport.get();
    assertThat(report).isNotNull();
    Path fileA = stores.cache(libA).cacheRoot().resolve(rel(libA, groupA));
    assertThat(Files.exists(fileA)).as("窗口期回填的副本必须被计入（非候选，保留在磁盘）").isTrue();
    assertThat(Files.exists(fileB1)).as("最久未用候选必须释放").isFalse();
    assertThat(Files.exists(fileB2))
            .as("批内有效占用仍超预算时不得按盘点口径提前停手").isFalse();
    long diskBytes = allCacheBytesOnDisk();
    long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
    assertThat(reportedRemaining)
            .as("结算剩余必须等于批次结束时的磁盘字节（含窗口期回填的副本）: remaining=%d disk=%d budget=%d",
                    reportedRemaining, diskBytes, budget)
            .isEqualTo(diskBytes);
    assertThat(diskBytes).as("磁盘应只剩窗口期回填的 A 副本: disk=%d", diskBytes)
            .isEqualTo(manifestA.length);
    assertThat(report.get("overBudget")).as("overBudget 必须按磁盘字节判定")
            .isEqualTo(diskBytes > budget);
    assertThat(report.get("state")).isEqualTo("DONE");
    assertThat(report.get("evictedGroups")).isEqualTo(2);
    assertThat(((Number) report.get("evictedBytes")).longValue()).isEqualTo(b1Bytes + b2Bytes);
}

// ------------------------------------------------------------------ 交错二：批中读不得复活刚删副本

/**
 * 复核 P2 收口反例形态：批次清理 A、B 两库——A 库世代已推进、B 尚未推进且批次仍持锁，
 * 此刻进入的 A 库读请求拿到新世代快照，整批结束后把刚删的 A 副本回填回来。
 * 契约：回填资格以整批完成为界——受影响库世代只在批次结束、释放写锁前统一推进（按库隔离），
 * 批中读者只能等整批结束：正式资料照常回读、回填确实发起但被世代门控丢弃，结算与磁盘一致。
 * 放行时机在「首份副本已删除且批次确实持有写锁」（第二候选登记保存时，A、B 均已删除）：
 * 「每组删除完该库即推进世代」的实现即红——批中读者按新世代复活 A 副本。
 */
@Test @Order(2)
void midBatchReadAfterFirstDeletionReadsFormalAndCannotBackfill() throws Exception {
    Path formal = Files.createDirectories(temp.resolve("w2-formal"));
    StorageNode node = localNode("w2-formal-node", formal);
    MediaLibrary libA = newLibrary("批中读库A", temp.resolve("w2-local-a"), formal, node);
    MediaLibrary libB = newLibrary("批中读库B", temp.resolve("w2-local-b"), formal, node);
    CollectionGroup first = createGroup(libA, "w2-first", "批中读组A一");
    CollectionGroup second = createGroup(libB, "w2-second", "批中读组B二");
    assertThat(metadata.syncManifest(first.getId()).get("syncState")).isEqualTo("SYNCED");
    assertThat(metadata.syncManifest(second.getId()).get("syncState")).isEqualTo("SYNCED");

    Path fileFirst = stores.cache(libA).cacheRoot().resolve(rel(libA, first));
    Path fileSecond = stores.cache(libB).cacheRoot().resolve(rel(libB, second));
    byte[] manifestBytes = Files.readAllBytes(fileFirst);
    long bytesFirst = Files.size(fileFirst), bytesSecond = Files.size(fileSecond);
    // 确定删除顺序：A 先删（更久未用）——「每库删完即推进世代」的天真实现此刻已推进 A 世代，
    // 而 B 尚未处理、批次仍持锁：A 库读请求在这时进入即拿到新世代快照。
    setOlder(fileFirst, 4000);
    setOlder(fileSecond, 2000);

    CountDownLatch readerGo = new CountDownLatch(1);
    CountDownLatch readerAtLock = new CountDownLatch(1);
    CountDownLatch readerInside = new CountDownLatch(1);
    CountDownLatch readerFinished = new CountDownLatch(1);
    AtomicInteger batchSaves = new AtomicInteger();
    AtomicInteger backfillAttempts = new AtomicInteger();
    // 同步点修正：放行时机改在首份副本已删除、批次确实持有写锁时——首候选登记保存前后。
    // save 是仓库接口方法，不能 callRealMethod；经未被桩的 saveAll 委托真实仓库，
    // 同一事务、同一批内临界区完成持久化，生产回收路径不变。
    doAnswer(invocation -> {
        CollectionGroup saved = invocation.getArgument(0);
        if (batchSaves.incrementAndGet() == 2) {
            // 首份副本（A）已删除且批次确实持有写锁（B 亦已删除）时放行 A 库读请求：
            // 天真实现此刻 A 世代已推进——读者拿到新世代，整批结束后即复活 A 副本。
            readerGo.countDown();
            assertThat(readerAtLock.await(30, TimeUnit.SECONDS))
                    .as("读者应已在批次持写锁时取好世代快照并走到读临界区").isTrue();
            assertThat(readerInside.await(200, TimeUnit.MILLISECONDS))
                    .as("批次持写锁期间读者必须阻塞在读临界区外").isFalse();
        }
        return groupRepo.saveAll(List.of(saved)).get(0);
    }).when(groupRepo).save(any(CollectionGroup.class));
    doAnswer(invocation -> {
        readerAtLock.countDown();
        return invocation.callRealMethod();
    }).when(cacheCoordinator).enterRead();
    doAnswer(invocation -> {
        backfillAttempts.incrementAndGet();
        readerInside.countDown();
        return invocation.callRealMethod();
    }).when(cacheCoordinator).backfill(any(), any(), anyLong(), any(), any());

    AtomicReference<Map<String, Object>> sweepReport = new AtomicReference<>();
    AtomicReference<byte[]> readDuringBatch = new AtomicReference<>();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread sweep = new Thread(() -> {
        try { sweepReport.set(metadata.sweepAll(Long.MIN_VALUE, 0L)); }
        catch (Throwable t) { failure.set(t); }
    });
    Thread reader = new Thread(() -> {
        try {
            assertThat(readerGo.await(30, TimeUnit.SECONDS)).isTrue();
            // 批次持锁期间发起的 A 库读请求：走生产读取路径，必须拿到正式资料。
            readDuringBatch.set(metadata.readManifestBytes(first.getId()));
            readerFinished.countDown();
        } catch (Throwable t) { failure.set(t); }
    });
    sweep.start();
    reader.start();
    sweep.join(60_000);
    reader.join(60_000);
    assertThat(failure.get()).as("并发交错不得抛错").isNull();
    assertThat(readerFinished.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(readDuringBatch.get()).as("批中读必须从正式位置返回清单字节")
            .containsExactly(manifestBytes);
    assertThat(backfillAttempts.get())
            .as("批中读确实发起过回填（随后被世代门控丢弃）").isGreaterThanOrEqualTo(1);

    Map<String, Object> report = sweepReport.get();
    assertThat(report).isNotNull();
    long diskBytes = allCacheBytesOnDisk();
    long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
    assertThat(diskBytes).as("结算剩余字节必须等于批次结束时的磁盘字节（批中读不得复活已删副本）: remaining=%d disk=%d",
                    reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
    assertThat(report.get("overBudget")).as("overBudget 必须按磁盘字节判定")
            .isEqualTo(diskBytes > 0L);
    assertThat(reportedRemaining).as("预算 0 时全部可重建副本都应释放").isZero();
    assertThat(((Number) report.get("evictedGroups")).intValue()).isGreaterThanOrEqualTo(2);
    assertThat(((Number) report.get("evictedBytes")).longValue())
            .isGreaterThanOrEqualTo(bytesFirst + bytesSecond);
    assertThat(Files.exists(fileFirst)).as("批中读不得复活已删除的首份副本").isFalse();
    assertThat(Files.exists(fileSecond)).isFalse();

    // 整批结束后新发起的读取：正常回读正式资料并回填。
    byte[] afterSweep = metadata.readManifestBytes(first.getId());
    assertThat(afterSweep).containsExactly(manifestBytes);
    assertThat(Files.exists(fileFirst)).as("清理后的新读取应正常回填缓存").isTrue();
}

// ------------------------------------------------------------------ 交错三：部分删除失败仍使旧回填失效

/**
 * 首份删除成功、第二份同组清单已删而封面删除抛错（真实文件系统权限）：
 * 受影响库在首个有副作用的删除前登记，异常退出也在释放写锁前推进世代——
 * 批中旧读请求不能复活已删副本；结算如实上报已删文件与剩余占用，保留原始原因，状态 FAILED。
 */
@Test @Order(3)
void partialDeletionFailureStillInvalidatesStaleReadersAndSettlesHonestNumbers() throws Exception {
    Path formal = Files.createDirectories(temp.resolve("w3-formal"));
    StorageNode node = localNode("w3-formal-node", formal);
    MediaLibrary library = newLibrary("部分失败库", temp.resolve("w3-local"), formal, node);
    CollectionGroup first = createGroup(library, "w3-first", "部分失败组一");
    CollectionGroup second = createGroup(library, "w3-second", "部分失败组二");
    assertThat(metadata.syncManifest(first.getId()).get("syncState")).isEqualTo("SYNCED");
    assertThat(metadata.syncManifest(second.getId()).get("syncState")).isEqualTo("SYNCED");
    // 第二组带封面：同组两份文件，制造「清单已删、封面删除失败」的部分删除。
    Map<String, Object> coverResult = metadata.storeCover(second.getId(),
            "封面字节".getBytes(StandardCharsets.UTF_8), "jpg");
    String coverRel = (String) coverResult.get("coverRelativePath");

    Path fileFirst = stores.cache(library).cacheRoot().resolve(rel(library, first));
    Path fileSecondManifest = stores.cache(library).cacheRoot().resolve(rel(library, second));
    Path fileSecondCover = stores.cache(library).cacheRoot().resolve(coverRel);
    assertThat(Files.exists(fileSecondCover)).isTrue();
    byte[] manifestBytesFirst = Files.readAllBytes(fileFirst);
    long bytesFirst = Files.size(fileFirst);
    long bytesSecondManifest = Files.size(fileSecondManifest);
    long bytesSecondCover = Files.size(fileSecondCover);
    setOlder(fileFirst, 6000);
    setOlder(fileSecondManifest, 4000);
    setOlder(fileSecondCover, 4000);
    Path coverDir = fileSecondCover.getParent();
    // 批次前已有占用（前序用例残留的候选副本）也计入结算，断言用差值口径避免耦合用例顺序。
    long preexistingDiskBytes = allCacheBytesOnDisk();

    CountDownLatch readerGo = new CountDownLatch(1);
    CountDownLatch readerAtLock = new CountDownLatch(1);
    CountDownLatch readerInside = new CountDownLatch(1);
    CountDownLatch readerFinished = new CountDownLatch(1);
    AtomicInteger batchSaves = new AtomicInteger();
    doAnswer(invocation -> {
        CollectionGroup saved = invocation.getArgument(0);
        if (batchSaves.incrementAndGet() == 1) {
            // 首份已删、批次持锁：撤掉封面目录写权限，第二组将删到一半抛错
            // （清单已删、封面删除失败）——真实文件系统权限制造失败，不引入 mock。
            Files.setPosixFilePermissions(coverDir, PosixFilePermissions.fromString("r-xr-xr-x"));
            readerGo.countDown();
            assertThat(readerAtLock.await(30, TimeUnit.SECONDS))
                    .as("读者应已在批次持写锁时取好世代快照并走到读临界区").isTrue();
            assertThat(readerInside.await(200, TimeUnit.MILLISECONDS))
                    .as("批次持写锁期间读者必须阻塞在读临界区外").isFalse();
        }
        return groupRepo.saveAll(List.of(saved)).get(0);
    }).when(groupRepo).save(any(CollectionGroup.class));
    doAnswer(invocation -> {
        readerAtLock.countDown();
        return invocation.callRealMethod();
    }).when(cacheCoordinator).enterRead();
    doAnswer(invocation -> {
        readerInside.countDown();
        return invocation.callRealMethod();
    }).when(cacheCoordinator).backfill(any(), any(), anyLong(), any(), any());

    AtomicReference<Map<String, Object>> sweepReport = new AtomicReference<>();
    AtomicReference<byte[]> readDuringBatch = new AtomicReference<>();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread sweep = new Thread(() -> {
        try { sweepReport.set(metadata.sweepAll(Long.MIN_VALUE, 0L)); }
        catch (Throwable t) { failure.set(t); }
    });
    Thread reader = new Thread(() -> {
        try {
            assertThat(readerGo.await(30, TimeUnit.SECONDS)).isTrue();
            readDuringBatch.set(metadata.readManifestBytes(first.getId()));
            readerFinished.countDown();
        } catch (Throwable t) { failure.set(t); }
    });
    sweep.start();
    reader.start();
    sweep.join(60_000);
    reader.join(60_000);
    try {
        assertThat(failure.get()).as("部分删除失败应作为结算结果返回，不得向上抛断整个请求").isNull();
        assertThat(readerFinished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(readDuringBatch.get()).as("批中读必须从正式位置返回清单字节")
                .containsExactly(manifestBytesFirst);

        Map<String, Object> report = sweepReport.get();
        assertThat(report).isNotNull();
        assertThat(report.get("state")).as("部分删除失败必须显式标记 FAILED").isEqualTo("FAILED");
        assertThat(String.valueOf(report.get("detail")))
                .as("必须保留原始失败原因").contains("整批回收中断");
        // 部分删除如实上报：不声称副本全未变化。
        assertThat(((Number) report.get("evicted")).intValue())
                .as("首组清单＋第二组清单确已删除").isEqualTo(2);
        assertThat(((Number) report.get("evictedGroups")).intValue()).isEqualTo(2);
        assertThat(((Number) report.get("evictedBytes")).longValue())
                .isEqualTo(bytesFirst + bytesSecondManifest);
        assertThat(Files.exists(fileFirst)).as("部分失败后旧读请求不得复活已删首组").isFalse();
        assertThat(Files.exists(fileSecondManifest)).as("抛错前该清单已被真实删除").isFalse();
        assertThat(Files.exists(fileSecondCover)).as("删除失败的封面必须保留在磁盘").isTrue();

        long diskBytes = allCacheBytesOnDisk();
        long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
        assertThat(diskBytes).as("中断后的结算剩余必须等于实际磁盘字节（含删除失败的封面）: remaining=%d disk=%d",
                reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
        assertThat(diskBytes).as("磁盘应只剩封面与前序未处理到的候选: disk=%d cover=%d",
                diskBytes, bytesSecondCover)
                .isEqualTo(preexistingDiskBytes - bytesFirst - bytesSecondManifest);
        assertThat(report.get("overBudget")).isEqualTo(diskBytes > 0L);
    } finally {
        // 恢复目录权限，让 TempDir 清理可以删除残留文件。
        Files.setPosixFilePermissions(coverDir, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}

// ------------------------------------------------------------------ 交错四：多根部分删除的异常路径结算

/**
 * 复核 P2 收口二反例形态：同一清单在系统缓存与旧库历史缓存各有一份副本（历史副本更小）。
 * 系统副本删除成功、历史副本因目录权限删除失败——旧实现只报 FAILED／已删 1 个文件／
 * 释放 0 字节／剩余按清理前口径，磁盘实际只剩历史小副本。契约：异常路径也结算已发生的删除——
 * 文件数按实际删除件数（1），预算字节按「同一相对路径取各缓存根最大值」口径比较清理前后
 * （释放＝最大值−仍留在历史位置的副本），剩余占用与磁盘一致，原始失败原因保留。
 * 真实系统＋历史缓存目录、真实文件系统权限制造失败，不引入 mock。
 */
@Test @Order(4)
void multiRootPartialDeletionFailureSettlesDeletedCopyUnderBudgetMaxRule() throws Exception {
    Path formal = Files.createDirectories(temp.resolve("w4-formal"));
    StorageNode node = localNode("w4-formal-node", formal);
    MediaLibrary library = newLibrary("多根部分删除库", temp.resolve("w4-local"), formal, node);
    CollectionGroup group = createGroup(library, "w4-g", "多根部分删除组");
    assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");

    Path fileSystem = stores.cache(library).cacheRoot().resolve(rel(library, group));
    // 旧库历史位置的同一路径副本：字节数更小，验证「同一相对路径取最大值」口径下的部分结算。
    Path fileLegacy = stores.legacyCache(library).cacheRoot().resolve(rel(library, group));
    Files.createDirectories(fileLegacy.getParent());
    Files.write(fileLegacy, "旧库历史副本".getBytes(StandardCharsets.UTF_8));
    long systemBytes = Files.size(fileSystem);
    long legacyBytes = Files.size(fileLegacy);
    assertThat(systemBytes).as("预算口径应取系统位置的较大副本").isGreaterThan(legacyBytes);
    // 最久未用：确保本组第一个被处理，失败即中止整批，不波及前序用例残留候选。
    setOlder(fileSystem, 100_000);
    setOlder(fileLegacy, 100_000);
    Path legacyParent = fileLegacy.getParent();
    // 删除历史位置副本必须失败：目录去写权限（unlink 需要父目录写权限；walk/stat 仍可读，
    // 批内复核扫描不受影响）。真实文件系统权限制造失败，不引入 mock。
    Files.setPosixFilePermissions(legacyParent, PosixFilePermissions.fromString("r-xr-xr-x"));
    long preexistingDiskBytes = allCacheBytesOnDisk();
    try {
        Map<String, Object> report = metadata.sweepAll(Long.MIN_VALUE, 0L);

        assertThat(report.get("state")).as("部分删除失败必须显式标记 FAILED").isEqualTo("FAILED");
        assertThat(String.valueOf(report.get("detail")))
                .as("必须保留原始失败原因").contains("整批回收中断").contains("缓存淘汰失败");
        // 文件数按实际删除件数算：只删掉了系统位置那份副本。
        assertThat(((Number) report.get("evicted")).intValue())
                .as("系统位置副本确已删除").isEqualTo(1);
        assertThat(((Number) report.get("evictedGroups")).intValue())
                .as("该组确有副本被删，必须计入组数").isEqualTo(1);
        // 预算字节按同一口径比较清理前后：释放的是最大值减去仍留在历史位置的副本。
        assertThat(((Number) report.get("evictedBytes")).longValue())
                .as("已删副本必须照常结算: evictedBytes=%d system=%d legacy=%d",
                        ((Number) report.get("evictedBytes")).longValue(), systemBytes, legacyBytes)
                .isEqualTo(systemBytes - legacyBytes);
        assertThat(Files.exists(fileSystem)).as("系统位置副本已真实删除").isFalse();
        assertThat(Files.exists(fileLegacy)).as("删除失败的历史位置副本必须保留").isTrue();

        long diskBytes = allCacheBytesOnDisk();
        long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
        assertThat(diskBytes).as("中断后的结算剩余必须等于实际磁盘字节: remaining=%d disk=%d",
                        reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
        assertThat(diskBytes).as("磁盘只应少掉系统位置那份副本: disk=%d pre=%d system=%d",
                        diskBytes, preexistingDiskBytes, systemBytes)
                .isEqualTo(preexistingDiskBytes - systemBytes);
        assertThat(report.get("overBudget")).isEqualTo(diskBytes > 0L);
    } finally {
        // 恢复目录权限，让 TempDir 清理可以删除残留文件。
        Files.setPosixFilePermissions(legacyParent, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}

// ------------------------------------------------------------------ 交错五：世代推进窗口内的读取不得复活刚删副本

/**
 * 复核 P2 收口二反例形态：批次删除 A、B 两库全部完成后、释放写锁前逐库推进世代——
 * 「A 已推进、B 尚未推进、写锁仍持有」时发起的 A 库读取，旧实现无锁读到已推进的新世代，
 * 解锁后回填被放行，把刚删的 A 副本写回。契约：写锁持有期间发起的读取一律拿不可回填票根
 * （负值，永不匹配任何真实世代）——正式资料照常回读、回填确实发起但被世代门控丢弃；
 * 批次真正解锁后才发起的读取照常拿到真实世代、正常回填。同步点卡在首个
 * {@code advanceAffectedEpoch} 真实推进后（票根不等待解锁：已在途的读取按入口世代判陈旧）。
 */
@Test @Order(5)
void readLaunchedDuringEpochAdvanceWindowGetsTicketedAndCannotBackfill() throws Exception {
    Path formal = Files.createDirectories(temp.resolve("w5-formal"));
    StorageNode node = localNode("w5-formal-node", formal);
    MediaLibrary libA = newLibrary("世代推进窗口库A", temp.resolve("w5-local-a"), formal, node);
    MediaLibrary libB = newLibrary("世代推进窗口库B", temp.resolve("w5-local-b"), formal, node);
    CollectionGroup groupA = createGroup(libA, "w5-a", "窗口组A");
    CollectionGroup groupB = createGroup(libB, "w5-b", "窗口组B");
    assertThat(metadata.syncManifest(groupA.getId()).get("syncState")).isEqualTo("SYNCED");
    assertThat(metadata.syncManifest(groupB.getId()).get("syncState")).isEqualTo("SYNCED");

    Path fileA = stores.cache(libA).cacheRoot().resolve(rel(libA, groupA));
    Path fileB = stores.cache(libB).cacheRoot().resolve(rel(libB, groupB));
    byte[] manifestA = Files.readAllBytes(fileA);
    byte[] manifestB = Files.readAllBytes(fileB);
    setOlder(fileA, 6000);
    setOlder(fileB, 5000);

    CountDownLatch readerGo = new CountDownLatch(1);
    CountDownLatch readerSnapshotted = new CountDownLatch(1);
    CountDownLatch readerFinished = new CountDownLatch(1);
    AtomicInteger backfillAttempts = new AtomicInteger();
    AtomicReference<UUID> firstAdvancedLibrary = new AtomicReference<>();
    AtomicReference<Long> midBatchTicket = new AtomicReference<>();
    // 同步点：世代逐库推进——本用例两库中首个被推进时（另一库尚未推进、写锁仍持有）放行读者。
    // 批次同时清理前序用例残留候选，世代推进循环里还有别的库：只在本用例两库上停拍。
    // 被停拍库的世代已真实前进一格——旧实现此刻读者会无锁读到这个新世代，正是反例形态。
    doAnswer(invocation -> {
        invocation.callRealMethod();
        UUID advanced = invocation.getArgument(0);
        if ((advanced.equals(libA.getId()) || advanced.equals(libB.getId()))
                && firstAdvancedLibrary.compareAndSet(null, advanced)) {
            readerGo.countDown();
            assertThat(readerSnapshotted.await(30, TimeUnit.SECONDS))
                    .as("读者应在批次仍持写锁、另一库世代尚未推进时取好票根").isTrue();
        }
        return null;
    }).when(cacheCoordinator).advanceAffectedEpoch(any(UUID.class));
    AtomicReference<Thread> snapshottedBy = new AtomicReference<>();
    doAnswer(invocation -> {
        long ticket = (Long) invocation.callRealMethod();
        // 只记录批次持写锁期间（读者已放行后）发起的读取票根。
        if (readerGo.getCount() == 0 && midBatchTicket.compareAndSet(null, ticket)) {
            snapshottedBy.set(Thread.currentThread());
            readerSnapshotted.countDown();
        }
        return ticket;
    }).when(cacheCoordinator).snapshot(any(UUID.class));
    doAnswer(invocation -> {
        backfillAttempts.incrementAndGet();
        return invocation.callRealMethod();
    }).when(cacheCoordinator).backfill(any(), any(), anyLong(), any(), any());

    AtomicReference<Map<String, Object>> sweepReport = new AtomicReference<>();
    AtomicReference<byte[]> readDuringBatch = new AtomicReference<>();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread sweep = new Thread(() -> {
        try { sweepReport.set(metadata.sweepAll(Long.MIN_VALUE, 0L)); }
        catch (Throwable t) { failure.set(t); }
    });
    Thread reader = new Thread(() -> {
        try {
            assertThat(readerGo.await(30, TimeUnit.SECONDS)).isTrue();
            // 首个已推进世代的库即被读取的库：写锁仍持有、其世代已前进一格。
            UUID advanced = firstAdvancedLibrary.get();
            readDuringBatch.set(metadata.readManifestBytes(
                    advanced.equals(libA.getId()) ? groupA.getId() : groupB.getId()));
            readerFinished.countDown();
        } catch (Throwable t) { failure.set(t); }
    });
    sweep.start();
    reader.start();
    sweep.join(60_000);
    reader.join(60_000);
    assertThat(failure.get()).as("并发交错不得抛错").isNull();
        assertThat(readerFinished.await(5, TimeUnit.SECONDS)).isTrue();
        UUID advanced = firstAdvancedLibrary.get();
        Path fileChosen = advanced.equals(libA.getId()) ? fileA : fileB;
        byte[] manifestChosen = advanced.equals(libA.getId()) ? manifestA : manifestB;
        assertThat(readDuringBatch.get()).as("批中读必须从正式位置返回清单字节")
                .containsExactly(manifestChosen);
        assertThat(midBatchTicket.get())
                .as("写锁持有期间发起的读取应拿到不可回填票根（负值），而非已推进的新世代")
                .isNegative();
        assertThat(snapshottedBy.get()).as("票根必须由读者线程在批次持锁期间取到").isSameAs(reader);
        assertThat(backfillAttempts.get())
                .as("批中读确实发起过回填（随后被票根门控丢弃）").isGreaterThanOrEqualTo(1);
        assertThat(Files.exists(fileChosen))
                .as("世代推进窗口内发起的读取不得复活刚删副本").isFalse();

        Map<String, Object> report = sweepReport.get();
        assertThat(report).isNotNull();
        assertThat(report.get("state")).isEqualTo("DONE");
        long diskBytes = allCacheBytesOnDisk();
        long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
        assertThat(diskBytes).as("结算剩余字节必须等于批次结束时的磁盘字节: remaining=%d disk=%d",
                        reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
        assertThat(reportedRemaining).as("预算 0 时全部可重建副本都应释放").isZero();
        assertThat(Files.exists(fileA)).isFalse();
        assertThat(Files.exists(fileB)).isFalse();

        // 批次真正解锁后才发起的新读取：拿到真实世代、正式资料回读并正常回填。
        byte[] afterSweep = metadata.readManifestBytes(
                advanced.equals(libA.getId()) ? groupA.getId() : groupB.getId());
        assertThat(afterSweep).containsExactly(manifestChosen);
        assertThat(Files.exists(fileChosen)).as("解锁后的新读取应正常回填缓存").isTrue();
    }

    // ------------------------------------------------------------------ 交错六：快照窗口不得跨越整次回收

    /**
     * 复核 P2 收口三反例形态：{@code snapshot} 先判 {@code isWriteLocked} 再读世代，两步之间
     * 仍可插入整次回收——读者看到无写锁后停拍，回收完整执行（删除＋世代推进＋解锁），读者恢复后
     * 拿到新世代快照，随后回填成功、复活刚删副本。契约：世代读取与「写锁未持有」判定一次完成
     * （单次乐观读、取值后验证，验证失败即放弃回填资格），不等待写锁释放后重取新世代——
     * 在途读取按票根判废，不误判为新请求。停拍点用世代映射包一层（首次 {@code getOrDefault}
     * 阻塞到回收放行），对旧实现正好落在「判定无写锁之后、读取世代之前」；读者不持任何锁，
     * 回收照常完成，无死锁。断言：正式资料照常回读、回填确实发起但被丢弃、副本未落盘，
     * 回收完成后新发起的读取正常回填。
     */
    @Test @Order(6)
    void snapshotWindowCannotStraddleCompletedEvictionReadsFormalAndCannotBackfill() throws Exception {
        Path formal = Files.createDirectories(temp.resolve("w6-formal"));
        StorageNode node = localNode("w6-formal-node", formal);
        MediaLibrary library = newLibrary("快照窗口库", temp.resolve("w6-local"), formal, node);
        CollectionGroup group = createGroup(library, "w6-g", "快照窗口组");
        assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");
        Path file = stores.cache(library).cacheRoot().resolve(rel(library, group));
        byte[] manifestBytes = Files.readAllBytes(file);
        setOlder(file, 6000);

        CountDownLatch readerParked = new CountDownLatch(1);
        CountDownLatch releaseReader = new CountDownLatch(1);
        CountDownLatch readerFinished = new CountDownLatch(1);
        AtomicBoolean parkedOnce = new AtomicBoolean(false);
        AtomicInteger backfillAttempts = new AtomicInteger();
        AtomicReference<Long> midWindowTicket = new AtomicReference<>();
        doAnswer(invocation -> {
            backfillAttempts.incrementAndGet();
            midWindowTicket.compareAndSet(null, invocation.getArgument(2));
            return invocation.callRealMethod();
        }).when(cacheCoordinator).backfill(any(), any(), anyLong(), any(), any());

        // 世代映射换成可停拍版本（条目原样拷贝）：首次 getOrDefault 停住读者。
        java.lang.reflect.Field epochsField =
                LibraryCacheCoordinator.class.getDeclaredField("evictionEpochs");
        epochsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, Long> originalEpochs = (Map<UUID, Long>) epochsField.get(cacheCoordinator);
        epochsField.set(cacheCoordinator, new ParkingEpochMap(originalEpochs, readerParked, releaseReader, parkedOnce));

        AtomicReference<Map<String, Object>> sweepReport = new AtomicReference<>();
        AtomicReference<byte[]> readDuringWindow = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                // 生产读取路径：进入 snapshot 后停在世代读取前（此刻批次尚未加锁）。
                readDuringWindow.set(metadata.readManifestBytes(group.getId()));
                readerFinished.countDown();
            } catch (Throwable t) { failure.set(t); }
        });
        reader.start();
        assertThat(readerParked.await(30, TimeUnit.SECONDS))
                .as("读者应停在「已判定无写锁、尚未读取世代」的窗口内").isTrue();
        // 停拍期间完整执行一次回收：批次持锁删除副本、推进世代并解锁（读者未持任何锁）。
        Thread sweep = new Thread(() -> {
            try { sweepReport.set(metadata.sweepAll(Long.MIN_VALUE, 0L)); }
            catch (Throwable t) { failure.set(t); }
        });
        sweep.start();
        sweep.join(60_000);
        // 回收完整结束（含解锁）后才放行读者：旧实现此刻恢复后读到已推进的新世代。
        releaseReader.countDown();
        reader.join(60_000);
        try {
            assertThat(failure.get()).as("并发交错不得抛错").isNull();
            assertThat(readerFinished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(readDuringWindow.get()).as("窗口内发起的读取必须从正式位置返回清单字节")
                    .containsExactly(manifestBytes);
            assertThat(backfillAttempts.get())
                    .as("窗口读者确实发起过回填（随后被票根门控丢弃）").isGreaterThanOrEqualTo(1);
            assertThat(midWindowTicket.get())
                    .as("停拍窗口内跨越了整次回收的读取应拿到不可回填票根（负值），而非新世代")
                    .isNegative();
            assertThat(Files.exists(file))
                    .as("快照窗口跨越整次回收的旧请求不得复活刚删副本").isFalse();

            Map<String, Object> report = sweepReport.get();
            assertThat(report).isNotNull();
            assertThat(report.get("state")).isEqualTo("DONE");
            long diskBytes = allCacheBytesOnDisk();
            long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
            assertThat(diskBytes).as("结算剩余必须等于批次结束时的磁盘字节: remaining=%d disk=%d",
                            reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
            assertThat(reportedRemaining).as("预算 0 时全部可重建副本都应释放").isZero();

            // 回收完成后新发起的读取：拿到真实世代、正式资料回读并正常回填。
            byte[] afterSweep = metadata.readManifestBytes(group.getId());
            assertThat(afterSweep).containsExactly(manifestBytes);
            assertThat(Files.exists(file)).as("回收后的新读取应正常回填缓存").isTrue();
        } finally {
            epochsField.set(cacheCoordinator, originalEpochs);
        }
    }

    // ------------------------------------------------------------------ 交错七：等大副本删到一半的差额结算

    /**
     * 复核 P2 收口三反例（等大副本的部分删除）：同一相对路径在系统缓存与旧库历史缓存各有一份
     * 等大副本，系统副本删除成功、历史副本因目录权限删除失败。预算口径（同一相对路径取最大值）
     * 下占用未变——文件数与组数仍按实际删除计（各 1），预算字节按占用差额计（此处差额为零），
     * 剩余占用等于仍留在历史位置的副本，状态 FAILED、原始原因保留。真实双目录＋真实目录权限，
     * 保留上一轮「100→40 字节」的差额结算用例不变。
     */
    @Test @Order(7)
    void equalSizeMultiRootPartialDeletionCountsGroupButZeroBudgetDelta() throws Exception {
        Path formal = Files.createDirectories(temp.resolve("w7-formal"));
        StorageNode node = localNode("w7-formal-node", formal);
        MediaLibrary library = newLibrary("等大副本库", temp.resolve("w7-local"), formal, node);
        CollectionGroup group = createGroup(library, "w7-g", "等大副本组");
        assertThat(metadata.syncManifest(group.getId()).get("syncState")).isEqualTo("SYNCED");

        Path fileSystem = stores.cache(library).cacheRoot().resolve(rel(library, group));
        Path fileLegacy = stores.legacyCache(library).cacheRoot().resolve(rel(library, group));
        // 等大的历史副本：同一字节数、内容不同——预算口径的最大值与剩余占用都不变。
        byte[] legacyContent = Files.readAllBytes(fileSystem);
        legacyContent[0] = (byte) (legacyContent[0] ^ 0x20);
        Files.createDirectories(fileLegacy.getParent());
        Files.write(fileLegacy, legacyContent);
        long systemBytes = Files.size(fileSystem);
        assertThat(Files.size(fileLegacy)).as("历史副本应与系统副本等大").isEqualTo(systemBytes);
        setOlder(fileSystem, 100_000);
        setOlder(fileLegacy, 100_000);
        Path legacyParent = fileLegacy.getParent();
        Files.setPosixFilePermissions(legacyParent, PosixFilePermissions.fromString("r-xr-xr-x"));
        long preexistingDiskBytes = allCacheBytesOnDisk();
        try {
            Map<String, Object> report = metadata.sweepAll(Long.MIN_VALUE, 0L);
            assertThat(report.get("state")).as("部分删除失败必须显式标记 FAILED").isEqualTo("FAILED");
            assertThat(String.valueOf(report.get("detail")))
                    .as("必须保留原始失败原因").contains("整批回收中断").contains("缓存淘汰失败");
            assertThat(((Number) report.get("evicted")).intValue())
                    .as("系统位置副本确已删除，文件数按实际删除计").isEqualTo(1);
            assertThat(((Number) report.get("evictedGroups")).intValue())
                    .as("该组确有副本被删，组数必须计入").isEqualTo(1);
            assertThat(((Number) report.get("evictedBytes")).longValue())
                    .as("预算字节按占用差额计：等大副本删一半，预算占用未变").isZero();
            assertThat(Files.exists(fileSystem)).as("系统位置副本已真实删除").isFalse();
            assertThat(Files.exists(fileLegacy)).as("删除失败的历史位置副本必须保留").isTrue();

            long diskBytes = allCacheBytesOnDisk();
            long reportedRemaining = ((Number) report.get("remainingBytes")).longValue();
            assertThat(diskBytes).as("结算剩余必须等于实际磁盘字节: remaining=%d disk=%d",
                            reportedRemaining, diskBytes).isEqualTo(reportedRemaining);
            assertThat(diskBytes).as("磁盘只应少掉系统位置那份副本: disk=%d pre=%d system=%d",
                            diskBytes, preexistingDiskBytes, systemBytes)
                    .isEqualTo(preexistingDiskBytes - systemBytes);
            assertThat(report.get("overBudget")).isEqualTo(diskBytes > 0L);
        } finally {
            Files.setPosixFilePermissions(legacyParent, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** 世代映射停拍版本：首次 {@code getOrDefault} 阻塞到回收放行，其余行为与原映射一致。 */
    private static final class ParkingEpochMap extends ConcurrentHashMap<UUID, Long> {
        private final CountDownLatch parkedSignal;
        private final CountDownLatch releaseSignal;
        private final AtomicBoolean once;

        ParkingEpochMap(Map<UUID, Long> source, CountDownLatch parkedSignal,
                        CountDownLatch releaseSignal, AtomicBoolean once) {
            super(source);
            this.parkedSignal = parkedSignal;
            this.releaseSignal = releaseSignal;
            this.once = once;
        }

        @Override public Long getOrDefault(Object key, Long defaultValue) {
            if (once.compareAndSet(false, true)) {
                parkedSignal.countDown();
                try {
                    if (!releaseSignal.await(60, TimeUnit.SECONDS)) Thread.currentThread().interrupt();
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return super.getOrDefault(key, defaultValue);
        }
    }

    // ------------------------------------------------------------------ 工具

    private StorageNode localNode(String name, Path formal) {
        return nodeRepo.save(StorageNode.builder().name(name).providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + formal + "\"}").isReadonly(false).build());
    }

    private MediaLibrary newLibrary(String name, Path local, Path formal, StorageNode node) {
        return libraryRepo.save(MediaLibrary.builder()
                .name(name).allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention(LibraryEnums.Retention.LONG_TERM)
                .formalMetadataNodeId(node.getId()).formalMetadataRoot(formal.toString())
                .localMetadataRoot(local.toString())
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

    private void setOlder(Path file, long millisAgo) throws Exception {
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - millisAgo));
    }

    /** 全系统真实磁盘字节：逐库按缓存读位置逐文件求和（系统位置＋旧库历史位置）。 */
    private long allCacheBytesOnDisk() {
        long total = 0;
        for (MediaLibrary library : libraryRepo.findAll()) {
            for (var cache : stores.cacheReaders(library)) {
                for (var entry : cache.files()) total += entry.bytes();
            }
        }
        return total;
    }
}
