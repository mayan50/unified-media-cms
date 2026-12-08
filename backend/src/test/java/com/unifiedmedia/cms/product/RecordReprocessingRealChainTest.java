package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import com.unifiedmedia.cms.service.RecordReprocessingService;
import com.unifiedmedia.cms.service.SettingsService;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-2 真实接线回归：RecordReprocessingService → 真实 ProductService → 真实 ReprocessMetadataReuseService
 * 全程不 mock 任一被测服务，只在存储扫描/识别/执行派发这些外部边界打桩。
 *
 * <p>区别于 RecordReprocessingServiceTest（ProductService 被 mock）与
 * ProductReprocessSubmissionTest（手工构造 selectedPaths）：本测试证明“成功单文件记录 → 选新目标 →
 * 勾选复用”这条真实点击链路可以建立运行，且复用沿既有选择/快照通道经过诚实的单文件校验。
 * 数据全部驻留一次性 H2（PostgreSQL 兼容模式），无外部副作用。
 */
class RecordReprocessingRealChainTest {
    private static final String HASH = "a".repeat(64);
    private SessionFactory sessionFactory;

    private StorageNodeRepository nodes;
    private PipelineJobRepository jobs;
    private PipelineRunRepository runs;
    private PipelineTaskRepository tasks;
    private AssetRepository assets;
    private BookWorkMetadataRepository works;

    private PipelineJobService execution;
    private JobSourceScanner scanner;
    private FileRecognitionService recognition;
    private BookContentLocation locations;
    private SettingsService settings;
    private NodeDefaultSettingsService defaults;
    private OrganizerCapabilityService capabilities;

    private final List<BookRunConfiguration.Request> capturedPlans = new ArrayList<>();

    private StorageNode node;
    private UUID oldJobId, runId, taskId, assetId;
    private EntityManager em;

    @TempDir
    Path tempRoot;

    @BeforeEach
    void boot() {
        var cfg = new Configuration()
                .addAnnotatedClass(StorageNode.class)
                .addAnnotatedClass(PipelineJob.class)
                .addAnnotatedClass(PipelineRun.class)
                .addAnnotatedClass(PipelineTask.class)
                .addAnnotatedClass(Asset.class)
                .addAnnotatedClass(AssetFile.class)
                .addAnnotatedClass(AssetAttachment.class)
                .addAnnotatedClass(BookWorkMetadata.class)
                .addAnnotatedClass(Tag.class)
                .addAnnotatedClass(Category.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_reprocess_chain_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
        em = sessionFactory.createEntityManager();
        var factory = new JpaRepositoryFactory(em);
        nodes = factory.getRepository(StorageNodeRepository.class);
        jobs = factory.getRepository(PipelineJobRepository.class);
        runs = factory.getRepository(PipelineRunRepository.class);
        tasks = factory.getRepository(PipelineTaskRepository.class);
        assets = factory.getRepository(AssetRepository.class);
        works = factory.getRepository(BookWorkMetadataRepository.class);

        execution = mock(PipelineJobService.class);
        scanner = mock(JobSourceScanner.class);
        recognition = mock(FileRecognitionService.class);
        locations = mock(BookContentLocation.class);
        settings = mock(SettingsService.class);
        defaults = mock(NodeDefaultSettingsService.class);
        capabilities = mock(OrganizerCapabilityService.class);
        capturedPlans.clear();
        seed();
    }

    @org.junit.jupiter.api.AfterEach
    void shutdown() {
        if (em != null) em.close();
        if (sessionFactory != null) sessionFactory.close();
    }

    private void seed() {
        em.getTransaction().begin();
        node = nodes.save(StorageNode.builder().name("本地存储").providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).isMaintaining(false).build());

        var oldJob = PipelineJob.builder().name("原整理").status("SUCCESS")
                .jobConfigs(new LinkedHashMap<>()).build();
        jobs.save(oldJob);
        oldJobId = oldJob.getId();

        var run = PipelineRun.builder().jobId(oldJobId).status(PipelineRunStatus.SUCCESS)
                .inputStorageNodeIdSnapshot(node.getId()).inputPathSnapshot("/fixture/input")
                .jobConfigsSnapshot(new LinkedHashMap<>(Map.of(PipelineKeys.PRODUCT_ID,
                        BuiltInProductCatalog.NOVEL_ORGANIZER_ID))).build();
        runs.save(run);
        runId = run.getId();

        var asset = Asset.builder().title("旧书名").mediaType("BOOK").build();
        assets.save(asset);
        assetId = asset.getId();

        var work = new BookWorkMetadata();
        work.setAssetId(assetId);
        work.setTitle("旧书名");
        work.setSummary("旧简介");
        work.setAuthors(new ArrayList<>(List.of("作者甲")));
        var tag = new Tag();
        tag.setName("旧标签-" + UUID.randomUUID());
        em.persist(tag);
        work.setTags(new java.util.LinkedHashSet<>(List.of(tag)));
        work.setLockedFields(new java.util.LinkedHashSet<>(List.of("title", "tags")));
        works.save(work);

        var task = PipelineTask.builder().jobId(oldJobId).runId(runId)
                .filePath("/fixture/input/book.txt").assetId(assetId).status("SUCCESS")
                .inputContentHash(HASH).build();
        tasks.save(task);
        taskId = task.getId();
        em.getTransaction().commit();
    }

