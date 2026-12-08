package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookConversionRefreshQueue;
import com.unifiedmedia.cms.content.BookConversionRefreshWorker;
import com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue;
import com.unifiedmedia.cms.content.cover.BookCoverRefreshWorker;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

/**
 * G3 慢目录扫描回归验证（真实隔离 PostgreSQL + 真实 Spring 调度线程池）：
 * 1. 受控慢扫描进行中：转换刷新（BookConversionRefreshWorker）与封面刷新（BookCoverRefreshWorker）继续调度，不被单线程饿死；
 * 2. 同规则并发触发（checkNow / tick 重叠）不重复扫描、不重复提交；
 * 3. 慢扫描期间暂停或删除规则不被长事务锁死，且慢扫描返回后不再错误提交；
 * 4. 保留现有 10 秒稳定窗口与提交后防重语义。
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = G3SlowDirectoryScanIntegrationTest.DatabaseCleanupListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class G3SlowDirectoryScanIntegrationTest {

    public static class DatabaseCleanupListener extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDatabase(DB_NAME); }
    }

    private static final String ADMIN_URL = envOr("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = envOr("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = envOr("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "g3_watch_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String envOr(String key, String fallback) {
        String v = System.getenv(key);
        return v != null && !v.isBlank() ? v : fallback;
    }

    private static Path fixtureRoot;
    private static Path plugins;

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            fixtureRoot = Files.createTempDirectory("g3-watch-it-");
            plugins = PluginTestCatalog.stageBuiltPlugins(fixtureRoot.resolve("plugins"));
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> dropDatabase(DB_NAME)));
        } catch (Exception e) {
            throw new IllegalStateException("无法创建 G3 一次性测试数据库", e);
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
        // 开启真实 @Scheduled 调度器，缩短轮询间隔以便在秒级验证并发调度不被慢扫描阻塞
        registry.add("cms.organizer.automation-enabled", () -> "true");
        registry.add("cms.conversions.refresh.enabled", () -> "true");
        registry.add("cms.conversions.refresh.poll-ms", () -> "150");
        registry.add("cms.conversions.refresh.initial-delay-ms", () -> "100");
        registry.add("cms.covers.refresh.enabled", () -> "true");
        registry.add("cms.covers.refresh.poll-ms", () -> "150");
        registry.add("cms.covers.refresh.initial-delay-ms", () -> "100");
    }

    @Autowired OrganizerDirectoryWatchService watchService;
    @Autowired StorageNodeRepository storageNodes;
    @Autowired JdbcTemplate jdbc;
    @SpyBean JobSourceScanner scanner;
    @SpyBean StorageService storageService;
    @SpyBean BookConversionRefreshQueue conversionQueue;
    @SpyBean BookCoverRefreshQueue coverQueue;
    @SpyBean OrganizerBatchSubmissionService batches;
    @SpyBean PipelineRunExecutor runExecutor;

    @TempDir Path tempDir;

    @Test
    void slowScanDoesNotBlockRefreshWorkersPauseOrDeleteAndNeverDoubleSubmits() throws Exception {
        Path watchDir = Files.createDirectory(tempDir.toRealPath().resolve("slow-watch"));
        Path bookFile = Files.writeString(watchDir.resolve("慢扫描样书.txt"), "第一章 正文内容");

        StorageNode node = storageNodes.save(StorageNode.builder()
                .name("G3 Local Node")
                .providerType("LOCAL")
                .autoSwitchThreshold(0L)
                .isReadonly(false)
                .connectionConfig("{}")
                .build());

        VfsFile sample = VfsFile.builder()
                .storageNodeId(node.getId())
                .providerType("LOCAL")
                .remotePath(bookFile.toString())
                .fileName("慢扫描样书.txt")
                .format(MediaFormat.TXT)
                .size(Files.size(bookFile))
                .lastModifiedTime(Files.getLastModifiedTime(bookFile).toMillis())
                .build();

        Mockito.doReturn(List.of()).when(storageService).browseNode(any(), anyString());

        UUID watchId = watchService.save(new OrganizerDirectoryWatchService.Update(
                null, node.getId(), watchDir.toString(), 5, true,
                OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", "0 */5 * * * *", true));

        // 1. 首次扫描进入 WAITING（稳定窗口未满 10 秒 -> 不提交）
        Mockito.doReturn(List.of(sample)).when(scanner).scanFiles(any(), anyString());
        watchService.scanOnce(watchId);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='WAITING'",
                Integer.class, watchId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",
                Integer.class, watchId)).isZero();

        // 把 stable_since 拨回 20 秒前，模拟 10 秒稳定窗口已满足
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP - INTERVAL '20 seconds' WHERE watch_id=?", watchId);
        jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id=?", watchId);

        // 2. 注入受控慢扫描：阻塞在 scanFiles 中，验证转换刷新/封面刷新仍继续执行，且并发 checkNow 不重复扫描/不重复提交
        CountDownLatch scanEntered = new CountDownLatch(1);
        CountDownLatch releaseScan = new CountDownLatch(1);
        AtomicInteger scanCalls = new AtomicInteger(0);
        AtomicInteger conversionPollsDuringSlowScan = new AtomicInteger(0);
        AtomicInteger coverPollsDuringSlowScan = new AtomicInteger(0);

        Mockito.doAnswer(inv -> {
            if (scanEntered.getCount() == 0 && releaseScan.getCount() > 0) {
                conversionPollsDuringSlowScan.incrementAndGet();
            }
            return List.of();
        }).when(conversionQueue).pending();

        Mockito.doAnswer(inv -> {
            if (scanEntered.getCount() == 0 && releaseScan.getCount() > 0) {
                coverPollsDuringSlowScan.incrementAndGet();
            }
            return List.of();
        }).when(coverQueue).pending();

        Mockito.doAnswer(inv -> {
            scanCalls.incrementAndGet();
            scanEntered.countDown();
            releaseScan.await(5, TimeUnit.SECONDS);
            return List.of(sample);
        }).when(scanner).scanFiles(any(), anyString());

        // 避免实际异步执行完整图书整理流程
        Mockito.doReturn(true).when(runExecutor).dispatch(anyString(), any(), any(), any());

        // 等待 @Scheduled 自动触发慢扫描进入 scanFiles
        assertThat(scanEntered.await(5, TimeUnit.SECONDS))
                .as("定时目录扫描应进入受控慢扫描")
                .isTrue();

        // 在慢扫描进行期间，并发再次调用 checkNow(watchId) -> 必须被 inFlightRules 拦住，不得重入或重复提交
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> overlapping = pool.submit(() -> watchService.checkNow(watchId));
            overlapping.get(2, TimeUnit.SECONDS);
            assertThat(scanCalls.get()).as("同规则并发触发不得重复进入慢扫描").isEqualTo(1);

            // 等待至少 450ms，验证转换刷新和封面刷新在慢扫描阻塞期间继续运行
            long deadline = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < deadline
                    && (conversionPollsDuringSlowScan.get() < 2 || coverPollsDuringSlowScan.get() < 2)) {
                Thread.sleep(50);
            }
            assertThat(conversionPollsDuringSlowScan.get())
                    .as("慢目录扫描期间，BookConversionRefreshWorker 必须继续轮询")
                    .isGreaterThanOrEqualTo(2);
            assertThat(coverPollsDuringSlowScan.get())
                    .as("慢目录扫描期间，BookCoverRefreshWorker 必须继续轮询")
                    .isGreaterThanOrEqualTo(2);
        } finally {
            releaseScan.countDown();
            pool.shutdownNow();
        }

        // 等待首次提交完成并核对仅提交 1 次
        long submitDeadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < submitDeadline
                && jdbc.queryForObject(
                        "SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",
                        Integer.class, watchId) == 0) {
            Thread.sleep(50);
        }
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",
                Integer.class, watchId)).isEqualTo(1);
        Mockito.verify(batches, Mockito.times(1)).submit(Mockito.eq(watchId), any(), anyString(), any(), any());

        // 3. 验证慢扫描期间「暂停规则」与「删除规则」不被阻塞，且慢扫描结束后不提交
        Path bookFile2 = Files.writeString(watchDir.resolve("暂停期间样书.txt"), "第一章 第二本");
        VfsFile sample2 = VfsFile.builder()
                .storageNodeId(node.getId()).providerType("LOCAL")
                .remotePath(bookFile2.toString()).fileName("暂停期间样书.txt")
                .format(MediaFormat.TXT).size(Files.size(bookFile2))
                .lastModifiedTime(Files.getLastModifiedTime(bookFile2).toMillis()).build();

        Mockito.doReturn(List.of(sample, sample2)).when(scanner).scanFiles(any(), anyString());
        watchService.scanOnce(watchId);
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP - INTERVAL '20 seconds' WHERE watch_id=? AND state='WAITING'", watchId);

        CountDownLatch scan2Entered = new CountDownLatch(1);
        CountDownLatch releaseScan2 = new CountDownLatch(1);
        Mockito.doAnswer(inv -> {
            scan2Entered.countDown();
            releaseScan2.await(5, TimeUnit.SECONDS);
            return List.of(sample, sample2);
        }).when(scanner).scanFiles(any(), anyString());

        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            Future<?> slow2 = bg.submit(() -> watchService.scanOnce(watchId));
            assertThat(scan2Entered.await(3, TimeUnit.SECONDS)).isTrue();

            // 慢扫描进行中直接暂停规则（不得被长事务或 synchronized 阻塞）
            watchService.save(new OrganizerDirectoryWatchService.Update(
                    watchId, node.getId(), watchDir.toString(), 5, false,
                    OrganizerDirectoryWatchService.Mode.INTERVAL, "02:00", "Asia/Shanghai", "0 */5 * * * *", true));
            releaseScan2.countDown();
            slow2.get(3, TimeUnit.SECONDS);

            // 规则已暂停，第二本书不得被提交
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",
                    Integer.class, watchId)).isEqualTo(1);

            // 删除规则正常生效
            watchService.remove(watchId);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM organizer_directory_watches WHERE id=?",
                    Integer.class, watchId)).isZero();
        } finally {
            releaseScan2.countDown();
            bg.shutdownNow();
        }
    }
}
