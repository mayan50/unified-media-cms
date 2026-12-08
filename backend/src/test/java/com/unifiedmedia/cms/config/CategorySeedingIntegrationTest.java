package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import com.unifiedmedia.cms.plugin.PluginTestCatalog;
import com.unifiedmedia.cms.repository.CategoryRepository;
import com.unifiedmedia.cms.repository.TagRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 PostgreSQL：ApplicationReadyEvent 后空库分类初始化必须与 core
 * book-taxonomy.json 完全一致；重复触发幂等；非空库里的人工未知词不被覆盖。
 * 只使用本类一次性随机库与临时目录，不触碰主库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CategorySeedingIntegrationTest {

    private static final String ADMIN = System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    private static final String USER = System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    private static final String PASSWORD = System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    private static final String DB = "category_seed_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    private static final Path ROOT;
    private static final Path PLUGINS;

    static {
        try {
            ROOT = Files.createTempDirectory("cms-category-seed-it-");
            PLUGINS = PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
                s.execute("CREATE DATABASE " + DB);
            }
        } catch (Exception e) {
            throw new IllegalStateException("无法创建隔离测试环境", e);
        }
    }

    @AfterAll
    static void cleanup() {
        // 两项清理都必须尝试；任一失败都不能吞掉，汇总抛出并指明残留的临时库与目录。
        RuntimeException databaseFailure = null;
        try (var c = DriverManager.getConnection(ADMIN, USER, PASSWORD); var s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
        } catch (Exception e) {
            databaseFailure = new IllegalStateException("隔离数据库清理失败：" + DB, e);
        }
        RuntimeException directoryFailure = null;
        try (var paths = Files.walk(ROOT)) {
            for (var p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (Exception e) {
            directoryFailure = new IllegalStateException("临时目录清理失败：" + ROOT, e);
        }
        if (databaseFailure != null || directoryFailure != null) {
            var aggregated = new IllegalStateException("CategorySeedingIntegrationTest 清理未完成，存在残留环境："
                    + "database=" + DB + ", directory=" + ROOT);
            if (databaseFailure != null) aggregated.addSuppressed(databaseFailure);
            if (directoryFailure != null) aggregated.addSuppressed(directoryFailure);
            throw aggregated;
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("cms.plugin.dir", () -> PLUGINS.toString());
        r.add("cms.organizer.automation-enabled", () -> "false");
        r.add("server.address", () -> "127.0.0.1");
        r.add("cms.security.secrets.master-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("spring.datasource.url", () -> ADMIN.substring(0, ADMIN.lastIndexOf('/') + 1) + DB);
        r.add("spring.datasource.username", () -> USER);
        r.add("spring.datasource.password", () -> PASSWORD);
        r.add("cms.content.root", () -> ROOT.resolve("managed").toString());
        r.add("cms.resources.temporary-root", () -> ROOT.resolve("temporary").toString());
        r.add("cms.conversions.refresh.enabled", () -> "false");
        r.add("cms.covers.refresh.enabled", () -> "false");
        r.add("cms.maintenance.enabled", () -> "false");
    }

    @Autowired CategoryRepository categoryRepository;
    @Autowired TagRepository tagRepository;
    @Autowired CategorySeedInitializer initializer;

    @Test @Order(1)
    void emptyDatabaseBootSeedsExactlyJsonCategoriesAndNoTags() {
        var expected = BookTaxonomy.suggestions("categories");
        List<Category> seeded = categoryRepository.findAll();
        assertThat(seeded).hasSize(expected.size());
        assertThat(seeded).extracting(Category::getName).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(seeded).allMatch(c -> "BOOK".equals(c.getMediaType()));
        // 初始化只管分类，标签不由启动种子写入
        assertThat(tagRepository.findAll()).isEmpty();
    }

    @Test @Order(2)
    void invokingInitializerAgainAndWithManualTermsDoesNotOverwriteOrDuplicate() {
        var expected = BookTaxonomy.suggestions("categories");
        initializer.initSeedCategories(); // 启动后重复触发
        assertThat(categoryRepository.findAll()).hasSize(expected.size());

        var manual = categoryRepository.saveAndFlush(
                Category.builder().name("我的人工自造分类").mediaType("BOOK").build());
        initializer.initSeedCategories(); // 非空：必须跳过，人工词保留且不改名

        var all = categoryRepository.findAll();
        assertThat(all).hasSize(expected.size() + 1);
        assertThat(categoryRepository.findById(manual.getId())).isPresent()
                .get().extracting(Category::getName).isEqualTo("我的人工自造分类");
        assertThat(all).extracting(Category::getName)
                .containsExactlyInAnyOrderElementsOf(java.util.stream.Stream.concat(expected.stream(),
                        java.util.stream.Stream.of("我的人工自造分类")).toList());
    }
}
