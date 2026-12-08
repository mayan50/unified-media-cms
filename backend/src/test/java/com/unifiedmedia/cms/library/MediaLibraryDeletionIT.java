package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.MediaLibraryService;
import com.unifiedmedia.cms.library.store.LibraryCacheCoordinator;
import com.unifiedmedia.cms.library.store.LibraryStoreFactory;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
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

import static org.assertj.core.api.Assertions.*;

/**
 * 删除资源库（用户实测反馈：建错的库无法删除）。
 *
 * <p>安全语义回归：
 * <ul>
 *   <li>空库删除成功：目录登记级联清理、挂库扫描作业行随库清理、该库系统缓存目录清掉，
 *       用户目录里的物理文件原样保留——系统从不删用户文件；</li>
 *   <li>库内仍有版本组时拒绝删除并明确报错，库与资料原样保留。</li>
 * </ul>
 * 隔离一次性业务库＋临时目录，不触碰主库/主服务/用户原件。
 */
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = MediaLibraryDeletionIT.Cleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class MediaLibraryDeletionIT {

    public static class Cleanup extends org.springframework.test.context.support.AbstractTestExecutionListener {
        @Override public int getOrder() { return 2500; }
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) { dropDb(); }
    }

    private static final String ADMIN_URL = env("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String ADMIN_USER = env("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String ADMIN_PASSWORD = env("IT_ADMIN_PASSWORD", "");
    private static final String DB_NAME = "ms_library_del_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

    private static String env(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }

    static {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, ADMIN_USER, ADMIN_PASSWORD);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + DB_NAME);
            Runtime.getRuntime().addShutdownHook(new Thread(MediaLibraryDeletionIT::dropDb));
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
        r.add("cms.metadata-cache.enabled", () -> "false");
        r.add("cms.library.cache.root", () -> cacheRoot.toString());
        r.add("cms.content.root", () -> temp.resolve("managed-content").toString());
    }

    @TempDir static Path temp;
    static Path cacheRoot;
    static Path contentRoot;

    @Autowired MediaLibraryService libraryService;
    @Autowired MediaLibraryRepository libraryRepo;
    @Autowired MediaLibraryDirectoryRepository directoryRepo;
    @Autowired StorageNodeRepository storageNodeRepo;
    @Autowired CollectionGroupRepository groupRepo;
    @Autowired LibraryScanJobRepository scanJobRepo;
    @Autowired StorageRoutingRepository routingRepo;
    @Autowired LibraryStoreFactory storeFactory;
    @Autowired LibraryCacheCoordinator cacheCoordinator;

    @BeforeAll
    static void initDirs() throws Exception {
        cacheRoot = temp.resolve("system-cache-root");
        contentRoot = temp.resolve("user-content");
        Files.createDirectories(contentRoot);
    }

    @Test @Order(1)
    void emptyLibraryDeletesCascadesJobsAndCacheButNeverTouchesPhysicalFiles() throws Exception {
        StorageNode node = storageNodeRepo.save(StorageNode.builder().name("删除库节点").providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + contentRoot + "\"}").isReadonly(false).build());
        Files.writeString(contentRoot.resolve("原件.txt"), "用户的原件，删除库不得触碰");

        MediaLibrary library = libraryService.createLibrary("待删空库", List.of("BOOK"),
                Map.of(), null, null, null, null);
        libraryService.addDirectory(library.getId(), node.getId(), contentRoot.toString(),
                com.unifiedmedia.cms.library.model.LibraryEnums.DirectoryRole.MEDIA_FORMAL, "待删空库");
        // 该库的系统缓存副本（可重建）：删除库时应清掉
        Path libCache = cacheRoot.resolve(library.getId().toString());
        Files.createDirectories(libCache);
        Files.writeString(libCache.resolve("rebuildable.json"), "{}");
        // 挂在该库的扫描作业检查点行（NOT NULL 外键）：随库清理，不阻塞删除
        scanJobRepo.save(LibraryScanJob.builder().libraryId(library.getId())
                .triggerKind("MANUAL").ingestMode("IN_PLACE").status("SUCCESS").build());
        // 库路由行（可空外键级联清理）
        routingRepo.save(StorageRouting.builder().libraryId(library.getId())
                .mediaCategory("BOOK").attachmentRole("CONTENT")
                .primaryNode(node).pathTemplate("{{asset.title}}").priority(0).build());

        libraryService.deleteLibrary(library.getId());

        assertThat(libraryRepo.findById(library.getId())).isEmpty();
        assertThat(directoryRepo.findByLibraryId(library.getId())).isEmpty();
        assertThat(scanJobRepo.count()).isZero();
        assertThat(routingRepo.findAll().stream().filter(r -> library.getId().equals(r.getLibraryId()))).isEmpty();
        // 用户目录里的物理文件原样保留：删除库从不删除用户文件
        assertThat(contentRoot.resolve("原件.txt")).hasContent("用户的原件，删除库不得触碰");
        // 可重建的系统缓存目录已随库清掉
        assertThat(libCache).doesNotExist();
    }

    @Test @Order(2)
    void libraryWithGroupsRefusesDeletionAndKeepsEverything() {
        StorageNode node = storageNodeRepo.save(StorageNode.builder().name("资料库节点").providerType("LOCAL")
                .connectionConfig("{\"rootPath\":\"" + contentRoot + "\"}").isReadonly(false).build());
        MediaLibrary library = libraryService.createLibrary("有资料库", List.of("BOOK"),
                Map.of(), null, null, null, null);
        libraryService.addDirectory(library.getId(), node.getId(), contentRoot.toString(),
                com.unifiedmedia.cms.library.model.LibraryEnums.DirectoryRole.MEDIA_FORMAL, "有资料库");
        groupRepo.save(CollectionGroup.builder().libraryId(library.getId())
                .workKey("work-" + library.getId()).groupKey("group-1")
                .organizationMode("SINGLE").title("库内版本组").syncState("SYNCED").build());

        assertThatThrownBy(() -> libraryService.deleteLibrary(library.getId()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("版本组")
                .hasMessageContaining("1");

        // 拒绝后一切原样：库、目录登记、资料都在
        assertThat(libraryRepo.findById(library.getId())).isPresent();
        assertThat(directoryRepo.findByLibraryId(library.getId())).hasSize(1);
        assertThat(groupRepo.countByLibraryId(library.getId())).isEqualTo(1L);
    }
}
