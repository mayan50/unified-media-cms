package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 优先级排序写入的真实持久化隔离回归（独立复核 P2-2 的闭环验证，REQ-LIBRARY-01 2026-11-17）。
 *
 * <p>旧实现 reorder 把 findAll 水合的整实体逐行 save：排序事务先加载 A/B 后，另一事务并发修改
 * B 的库名/设置/类型（以及遗留 is_default），排序提交时全字段写回会把 B 恢复成陈旧值。
 * Mockito 无法暴露该问题——必须用<b>真实 Hibernate 持久化上下文 + 真实 Spring Data 仓库</b>。
 *
 * <p>本测试使用真实 H2（PostgreSQL 兼容模式）、生产 MediaLibrary 映射与生产
 * {@link MediaLibraryService#reorder}，在排序事务的一级缓存已水合陈旧实体后注入并发提交，
 * 断言定向 JPQL 单列更新只改 display_order，并发配置原样保留。数据驻留内存库，无外部副作用。
 */
class LibraryReorderIsolationRegressionTest {

    private SessionFactory sessionFactory;

    @BeforeEach
    void boot() {
        var cfg = new Configuration().addAnnotatedClass(MediaLibrary.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_library_reorder_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
    }

    @AfterEach
    void shutdown() {
        if (sessionFactory != null) sessionFactory.close();
    }

    private MediaLibrary seed(String name, int order) {
        MediaLibrary library = MediaLibrary.builder()
                .name(name).allowedMediaTypes(new ArrayList<>(List.of("BOOK")))
                .settings(new HashMap<>(Map.of("ingestMode", "COPY")))
                .metadataRetention("LONG_TERM").localMetadataRoot("/tmp/" + UUID.randomUUID())
                .displayOrder(order).isDefault(false).build();
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            em.persist(library);
            em.getTransaction().commit();
        }
        return library;
    }

    private MediaLibraryService serviceOver(EntityManager em, MediaLibraryRepository repository) {
        MediaLibraryService service = new MediaLibraryService(
                repository,
                mock(com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository.class),
                mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class),
                mock(com.unifiedmedia.cms.library.store.LibraryStoreFactory.class),
                mock(LibraryPathPolicy.class),
                mock(com.unifiedmedia.cms.repository.CollectionGroupRepository.class),
                mock(com.unifiedmedia.cms.repository.LibraryScanJobRepository.class),
                mock(com.unifiedmedia.cms.library.store.LibraryCacheCoordinator.class));
        ReflectionTestUtils.setField(service, "entityManager", em);
        return service;
    }

    @Test
    void reorderOnlyTouchesDisplayOrderAndNeverClobbersConcurrentLibraryConfig() {
        MediaLibrary a = seed("甲库", 0);
        MediaLibrary b = seed("乙库", 1);

        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            MediaLibraryRepository repository = new JpaRepositoryFactory(em).getRepository(MediaLibraryRepository.class);
            // 排序事务先把 A/B 水合进当前持久化上下文（旧实现随后整实体 save 的就是这份陈旧快照）。
            List<MediaLibrary> hydrated = repository.findAllByOrderByDisplayOrderAscIdAsc();
            assertThat(hydrated).extracting(MediaLibrary::getName).containsExactly("甲库", "乙库");

            // 并发事务在排序提交前修改 B 的库名、设置、媒体类型与遗留默认标记。
            try (EntityManager other = sessionFactory.createEntityManager()) {
                other.getTransaction().begin();
                MediaLibrary concurrent = other.find(MediaLibrary.class, b.getId());
                concurrent.setName("乙库-并发改名");
                concurrent.getSettings().put("ingestMode", "MOVE");
                concurrent.setAllowedMediaTypes(new ArrayList<>(List.of("VIDEO")));
                concurrent.setIsDefault(true); // 遗留列：即使历史行是 true，排序也不得把它写回 false
                other.getTransaction().commit();
            }

            MediaLibraryService service = serviceOver(em, repository);
            List<MediaLibrary> returned = service.reorder(List.of(b.getId(), a.getId()));
            em.getTransaction().commit();

            assertThat(returned).extracting(MediaLibrary::getId).containsExactly(b.getId(), a.getId());
        }

        // 全新持久化上下文读已提交行：顺序按请求更新，并发配置一项都不能丢。
        try (EntityManager fresh = sessionFactory.createEntityManager()) {
            MediaLibrary freshB = fresh.find(MediaLibrary.class, b.getId());
            MediaLibrary freshA = fresh.find(MediaLibrary.class, a.getId());
            assertThat(freshB.getDisplayOrder()).isZero();
            assertThat(freshA.getDisplayOrder()).isEqualTo(1);

            assertThat(freshB.getName()).isEqualTo("乙库-并发改名");
            assertThat(freshB.getSettings()).containsEntry("ingestMode", "MOVE");
            assertThat(freshB.getAllowedMediaTypes()).containsExactly("VIDEO");
            assertThat(freshB.getIsDefault()).isTrue();

            assertThat(freshA.getName()).isEqualTo("甲库");
            assertThat(freshA.getAllowedMediaTypes()).containsExactly("BOOK");
            assertThat(freshA.getIsDefault()).isFalse();
        }
    }

    @Test
    void reorderPersistsContiguousPriorityAndRereadsAfterContextClear() {
        MediaLibrary c = seed("丙库", 0);
        MediaLibrary d = seed("丁库", 1);
        MediaLibrary e = seed("戊库", 2);

        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            MediaLibraryRepository repository = new JpaRepositoryFactory(em).getRepository(MediaLibraryRepository.class);
            MediaLibraryService service = serviceOver(em, repository);

            List<MediaLibrary> returned = service.reorder(List.of(e.getId(), c.getId(), d.getId()));
            em.getTransaction().commit();

            // clear 后重读：返回实体由数据库重新装载，显示新顺序。
            assertThat(returned).extracting(MediaLibrary::getId)
                    .containsExactly(e.getId(), c.getId(), d.getId());
            assertThat(returned).extracting(MediaLibrary::getDisplayOrder).containsExactly(0, 1, 2);
        }
        try (EntityManager fresh = sessionFactory.createEntityManager()) {
            List<MediaLibrary> stored = new JpaRepositoryFactory(fresh)
                    .getRepository(MediaLibraryRepository.class).findAllByOrderByDisplayOrderAscIdAsc();
            assertThat(stored).extracting(MediaLibrary::getId)
                    .containsExactly(e.getId(), c.getId(), d.getId());
            assertThat(stored).extracting(MediaLibrary::getDisplayOrder).containsExactly(0, 1, 2);
        }
    }
}