    private VfsFile bookFile() {
        return VfsFile.builder().storageNodeId(node.getId()).providerType("LOCAL")
                .remotePath("/fixture/input/book.txt").fileName("book.txt").format(MediaFormat.TXT)
                .contentHash(HASH).build();
    }

    /** Mirrors the production @Transactional boundary that the bare service would get from its Spring proxy. */
    private void inTx(Runnable action) {
        em.getTransaction().begin();
        try {
            action.run();
            em.getTransaction().commit();
        } catch (RuntimeException failure) {
            if (em.getTransaction().isActive()) em.getTransaction().rollback();
            throw failure;
        }
    }

    private RecordReprocessingService newService() {
        when(settings.getSetting(anyString())).thenReturn(Optional.empty());
        when(locations.target()).thenReturn(new BookContentLocation.Target(node, "/fixture/default"));
        when(capabilities.check(anyString(), any())).thenReturn(new OrganizerCapabilityService.Capability(
                "x", true, true, OrganizerCapabilityService.State.READY_UNCHECKED,
                "", "能力", "plugin", "node", true));
        when(scanner.scanFiles(eq(node), anyString())).thenReturn(List.of(bookFile()));
        when(recognition.recognize(any())).thenReturn(new FileRecognitionService.Result(
                "/fixture/input/book.txt", "TXT", null, null, HASH, List.of(), null, "BOOK", null, null, null));

        when(execution.submitBookJob(anyString(), any(), anyString(), any(), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> configs = invocation.getArgument(3);
            capturedPlans.add(invocation.getArgument(4));
            var job = PipelineJob.builder().name(invocation.getArgument(0)).status("PENDING").triggerMode("MANUAL")
                    .inputStorageNodeId(invocation.getArgument(1)).inputPathText(invocation.getArgument(2))
                    .sourceFileAction("NONE").jobConfigs(new LinkedHashMap<>(configs)).build();
            jobs.save(job);
            return PipelineJobResponse.from(job, Map.of(), Map.of());
        });
        when(execution.startRun(any(UUID.class))).thenAnswer(invocation -> {
            var run = PipelineRun.builder().jobId(invocation.getArgument(0)).status(PipelineRunStatus.QUEUED).build();
            runs.save(run);
            return run;
        });

        var product = new ProductService(OrganizerTestSources.catalog(), execution, nodes, locations, settings,
                new ObjectMapper(), scanner, defaults, capabilities);
        ReflectionTestUtils.setField(product, "recognition", recognition);
        var reuseService = new ReprocessMetadataReuseService(tasks, works, assets, runs);
        return new RecordReprocessingService(runs, tasks, jobs, product, execution, reuseService,
                mock(BookArchiveCorrection.class));
    }

    @Test
    void realChainReusesSingleFileRecordIntoNewTargetAndCreatesARun() throws Exception {
        var outputDir = Files.createDirectory(tempRoot.resolve("library-b")).toRealPath().toString();
        var target = new ProductJobRequest.StoragePath(node.getId(), outputDir);

        var submission = new java.util.concurrent.atomic.AtomicReference<ProductService.Submission>();
        inTx(() -> submission.set(newService().start("task", taskId,
                new RecordReprocessingService.Request(target, true))));
        var result = submission.get();

        assertThat(result.status()).isEqualTo("QUEUED");
        assertThat(result.jobId()).isNotEqualTo(oldJobId);
        assertThat(result.runId()).isNotNull();

        // A genuinely new job and run were persisted through the real repositories.
        assertThat(jobs.count()).isEqualTo(2);
        assertThat(runs.count()).isEqualTo(2);
        var freshJob = jobs.findById(result.jobId()).orElseThrow();
        var freshRun = runs.findById(result.runId()).orElseThrow();
        assertThat(freshRun.getJobId()).isEqualTo(freshJob.getId());
        assertThat(freshRun.getStatus()).isEqualTo(PipelineRunStatus.QUEUED);

        // fullReprocess and the single-file freeze ride the ordinary selected-inputs channel.
        assertThat(freshJob.getJobConfigs()).containsEntry("product.fullReprocess", true);
        @SuppressWarnings("unchecked")
        var freeze = (List<Map<String, Object>>) freshJob.getJobConfigs().get(SelectedOrganizerInputs.KEY);
        assertThat(freeze).hasSize(1);
        assertThat(freeze.get(0)).containsEntry("path", "/fixture/input/book.txt");

        // The reuse bibliography is bound to the current file identity; no provider/internet/AI plan survives.
        assertThat(capturedPlans).hasSize(1);
        var plan = capturedPlans.get(0);
        assertThat(plan.selected()).isNotNull();
        assertThat(plan.selected().metadata().source())
                .isEqualTo(ReprocessMetadataReuseService.REUSE_SOURCE);
        assertThat(plan.selected().path()).isEqualTo("/fixture/input/book.txt");
        assertThat(plan.selected().contentHash()).isEqualTo(HASH);
        assertThat(plan.sources()).isEmpty();
        assertThat(plan.internet()).isFalse();
        assertThat(plan.identityAi()).isFalse();
        assertThat(plan.outputStorage()).isEqualTo(node.getId());

        // Identity is recomputed once; the storage boundary is read but nothing else is called.
        verify(recognition).recognize(any());
    }

