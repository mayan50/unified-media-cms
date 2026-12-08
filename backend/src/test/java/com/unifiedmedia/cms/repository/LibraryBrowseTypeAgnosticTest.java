package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.Tag;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 库内浏览与库声明类型解耦的真实持久化回归（REQ-LIBRARY-01 2026-11-17 第二节、P2-3 后端闭环）。
 *
 * <p>背景：撤掉库媒体类型硬门槛后，必须证明“文件写入且库内有记录、在目标库浏览得到”，
 * 而不是只放开前端下拉。本测试用真实 H2（PostgreSQL 兼容模式）+ 生产映射与生产仓库 JPQL：
 * 一个仅声明 VIDEO 的库里同时存有 BOOK 与 VIDEO 作品，断言浏览层不引用库的 allowedMediaTypes，
 * 显式类型筛选只按作品自身真实 mediaType 生效。数据驻留内存库，无外部副作用。
 */
class LibraryBrowseTypeAgnosticTest {

    private static SessionFactory sessionFactory;

    @BeforeAll
    static void boot() {
        var cfg = new Configuration()
                .addAnnotatedClass(MediaLibrary.class)
                .addAnnotatedClass(Asset.class)
                .addAnnotatedClass(CollectionGroup.class)
                .addAnnotatedClass(Tag.class)
                .addAnnotatedClass(Category.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_library_browse_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
    }

    @AfterAll
    static void shutdown() {
        if (sessionFactory != null) sessionFactory.close();
    }

    @Test
    void bookWorkIsBrowsableInsideVideoOnlyLibraryAndTypeFilterFollowsRealMediaType() {
        UUID libraryId;
        UUID bookAssetId;
        UUID videoAssetId;
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            MediaLibrary videoLibrary = MediaLibrary.builder()
                    .name("二号视频库").allowedMediaTypes(new ArrayList<>(List.of("VIDEO")))
                    .settings(new HashMap<>()).metadataRetention("LONG_TERM")
                    .localMetadataRoot("/tmp/" + UUID.randomUUID())
                    .displayOrder(0).isDefault(false).build();
            em.persist(videoLibrary);
            libraryId = videoLibrary.getId();

            Asset book = Asset.builder().title("溪畔札记").mediaType("BOOK").build();
            Asset video = Asset.builder().title("山村纪录片").mediaType("VIDEO").build();
            em.persist(book);
            em.persist(video);
            bookAssetId = book.getId();
            videoAssetId = video.getId();

            em.persist(CollectionGroup.builder()
                    .libraryId(libraryId).assetId(bookAssetId).workKey("work-book").groupKey("body-book-1-TXT")
                    .organizationMode("SINGLE").title("溪畔札记")
                    .versionTraits(new HashMap<>()).sourceSnapshot(new HashMap<>(Map.of("mediaType", "BOOK")))
                    .adoptedMetadata(new HashMap<>()).lockedFields(new ArrayList<>())
                    .syncState("SYNCED").status("ACTIVE").build());
            em.persist(CollectionGroup.builder()
                    .libraryId(libraryId).assetId(videoAssetId).workKey("work-video").groupKey("body-video-1-MP4")
                    .organizationMode("SINGLE").title("山村纪录片")
                    .versionTraits(new HashMap<>()).sourceSnapshot(new HashMap<>(Map.of("mediaType", "VIDEO")))
                    .adoptedMetadata(new HashMap<>()).lockedFields(new ArrayList<>())
                    .syncState("SYNCED").status("ACTIVE").build());
            em.getTransaction().commit();
        }

        try (EntityManager em = sessionFactory.createEntityManager()) {
            CollectionGroupRepository groups = new JpaRepositoryFactory(em).getRepository(CollectionGroupRepository.class);

            // 库详情默认不带类型参数：BOOK 作品必须出现在仅声明 VIDEO 的库里。
            List<CollectionGroup> unfiltered = groups.browseByType(List.of(libraryId), null);
            assertThat(unfiltered).extracting(CollectionGroup::getGroupKey)
                    .containsExactlyInAnyOrder("body-book-1-TXT", "body-video-1-MP4");

            // 显式按图书筛选：按作品真实 mediaType 命中，与库声明类型无关。
            List<CollectionGroup> booksOnly = groups.browseByType(List.of(libraryId), "BOOK");
            assertThat(booksOnly).extracting(CollectionGroup::getAssetId).containsExactly(bookAssetId);

            List<CollectionGroup> videosOnly = groups.browseByType(List.of(libraryId), "VIDEO");
            assertThat(videosOnly).extracting(CollectionGroup::getAssetId).containsExactly(videoAssetId);

            // 无类型浏览 JPQL 同样不读库配置。
            assertThat(groups.browse(List.of(libraryId))).hasSize(2);
            assertThat(groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryId)).hasSize(2);
        }
    }
}
