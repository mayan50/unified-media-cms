package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookVersionDraftService;
import com.unifiedmedia.cms.content.TaskImageStagingService;
import com.unifiedmedia.cms.content.TaskMetadataStagingService;
import com.unifiedmedia.cms.controller.ScrapeController;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineSourceArbitration;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;
import com.unifiedmedia.cms.pipeline.core.ScrapeStatus;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.pipeline.sync.AssetSyncService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.plugin.SourceSearchService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookDetailRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.ResumeCredential;
import com.unifiedmedia.cms.service.RunResumeHandover;
import com.unifiedmedia.cms.service.SourceArbitrationCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 第一阶段回归验收：
 * 1. 全量查完已选来源再统一匹配/裁决（《余生为期GL》《荆棘之城》《师尊你离我远点》及真实带 GL 题名）；
 * 2. 跨来源采用（长佩暂停采用晋江并恢复原任务）；
 * 3. 混合搜索与裁决上下文接口（默认全局启用源、临时加选/减选/单选不改全局配置）；
 * 4. 全未命中时不因无匹配/作者冲突误暂停，交由后续互联网补充与 AI 开关控制。
 */
class Stage1MetadataMatchingAndHybridSearchTest {

    private static BookMetadataPlugin.Input input(String title, String author) {
        return new BookMetadataPlugin.Input(title, author, null, null, MetadataLookupCache.none(), () -> null, () -> {});
    }

    private static BookMetadataPlugin.Result found(String title, String author, String sourceId) {
        return found(title, author, sourceId, sourceId + "-1", null, null);
    }