    @Test
    void realChainRefusesReuseWhenTheSingleFileIsNoLongerInTheFreshScan() throws Exception {
        var outputDir = Files.createDirectory(tempRoot.resolve("library-b2")).toRealPath().toString();
        var service = newService();
        // Re-stub after construction so the boundary returns a changed directory, not the seeded file.
        when(scanner.scanFiles(eq(node), anyString())).thenReturn(List.of(
                VfsFile.builder().storageNodeId(node.getId()).providerType("LOCAL")
                        .remotePath("/fixture/input/other.txt").fileName("other.txt").format(MediaFormat.TXT)
                        .contentHash("b".repeat(64)).build()));
        when(recognition.recognize(any())).thenReturn(new FileRecognitionService.Result(
                "/fixture/input/other.txt", "TXT", null, null, "b".repeat(64), List.of(), null, "BOOK", null, null, null));

        assertThatThrownBy(() -> inTx(() -> service.start("task", taskId,
                new RecordReprocessingService.Request(
                        new ProductJobRequest.StoragePath(node.getId(), outputDir), true))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("所选文件已变化或不在当前目录");

        // Honest validation failure: no job/run is created, no bypass around the selection channel.
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(runs.count()).isEqualTo(1);
        verify(execution, never()).startRun(any(UUID.class));
    }

    @Test
    void realChainRefusesReuseWhenSamePathBytesWereReplacedBeforeSubmit() throws Exception {
        var outputDir = Files.createDirectory(tempRoot.resolve("library-b3")).toRealPath().toString();
        var service = newService();
        String replacedHash = "c".repeat(64);
        // Same path, different bytes: the file was swapped after the original task finished.
        when(scanner.scanFiles(eq(node), anyString())).thenReturn(List.of(
                VfsFile.builder().storageNodeId(node.getId()).providerType("LOCAL")
                        .remotePath("/fixture/input/book.txt").fileName("book.txt").format(MediaFormat.TXT)
                        .contentHash(replacedHash).build()));
        when(recognition.recognize(any())).thenReturn(new FileRecognitionService.Result(
                "/fixture/input/book.txt", "TXT", null, null, replacedHash, List.of(), null, "BOOK", null, null, null));

        assertThatThrownBy(() -> inTx(() -> service.start("task", taskId,
                new RecordReprocessingService.Request(
                        new ProductJobRequest.StoragePath(node.getId(), outputDir), true))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("原文件内容已变化");

        // Honest identity refusal: no job/run created, no execution dispatch, no silent re-binding
        // of the old bibliography onto the new bytes.
        assertThat(jobs.count()).isEqualTo(1);
        assertThat(runs.count()).isEqualTo(1);
        verify(execution, never()).startRun(any(UUID.class));
        verify(execution, never()).submitBookJob(anyString(), any(), anyString(), any(), any());
    }

    @Test
    void realChainWithoutReuseSubmitsOrdinaryReprocessWithNoSelectedSnapshot() throws Exception {
        var outputDir = Files.createDirectory(tempRoot.resolve("library-c")).toRealPath().toString();
        inTx(() -> newService().start("task", taskId,
                new RecordReprocessingService.Request(
                        new ProductJobRequest.StoragePath(node.getId(), outputDir), false)));

        assertThat(capturedPlans).hasSize(1);
        assertThat(capturedPlans.get(0).selected()).isNull();
        assertThat(jobs.count()).isEqualTo(2);
        assertThat(runs.count()).isEqualTo(2);
        verify(recognition, never()).recognize(any());
    }
}
