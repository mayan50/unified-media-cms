package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.entity.CollectionEntry;
import com.unifiedmedia.cms.entity.CollectionFile;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.service.LibraryPublicationIndexer;
import com.unifiedmedia.cms.pipeline.core.CollisionPolicy;
import com.unifiedmedia.cms.pipeline.core.PublicationPolicy;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.BookTaskPublicationWorkflow;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.CollectionEntryRepository;
import com.unifiedmedia.cms.repository.CollectionFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 选错库后经“重新处理”改投目标库的真实持久化回归（本轮任务 三/四、六）。
 *
 * <p>区别于 RecordReprocessingServiceTest 的 Mockito 契约，这里用真实 H2（PostgreSQL 兼容模式）+
 * 生产实体映射 + 生产仓库 JPQL + 真实 LibraryPublicationIndexer，证明 fullReprocess 产出的全新
 * Asset/AssetContentVersion/AssetFile 链：
 * <ol>
 *   <li>同一内容哈希、同一 groupKey 在 A、B 两个库各自成组，库间唯一域互不阻塞；</li>
 *   <li>collection_files.asset_file_id 全局唯一由真实约束兜底：旧物理文件不可能被第二次挂账，
 *       这正是 fullReprocess 必须生成新文件而不是复用旧版本的原因；</li>
 *   <li>B 库登记不改动 A 库的组、挂账与 BookWorkMetadata，旧成果按既有删除入口另行清理；</li>
 *   <li>两个库的浏览查询各自只见本组，资料媒体类型始终为 BOOK。</li>
 * </ol>
 * 数据全部驻留内存库，无外部副作用，不触碰真实云盘或用户原书。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReprocessAcrossLibrariesPersistenceTest {
    private static final String HASH = "c".repeat(64);
    private static final String REGISTRATION = "d".repeat(64);
    private static SessionFactory sessionFactory;
    private static UUID nodeId;
    private static UUID libraryA;
    private static UUID libraryB;
    private static UUID oldAssetId;
    private static UUID oldFileId;
    private static UUID newAssetId;
    private static UUID newFileId;
    private static String groupKey;

    @BeforeAll
    static void boot() {
        var cfg = new Configuration()
                .addAnnotatedClass(MediaLibrary.class)
                .addAnnotatedClass(MediaLibraryDirectory.class)
                .addAnnotatedClass(Asset.class)
                .addAnnotatedClass(BookWorkMetadata.class)
                .addAnnotatedClass(AssetContentVersion.class)
                .addAnnotatedClass(AssetFile.class)
                .addAnnotatedClass(CollectionGroup.class)
                .addAnnotatedClass(CollectionEntry.class)
                .addAnnotatedClass(CollectionFile.class)
                .addAnnotatedClass(Tag.class)
                .addAnnotatedClass(Category.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_reprocess_libraries_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
        nodeId = UUID.randomUUID();
        groupKey = "body-" + REGISTRATION + "-TXT";
        seed();
    }

    @AfterAll
    static void shutdown() {
        if (sessionFactory != null) sessionFactory.close();
    }

    private record Repos(MediaLibraryDirectoryRepository directories, MediaLibraryRepository libraries,
                         CollectionGroupRepository groups, CollectionEntryRepository entries,
                         CollectionFileRepository links, AssetRepository assets,
                         AssetContentVersionRepository versions, AssetFileRepository files,
                         BookWorkMetadataRepository works) {
        static Repos of(EntityManager em) {
            var factory = new JpaRepositoryFactory(em);
            return new Repos(factory.getRepository(MediaLibraryDirectoryRepository.class),
                    factory.getRepository(MediaLibraryRepository.class),
                    factory.getRepository(CollectionGroupRepository.class),
                    factory.getRepository(CollectionEntryRepository.class),
                    factory.getRepository(CollectionFileRepository.class),
                    factory.getRepository(AssetRepository.class),
                    factory.getRepository(AssetContentVersionRepository.class),
                    factory.getRepository(AssetFileRepository.class),
                    factory.getRepository(BookWorkMetadataRepository.class));
        }
    }

    private static LibraryPublicationIndexer indexer(Repos r) {
        return new LibraryPublicationIndexer(r.directories, r.libraries, r.groups, r.entries, r.links,
                r.assets, r.versions, r.files, mock(AssetAttachmentRepository.class),
                mock(CollectionMetadataService.class), mock(StorageAdapterRegistry.class),
                mock(TemporaryFileService.class), mock(JdbcTemplate.class));
    }

    private static BookTaskPublicationWorkflow.Plan plan(String outputDirectory) {
        return new BookTaskPublicationWorkflow.Plan(List.of(),
                new PublicationPolicy("fixed", "books/{{name}}", "books/{{name}}/art", CollisionPolicy.DEMOTE),
                nodeId, outputDirectory, Map.of(), null);
    }

    private static void seed() {
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();

            var a = MediaLibrary.builder().name("一号书库").allowedMediaTypes(new ArrayList<>(List.of("BOOK")))
                    .settings(new HashMap<>()).metadataRetention("LONG_TERM")
                    .localMetadataRoot("/tmp/" + UUID.randomUUID()).displayOrder(0).isDefault(false).build();
            var b = MediaLibrary.builder().name("二号书库").allowedMediaTypes(new ArrayList<>(List.of("VIDEO")))
                    .settings(new HashMap<>()).metadataRetention("LONG_TERM")
                    .localMetadataRoot("/tmp/" + UUID.randomUUID()).displayOrder(1).isDefault(false).build();
            em.persist(a);
            em.persist(b);
            libraryA = a.getId();
            libraryB = b.getId();

            em.persist(MediaLibraryDirectory.builder().libraryId(libraryA).storageNodeId(nodeId)
                    .rootPath("/libs/a").role("MEDIA_FORMAL").displayName("A 正式位").build());
            em.persist(MediaLibraryDirectory.builder().libraryId(libraryB).storageNodeId(nodeId)
                    .rootPath("/libs/b").role("MEDIA_FORMAL").displayName("B 正式位").build());

            // 第一次整理：作品落库 A。
            oldAssetId = persistBook(em, "溪畔札记", "/libs/a/body/book.txt");
            oldFileId = em.createQuery(
                            "select f.id from AssetFile f where f.assetId = :asset", UUID.class)
                    .setParameter("asset", oldAssetId).getSingleResult();
            em.getTransaction().commit();
        }
    }

    /** 模拟一次完整整理产出：work + version + 正式文件，全部为全新行（fullReprocess 语义）。 */
    private static UUID persistBook(EntityManager em, String title, String formalPath) {
        var asset = Asset.builder().title(title).mediaType("BOOK").build();
        em.persist(asset);
        var work = new BookWorkMetadata();
        work.setAssetId(asset.getId());
        work.setTitle(title);
        work.setAuthors(new ArrayList<>(List.of("作者甲")));
        em.persist(work);

        var file = AssetFile.builder().assetId(asset.getId()).storageNodeId(nodeId)
                .remotePath(formalPath).fileName("book.txt").contentHash(HASH)
                .mimeType("text/plain").mediaCategory("BOOK").mediaFormat("TXT")
                .mediaDetails(new HashMap<>(Map.of("assetRole", "FORMAL_MEDIA"))).build();
        em.persist(file);

        var version = AssetContentVersion.builder().assetId(asset.getId()).documentFileId(file.getId())
                .contentHash(HASH).registrationHash(REGISTRATION)
                .registrationIdentity(Map.of("rawHash", HASH)).logicalName("book.txt")
                .sourceFormat("TXT").charsetName("UTF-8").lineCount(10).nonWhitespaceCharCount(100)
                .chapterCatalog(new ChapterCatalog(HASH, List.of(), false)).build();
        em.persist(version);
        file.setContentVersionId(version.getId());
        em.persist(file);
        return asset.getId();
    }

    @Test
    @Order(1)
    void reprocessingToLibraryBRegistersFreshAssetWithoutBlockingOnLibraryAAndKeepsOldRowsIntact() {
        UUID groupA;
        UUID groupB;
        UUID oldVersionId;
        UUID newVersionId;
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            var r = Repos.of(em);
            oldVersionId = r.versions.findByAssetIdOrderByCreatedAtAsc(oldAssetId).get(0).getId();

            // 既有成果先在 A 库登记（第一次整理的发布阶段）。
            groupA = r.links.findByGroupIdOrderByPositionAsc(
                            indexer(r).register(oldAssetId, oldVersionId, plan("/libs/a")).orElseThrow())
                    .get(0).getGroupId();

            // 经“重新处理”改投 B 库：fullReprocess 保证全新 Asset/Version/AssetFile（BookInputReuseService 对
            // fullReprocess 直接返回空复用），即使内容哈希与格式完全相同也走新行，绝不回挂旧版本。
            newAssetId = persistBook(em, "溪畔札记", "/libs/b/body/book.txt");
            newVersionId = r.versions.findByAssetIdOrderByCreatedAtAsc(newAssetId).get(0).getId();
            newFileId = r.files.findByAssetId(newAssetId).get(0).getId();
            groupB = indexer(r).register(newAssetId, newVersionId, plan("/libs/b")).orElseThrow();
            em.getTransaction().commit();
        }

        try (EntityManager em = sessionFactory.createEntityManager()) {
            var r = Repos.of(em);
            assertThat(groupA).isNotEqualTo(groupB);
            // 同内容、同格式产生同一 groupKey；组唯一域是 (library, key)，B 库登记不被 A 库阻塞。
            assertThat(r.groups.findById(groupA).orElseThrow().getGroupKey()).isEqualTo(groupKey);
            assertThat(r.groups.findById(groupB).orElseThrow().getGroupKey()).isEqualTo(groupKey);
            assertThat(r.groups.findByLibraryIdAndGroupKey(libraryA, groupKey)).map(CollectionGroup::getId)
                    .contains(groupA);
            assertThat(r.groups.findByLibraryIdAndGroupKey(libraryB, groupKey)).map(CollectionGroup::getId)
                    .contains(groupB);
            assertThat(r.groups.findById(groupB).orElseThrow().getAssetId()).isEqualTo(newAssetId);
            assertThat(r.groups.findById(groupB).orElseThrow().getSourceSnapshot()).containsEntry("mediaType", "BOOK");

            // 挂账各归各库，旧物理文件没有被搬移或二次挂账。
            assertThat(r.links.findByAssetFileId(oldFileId).orElseThrow().getGroupId()).isEqualTo(groupA);
            assertThat(r.links.findByAssetFileId(newFileId).orElseThrow().getGroupId()).isEqualTo(groupB);
            assertThat(r.links.findByGroupIdOrderByPositionAsc(groupA)).hasSize(1);
            assertThat(r.links.findByGroupIdOrderByPositionAsc(groupB)).hasSize(1);

            // 库内浏览彼此隔离；视频类型库同样可见 BOOK 作品（类型按资料真实值，不被库声明改写）。
            assertThat(r.groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryA)).extracting(CollectionGroup::getId)
                    .containsExactly(groupA);
            assertThat(r.groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(libraryB)).extracting(CollectionGroup::getId)
                    .containsExactly(groupB);

            // A 库旧作品资料原样保留，等待既有删除入口按规则清理，而不是被新跑的任务改写。
            var oldWork = r.works.findById(oldAssetId).orElseThrow();
            assertThat(oldWork.getTitle()).isEqualTo("溪畔札记");
            assertThat(r.works.findAll()).hasSize(2);
            assertThat(r.assets.findById(newAssetId).orElseThrow().getMediaType()).isEqualTo("BOOK");
        }
    }

    @Test
    @Order(2)
    void globalAssetFileUniquenessRejectsRebindingTheOldPhysicalFileToLibraryB() {
        // 先确保上一用例的 B 库组已存在（H2 内存库跨用例共享，类内顺序执行）。
        UUID groupB;
        UUID entryB;
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            var r = Repos.of(em);
            if (r.groups.findByLibraryIdAndGroupKey(libraryB, groupKey).isEmpty()) {
                newAssetId = persistBook(em, "溪畔札记", "/libs/b/body/book.txt");
                var versionId = r.versions.findByAssetIdOrderByCreatedAtAsc(newAssetId).get(0).getId();
                newFileId = r.files.findByAssetId(newAssetId).get(0).getId();
                indexer(r).register(newAssetId, versionId, plan("/libs/b")).orElseThrow();
            }
            groupB = r.groups.findByLibraryIdAndGroupKey(libraryB, groupKey).orElseThrow().getId();
            entryB = r.entries.findByGroupIdOrderByPositionAsc(groupB).get(0).getId();
            em.getTransaction().commit();
        }

        // 试图把 A 库的旧物理文件再挂到 B 库：真实唯一约束必须拒绝，而不是产生静默双归属。
        assertThatThrownBy(() -> {
            try (EntityManager em = sessionFactory.createEntityManager()) {
                em.getTransaction().begin();
                var links = new JpaRepositoryFactory(em).getRepository(CollectionFileRepository.class);
                links.save(CollectionFile.builder().groupId(groupB).entryId(entryB).assetFileId(oldFileId)
                        .contentSha256(HASH).fileRole("FORMAL_MEDIA").position(9).build());
                em.flush();
            }
        }).hasStackTraceContaining("Unique");

        // 约束回滚后旧挂账仍只属于 A 库，没有任何半成功行残留。
        try (EntityManager em = sessionFactory.createEntityManager()) {
            var links = new JpaRepositoryFactory(em).getRepository(CollectionFileRepository.class);
            assertThat(links.findByAssetFileId(oldFileId).orElseThrow().getGroupId())
                    .isNotEqualTo(groupB);
            assertThat(links.findAll()).hasSize(2);
        }
    }
}