    private static BookMetadataPlugin.Result found(String title, String author, String sourceId,
                                                   String externalId, String isbn, String publisher) {
        var fields = new LinkedHashMap<String, FieldValue>();
        fields.put("title", FieldValue.of(title, Confidence.HIGH));
        fields.put("author", FieldValue.of(author, Confidence.HIGH));
        fields.put("externalIds", FieldValue.of(List.of(Map.of("source", sourceId, "identifier", externalId)), Confidence.HIGH));
        if (isbn != null) fields.put("isbn", FieldValue.of(isbn, Confidence.HIGH));
        if (publisher != null) fields.put("publisher", FieldValue.of(publisher, Confidence.HIGH));
        return new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND, Map.copyOf(fields), null, true, List.of(), null);
    }

    private static BookMetadataPlugin.Result notFound() {
        return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
    }

    private static BookMetadataPlugin.Result needsSelection(String sourceId, String title, String author,
                                                            List<String> recs, TitleMatchUtil.MatchReason reason) {
        return needsSelection(sourceId, title, author, recs, reason, List.of());
    }

    private static BookMetadataPlugin.Result needsSelection(String sourceId, String title, String author,
                                                            List<String> recs, TitleMatchUtil.MatchReason reason,
                                                            List<SourceArbitrationRequest.CandidateSummary> candidates) {
        return new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION,
                Map.of(),
                null,
                false,
                List.of(),
                new SourceArbitrationRequest(sourceId, title, author, Math.max(recs.size(), candidates.size()),
                        recs, reason, candidates));
    }

    @Test
    void yuShengWeiQiGlTriesVerbatimThenStrippedVariantAndQueriesAllSources() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var changpei = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var jjwxc = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1", changpei),
                "jjwxc", new Pf4jPluginManager.MetadataCapability("p-jj", "1", jjwxc)));

        var changpeiQueries = new ArrayList<String>();
        var jjwxcQueries = new ArrayList<String>();
        // 对照1：《余生为期GL》，长佩返回近名与错作者候选，晋江去 GL 变体命中闵然 → 逐条过滤后自动采用晋江
        when(changpei.lookup(any())).thenAnswer(call -> {
            BookMetadataPlugin.Input in = call.getArgument(0);
            changpeiQueries.add(in.title());
            return needsSelection("changpei", in.title(), in.author(),
                    List.of("余生为期番外", "余生为期"),
                    TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                    List.of(
                            new SourceArbitrationRequest.CandidateSummary("changpei", "cp-near", "余生为期番外", List.of("闵然"), null, null),
                            new SourceArbitrationRequest.CandidateSummary("changpei", "cp-wrong", "余生为期", List.of("其他作者"), null, null)
                    ));
        });
        when(jjwxc.lookup(any())).thenAnswer(call -> {
            BookMetadataPlugin.Input in = call.getArgument(0);
            jjwxcQueries.add(in.title());
            if ("余生为期".equals(in.title()) && "闵然".equals(in.author())) {
                return found("余生为期", "闵然", "jjwxc");
            }
            return notFound();
        });

        var stage = new BookMetadataStage(plugins);
        var plan = stage.plan(List.of("changpei", "jjwxc"));
        var saved = new ArrayList<BookMetadataStage.RecordedSource>();
        var result = stage.execute(plan, s -> input("余生为期GL", "闵然"),
                (s, r) -> saved.add(new BookMetadataStage.RecordedSource(s, r)), () -> {});

        assertThat(changpeiQueries).containsExactly("余生为期GL", "余生为期");
        assertThat(jjwxcQueries).containsExactly("余生为期GL", "余生为期");
        assertThat(result.needsSelection()).isFalse();
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);
        assertThat(saved.get(1).result().fields().get("title").value()).isEqualTo("余生为期");
    }

    @Test
    void realGlTitleMatchesVerbatimWithoutStripping() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var jjwxc = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "jjwxc", new Pf4jPluginManager.MetadataCapability("p-jj", "1", jjwxc)));

        var queries = new ArrayList<String>();
        when(jjwxc.lookup(any())).thenAnswer(call -> {
            BookMetadataPlugin.Input in = call.getArgument(0);
            queries.add(in.title());
            if ("恋上女老师GL".equals(in.title())) {
                return found("恋上女老师GL", "示例作者", "jjwxc");
            }
            return notFound();
        });

        var stage = new BookMetadataStage(plugins);
        var result = stage.execute(stage.plan(List.of("jjwxc")), s -> input("恋上女老师GL", "示例作者"),
                (s, r) -> {}, () -> {});

        assertThat(queries).containsExactly("恋上女老师GL");
        assertThat(result.needsSelection()).isFalse();
        assertThat(result.sources().get(0).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);
    }

    @Test
    void jingJiZhiChengAuthorConflictDoesNotBlockSubsequentValidSource() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var changpei = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var douban = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "changpei", new Pf4jPluginManager.MetadataCapability("p-cp", "1", changpei),
                "douban", new Pf4jPluginManager.MetadataCapability("p-db", "1", douban)));

        when(changpei.lookup(any())).thenReturn(needsSelection(
                "changpei", "荆棘之城", "萨拉·沃特斯",
                List.of("荆棘之城 / 其他作者"), TitleMatchUtil.MatchReason.AUTHOR_CONFLICT));
        when(douban.lookup(any())).thenReturn(found("荆棘之城", "[英]萨拉·沃特斯", "douban"));

        var stage = new BookMetadataStage(plugins);
        var result = stage.execute(stage.plan(List.of("changpei", "douban")),
                s -> input("荆棘之城", "萨拉·沃特斯"), (s, r) -> {}, () -> {});

        assertThat(result.sources()).hasSize(2);
        assertThat(result.needsSelection()).isFalse();
        assertThat(result.sources().get(1).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);
    }

    @Test
    void conflictingFoundWorksAcrossSourcesTriggerUnifiedArbitration() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var sourceA = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var sourceB = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "sourceA", new Pf4jPluginManager.MetadataCapability("p-a", "1", sourceA),
                "sourceB", new Pf4jPluginManager.MetadataCapability("p-b", "1", sourceB)));

        when(sourceA.lookup(any())).thenReturn(found("荆棘之城", "作者甲", "sourceA"));
        when(sourceB.lookup(any())).thenReturn(found("荆棘之城", "作者乙", "sourceB"));

        var stage = new BookMetadataStage(plugins);
        var result = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("荆棘之城", null), (s, r) -> {}, () -> {});

        assertThat(result.sources()).hasSize(2);
        assertThat(result.needsSelection()).isTrue();
    }

    @Test
    void foundPlusCredibleDifferentEditionMustPauseWhileFoundPlusWrongAuthorAutoAdopts() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var sourceA = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var sourceB = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "sourceA", new Pf4jPluginManager.MetadataCapability("p-a", "1", sourceA),
                "sourceB", new Pf4jPluginManager.MetadataCapability("p-b", "1", sourceB)));

        // 对照2：一家命中 FOUND（含出版社/ISBN），另一家有同样可信但不同版本的候选 + 错作者 + 近名 → 只把有冲突的可信候选送入裁决
        when(sourceA.lookup(any())).thenReturn(found("荆棘之城", "萨拉·沃特斯", "sourceA", "sa-1", "9787208106215", "上海人民出版社"));
        when(sourceB.lookup(any())).thenReturn(needsSelection(
                "sourceB", "荆棘之城", "萨拉·沃特斯",
                List.of("荆棘之城", "荆棘之城", "荆棘之城外传"),
                TitleMatchUtil.MatchReason.MULTIPLE_PUBLICATIONS,
                List.of(
                        new SourceArbitrationRequest.CandidateSummary("sourceB", "sb-ed2", "荆棘之城", List.of("萨拉·沃特斯"),
                                "译林版简介", "译林出版社 · 2018", "9787544771234", "译林出版社", "2018-09", "zh", 640, null, List.of(), List.of()),
                        new SourceArbitrationRequest.CandidateSummary("sourceB", "sb-wrong", "荆棘之城", List.of("其他作者"),
                                "同名异作", null),
                        new SourceArbitrationRequest.CandidateSummary("sourceB", "sb-near", "荆棘之城外传", List.of("萨拉·沃特斯"),
                                "近名", null)
                )));

        var stage = new BookMetadataStage(plugins);
        var counterexample = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("荆棘之城", "萨拉·沃特斯"), (s, r) -> {}, () -> {});
        assertThat(counterexample.sources()).hasSize(2);
        assertThat(counterexample.needsSelection()).isTrue();
        assertThat(counterexample.conflictCandidates()).extracting(SourceArbitrationRequest.CandidateSummary::externalId)
                .containsExactly("sa-1", "sb-ed2");

        // 同版本多站归并：两家均 FOUND 且同一 ISBN → 自动归并保留来源，不触发裁决
        when(sourceB.lookup(any())).thenReturn(found("荆棘之城", "萨拉·沃特斯", "sourceB", "sb-same", "9787208106215", "上海人民出版社"));
        var sameEdition = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("荆棘之城", "萨拉·沃特斯"), (s, r) -> {}, () -> {});
        assertThat(sameEdition.needsSelection()).isFalse();
        assertThat(sameEdition.conflictCandidates()).isEmpty();

        // 对照：一家命中 FOUND，另一家只有近名/错作者 → 自动采用正确结果
        when(sourceB.lookup(any())).thenReturn(needsSelection(
                "sourceB", "荆棘之城", "萨拉·沃特斯",
                List.of("荆棘之城外传"),
                TitleMatchUtil.MatchReason.NO_TITLE_MATCH,
                List.of(new SourceArbitrationRequest.CandidateSummary("sourceB", "sb-near", "荆棘之城外传", List.of("萨拉·沃特斯"), null, null))));
        var control = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("荆棘之城", "萨拉·沃特斯"), (s, r) -> {}, () -> {});
        assertThat(control.sources()).hasSize(2);
        assertThat(control.needsSelection()).isFalse();

        // 对照：两家均 FOUND 但 ISBN 不同版本冲突 → 交用户裁决
        when(sourceB.lookup(any())).thenReturn(found("荆棘之城", "萨拉·沃特斯", "sourceB", "sb-diff", "9787532778901", "上海译文出版社"));
        var editionConflict = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("荆棘之城", "萨拉·沃特斯"), (s, r) -> {}, () -> {});
        assertThat(editionConflict.needsSelection()).isTrue();
        assertThat(editionConflict.conflictCandidates()).extracting(SourceArbitrationRequest.CandidateSummary::externalId)
                .containsExactly("sa-1", "sb-diff");
    }

    @Test
    void allSourcesMissOrAuthorConflictDoNotFalsePauseAllowingDownstreamSwitches() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var sourceA = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        var sourceB = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "sourceA", new Pf4jPluginManager.MetadataCapability("p-a", "1", sourceA),
                "sourceB", new Pf4jPluginManager.MetadataCapability("p-b", "1", sourceB)));

        when(sourceA.lookup(any())).thenReturn(needsSelection(
                "sourceA", "无匹配作品", "某作者",
                List.of("同名异作"), TitleMatchUtil.MatchReason.AUTHOR_CONFLICT));
        when(sourceB.lookup(any())).thenReturn(needsSelection(
                "sourceB", "无匹配作品", "某作者",
                List.of("不相关书名"), TitleMatchUtil.MatchReason.NO_TITLE_MATCH));

        var stage = new BookMetadataStage(plugins);
        var result = stage.execute(stage.plan(List.of("sourceA", "sourceB")),
                s -> input("无匹配作品", "某作者"), (s, r) -> {}, () -> {});

        assertThat(result.needsSelection()).isFalse();
        assertThat(result.sources()).hasSize(2);
    }

    @Test
    void soleCredibleNeedsSelectionAutoAdoptsWhileInsufficientEvidenceExplainsWhatIsMissing() throws Exception {
        var plugins = mock(Pf4jPluginManager.class);
        var sourceA = mock(BookMetadataPlugin.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "sourceA", new Pf4jPluginManager.MetadataCapability("p-a", "1", sourceA)));

        // 1. 插件先报 NEEDS_SELECTION（如含 1 条正确条目 + 1 条错作者），逐条核对后唯一可信且证据充分 → 自动采用
        when(sourceA.lookup(any())).thenReturn(needsSelection(
                "sourceA", "师尊你离我远点", "作者甲",
                List.of("师尊你离我远点", "师尊你离我远点儿"),
                TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                List.of(
                        new SourceArbitrationRequest.CandidateSummary("sourceA", "sa-exact", "师尊你离我远点", List.of("作者甲"), "简介", null),
                        new SourceArbitrationRequest.CandidateSummary("sourceA", "sa-weak", "师尊你离我远点儿", List.of("其他作者"), "弱相关", null)
                )));
        var stage = new BookMetadataStage(plugins);
        var autoAdopted = stage.execute(stage.plan(List.of("sourceA")),
                s -> input("师尊你离我远点", "作者甲"), (s, r) -> {}, () -> {});
        assertThat(autoAdopted.needsSelection()).isFalse();
        assertThat(autoAdopted.sources().get(0).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);
        assertThat(autoAdopted.sources().get(0).result().fields().get("title").value()).isEqualTo("师尊你离我远点");

        // 2. 精确同名优于弱相关（无作者线索时，《师尊你离我远点》淘汰仅编辑距离命中的《师尊你离我远点儿》并自动采用）
        when(sourceA.lookup(any())).thenReturn(needsSelection(
                "sourceA", "师尊你离我远点", null,
                List.of("师尊你离我远点", "师尊你离我远点儿"),
                TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                List.of(
                        new SourceArbitrationRequest.CandidateSummary("sourceA", "sa-exact", "师尊你离我远点", List.of("作者甲"), "简介", null),
                        new SourceArbitrationRequest.CandidateSummary("sourceA", "sa-near", "师尊你离我远点儿", List.of("作者乙"), "近名", null)
                )));
        var exactWins = stage.execute(stage.plan(List.of("sourceA")),
                s -> input("师尊你离我远点", null), (s, r) -> {}, () -> {});
        assertThat(exactWins.needsSelection()).isFalse();
        assertThat(exactWins.sources().get(0).result().status()).isEqualTo(BookMetadataPlugin.Status.FOUND);

        // 3. 证据不足（分页未完且缺少作者线索）→ 暂停并明确说明缺少什么证据
        when(sourceA.lookup(any())).thenReturn(new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false,
                List.of("还有更多结果，请补充作者或选择作品"),
                new SourceArbitrationRequest("sourceA", "师尊你离我远点", null, 1,
                        List.of("师尊你离我远点"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                        List.of(new SourceArbitrationRequest.CandidateSummary("sourceA", "sa-exact", "师尊你离我远点", List.of("作者甲"), null, null)))));
        var insufficient = stage.execute(stage.plan(List.of("sourceA")),
                s -> input("师尊你离我远点", null), (s, r) -> {}, () -> {});
        assertThat(insufficient.needsSelection()).isTrue();
        assertThat(insufficient.arbitrationReason()).contains("分页未完").contains("作者");
        assertThat(insufficient.conflictCandidates()).hasSize(1);
    }

    @Test
    void crossSourceAdoptionResolvesChangpeiPauseWithJjwxcAndResumesOriginalTask() {
        var arbRepo = mock(PipelineSourceArbitrationRepository.class);
        var taskRepo = mock(PipelineTaskRepository.class);
        var runRepo = mock(PipelineRunRepository.class);
        var assetRepo = mock(AssetRepository.class);
        var bookDetailRepo = mock(BookDetailRepository.class);
        var metadataStaging = mock(TaskMetadataStagingService.class);
        var imageStaging = mock(TaskImageStagingService.class);
        var checkpointStore = mock(BookMetadataCheckpointStore.class);

        var service = new SourceArbitrationCommandService(
                arbRepo, taskRepo, runRepo, assetRepo, bookDetailRepo,
                mock(AssetDraftMapper.class), mock(MediaDetailDraftMapper.class),
                mock(AssetSyncService.class), mock(BookVersionDraftService.class),
                metadataStaging, imageStaging, checkpointStore);

        UUID taskId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID assetId = UUID.randomUUID();
        var task = PipelineTask.builder()
                .id(taskId).jobId(jobId).runId(runId).assetId(assetId)
                .status(PipelineTaskStatus.PENDING_ARBITRATION.name())
                .scrapeStatus(ScrapeStatus.MULTI_RESULT.name())
                .organizationOutcome(new LinkedHashMap<>(Map.of(
                        "waiting", Map.of("kind", "SOURCE", "source", "changpei", "candidates", 2))))
                .build();
        var run = PipelineRun.builder().id(runId).jobId(jobId)
                .status(PipelineRunStatus.PENDING_ARBITRATION)
                .bookPlan(Map.of("version", 1)).build();
        var pendingRow = PipelineSourceArbitration.builder()
                .id(UUID.randomUUID()).taskId(taskId).runId(runId)
                .sourceId("changpei").status(PipelineSourceArbitration.STATUS_PENDING).build();
        var asset = com.unifiedmedia.cms.entity.Asset.builder().id(assetId).title("余生为期GL").mediaType("BOOK").build();

        when(taskRepo.findById(taskId)).thenReturn(Optional.of(task));
        when(runRepo.lockJobForUpdate(jobId)).thenReturn(Optional.of(jobId));
        when(runRepo.lockById(runId)).thenReturn(Optional.of(run));
        when(taskRepo.lockById(taskId)).thenReturn(Optional.of(task));
        when(assetRepo.findById(assetId)).thenReturn(Optional.of(asset));
        when(assetRepo.lockContentOwner(assetId)).thenReturn(Optional.of(asset));
        when(arbRepo.findByTaskIdAndStatus(taskId, PipelineSourceArbitration.STATUS_PENDING))
                .thenReturn(List.of(pendingRow));
        when(arbRepo.save(any())).thenAnswer(call -> call.getArgument(0));

        var draft = new com.unifiedmedia.cms.pipeline.core.AssetDraft();
        draft.setTitle("余生为期");
        draft.setMediaType("BOOK");
        var command = new SourceArbitrationCommandService.ApplyCommand(
                taskId, assetId, "jjwxc", draft, null, pendingRow.getId());
        var result = service.applySourceSelection(command);

        assertThat(result.resolvedSource()).isEqualTo("jjwxc");
        assertThat(result.runId()).isEqualTo(runId);
        assertThat(pendingRow.getStatus()).isEqualTo(PipelineSourceArbitration.STATUS_RESOLVED);
        assertThat(pendingRow.getSafeSummary()).contains("跨来源采用").contains("jjwxc");
        assertThat(ResumeCredential.waitingKind(task)).isEqualTo("SOURCE");
        assertThat(RunResumeHandover.awaitsResume(task)).isTrue();
        verify(checkpointStore).completeDecision(eq(task), eq("changpei"), eq(true), eq(true));
    }

    @Test
    void hybridSearchUsesDefaultEnabledSourcesAndTemporaryOverrideDoesNotMutateGlobalConfig() throws Exception {
        var registry = mock(SearchProviderRegistry.class);
        var searchService = mock(SourceSearchService.class);
        var productService = mock(ProductService.class);
        var taskRepo = mock(PipelineTaskRepository.class);
        var arbRepo = mock(PipelineSourceArbitrationRepository.class);

        var controller = new ScrapeController(
                registry,
                mock(com.unifiedmedia.cms.pipeline.run.PipelineRunService.class),
                mock(com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor.class),
                taskRepo,
                mock(PipelineRunRepository.class),
                mock(com.unifiedmedia.cms.service.SourceArbitrationService.class),
                arbRepo,
                mock(SourceArbitrationCommandService.class),
                new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(BookTaskResumption.class),
                mock(com.unifiedmedia.cms.content.SourceSelectionImageService.class),
                searchService);
        ReflectionTestUtils.setField(controller, "productService", productService);

        var jjwxc = mock(ScraperSearchProvider.class);
        var changpei = mock(ScraperSearchProvider.class);
        var douban = mock(ScraperSearchProvider.class);
        when(jjwxc.getSource()).thenReturn("jjwxc");
        when(jjwxc.getLabel()).thenReturn("晋江文学城");
        when(changpei.getSource()).thenReturn("changpei");
        when(changpei.getLabel()).thenReturn("长佩文学");
        when(douban.getSource()).thenReturn("douban");
        when(douban.getLabel()).thenReturn("豆瓣");
        when(registry.getProvidersByMediaType(any())).thenReturn(List.of(jjwxc, changpei, douban));

        // 全局仅启用 jjwxc + changpei，未启用 douban
        when(productService.organizerSettings()).thenReturn(Map.of(
                "capabilities", Map.of(
                        "metadata.jjwxc", true,
                        "metadata.changpei", true,
                        "metadata.douban", false)));

        var jjDraft = new com.unifiedmedia.cms.pipeline.core.AssetDraft();
        jjDraft.setTitle("余生为期");
        jjDraft.setMediaType("BOOK");
        var jjResult = new com.unifiedmedia.cms.pipeline.core.ScraperSearchResult(
                "jjwxc", "jj-1", null, jjDraft, null, Map.of());
        var dbDraft = new com.unifiedmedia.cms.pipeline.core.AssetDraft();
        dbDraft.setTitle("余生为期");
        dbDraft.setMediaType("BOOK");
        var dbResult = new com.unifiedmedia.cms.pipeline.core.ScraperSearchResult(
                "douban", "db-1", null, dbDraft, null, Map.of());
        when(searchService.search(eq(jjwxc), any())).thenAnswer(call -> {
            ScraperSearchRequest req = call.getArgument(1);
            if ("余生为期".equals(req.getTitle())) {
                return List.of(jjResult);
            }
            return List.of();
        });
        when(searchService.search(eq(changpei), any())).thenReturn(List.of());
        when(searchService.search(eq(douban), any())).thenReturn(List.of(dbResult));

        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        // 1. 不传 sources：默认仅查全局启用的 jjwxc + changpei，不查 douban
        mvc.perform(post("/api/scrape/hybrid-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediaType\":\"Book\",\"title\":\"余生为期GL\",\"author\":\"闵然\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSources[0]").value("jjwxc"))
                .andExpect(jsonPath("$.defaultSources[1]").value("changpei"))
                .andExpect(jsonPath("$.queriedSources.length()").value(2))
                .andExpect(jsonPath("$.results.length()").value(1))
                .andExpect(jsonPath("$.results[0].source").value("jjwxc"));
        verify(searchService, never()).search(eq(douban), any());

        // 2. 临时加选 douban 且只留 douban：本次查询 douban，不写全局配置
        mvc.perform(post("/api/scrape/hybrid-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediaType\":\"Book\",\"title\":\"余生为期\",\"sources\":[\"douban\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queriedSources[0]").value("douban"))
                .andExpect(jsonPath("$.results.length()").value(1))
                .andExpect(jsonPath("$.results[0].source").value("douban"));
        verify(productService, never()).saveOrganizerSettings(any());

        // 2b. 按已关联 ID 查找：externalId 直接透传至目标来源，不经题名变体拆分
        var idCaptor = org.mockito.ArgumentCaptor.forClass(ScraperSearchRequest.class);
        mvc.perform(post("/api/scrape/hybrid-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediaType\":\"Book\",\"sources\":[\"jjwxc\"],\"externalId\":\"3676002\",\"query\":\"3676002\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queriedSources[0]").value("jjwxc"));
        verify(searchService, org.mockito.Mockito.atLeastOnce()).search(eq(jjwxc), idCaptor.capture());
        assertThat(idCaptor.getValue().getExternalId()).isEqualTo("3676002");

        // 3. 反例3：全局全关或本次临时清空来源，必须保持零来源、零查询
        mvc.perform(post("/api/scrape/hybrid-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediaType\":\"Book\",\"title\":\"余生为期\",\"sources\":[]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queriedSources.length()").value(0))
                .andExpect(jsonPath("$.results.length()").value(0));

        when(productService.organizerSettings()).thenReturn(Map.of(
                "capabilities", Map.of(
                        "metadata.jjwxc", false,
                        "metadata.changpei", false,
                        "metadata.douban", false)));
        mvc.perform(post("/api/scrape/hybrid-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediaType\":\"Book\",\"title\":\"余生为期\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSources.length()").value(0))
                .andExpect(jsonPath("$.queriedSources.length()").value(0))
                .andExpect(jsonPath("$.results.length()").value(0));

        // 恢复全局配置以验证裁决上下文返回可直接采用的 candidates 列表
        when(productService.organizerSettings()).thenReturn(Map.of(
                "capabilities", Map.of(
                        "metadata.jjwxc", true,
                        "metadata.changpei", true,
                        "metadata.douban", false)));

        // 4. 裁决上下文接口只返回具备完整外部 ID 的冲突可信候选（含 detailDraft），仅题名摘要只作查询历史
        UUID taskId = UUID.randomUUID();
        var task = PipelineTask.builder()
                .id(taskId)
                .organizationOutcome(Map.of(
                        "metadata", Map.of(
                                "sources", List.of(
                                        Map.of("source", "changpei", "status", "NEEDS_SELECTION",
                                                "candidateCount", 1,
                                                "recommendations", List.of("仅题名历史摘要"),
                                                "matchReason", "MULTIPLE_MATCHES", "matchReasonText", "多个候选仍符合现有书名和作者线索"),
                                        Map.of("source", "douban", "status", "NEEDS_SELECTION",
                                                "candidateCount", 1,
                                                "candidates", List.of(
                                                        Map.of("source", "douban", "externalId", "db-10546125", "title", "荆棘之城",
                                                                "authors", List.of("萨拉·沃特斯"), "isbn", "9787208106215",
                                                                "publisher", "上海人民出版社", "publishedDate", "2012-05")))),
                                "conflictCandidates", List.of(
                                        Map.of("source", "douban", "externalId", "db-10546125", "title", "荆棘之城",
                                                "authors", List.of("萨拉·沃特斯"), "isbn", "9787208106215",
                                                "publisher", "上海人民出版社", "publishedDate", "2012-05"),
                                        Map.of("source", "changpei", "title", "无外部ID仅题名")))))
                .build();
        var pending = PipelineSourceArbitration.builder()
                .id(UUID.randomUUID()).taskId(taskId).sourceId("douban")
                .status(PipelineSourceArbitration.STATUS_PENDING).safeSummary("需要确认").build();
        when(taskRepo.findById(taskId)).thenReturn(Optional.of(task));
        when(arbRepo.findByTaskIdAndStatus(taskId, PipelineSourceArbitration.STATUS_PENDING))
                .thenReturn(List.of(pending));

        mvc.perform(get("/api/scrape/tasks/" + taskId + "/arbitration-context"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingSource").value("douban"))
                .andExpect(jsonPath("$.checkedSources.length()").value(2))
                .andExpect(jsonPath("$.checkedSources[0].recommendations[0]").value("仅题名历史摘要"))
                .andExpect(jsonPath("$.candidates.length()").value(1))
                .andExpect(jsonPath("$.candidates[0].source").value("douban"))
                .andExpect(jsonPath("$.candidates[0].externalId").value("db-10546125"))
                .andExpect(jsonPath("$.candidates[0].assetDraft.title").value("荆棘之城"))
                .andExpect(jsonPath("$.candidates[0].detailDraft.publisher").value("上海人民出版社"))
                .andExpect(jsonPath("$.candidates[0].detailDraft.extraData.isbn").value("9787208106215"))
                .andExpect(jsonPath("$.defaultSources[0]").value("jjwxc"));
    }
}
