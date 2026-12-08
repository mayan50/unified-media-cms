package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.TitleMatchUtil;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookMetadataStageTest {
    @Test void automaticSourceResultCompletesAuthorsBeforeCheckpoint() throws Exception {
        var plan=plan();var complete=mock(AuthorProfileEnrichment.class);
        var found=new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,Map.of("title",com.unifiedmedia.cms.pipeline.core.FieldValue.of("作品",com.unifiedmedia.cms.pipeline.core.Confidence.HIGH)),null,true,List.of(),null);
        when(first.lookup(any())).thenReturn(found);when(second.lookup(any())).thenReturn(missing());
        when(complete.complete(any(),any(),any())).thenAnswer(call->call.getArgument(1));
        var saved=new ArrayList<BookMetadataStage.RecordedSource>();
        new BookMetadataStage(plugins,complete).execute(plan,this::input,(source,value)->saved.add(new BookMetadataStage.RecordedSource(source,value)),()->{});
        verify(complete).complete(eq("a"),same(found),any());assertSame(found,saved.get(0).result());
    }
    private final Pf4jPluginManager plugins = mock(Pf4jPluginManager.class);
    private final BookMetadataStage stage = new BookMetadataStage(plugins);
    private final BookMetadataPlugin first = mock(BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
    private final BookMetadataPlugin second = mock(BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
    private BookMetadataStage.Plan plan() {
        when(plugins.captureBookMetadata()).thenReturn(Map.of(
                "a", new Pf4jPluginManager.MetadataCapability("plugin-a", "1", first),
                "b", new Pf4jPluginManager.MetadataCapability("plugin-b", "1", second)));
        return stage.plan(List.of("a", "b"));
    }
    private BookMetadataPlugin.Input input(String source) {
        return new BookMetadataPlugin.Input("作品", null, null, null, MetadataLookupCache.none(), () -> null, () -> {});
    }
    private BookMetadataPlugin.Result missing() {
        return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
    }
    private BookMetadataStage.Plan policy(int attempts, boolean proceed) {
        var original = plan();
        return new BookMetadataStage.Plan(original.sources().stream().map(source -> new BookMetadataStage.SourcePlan(
                source.sourceId(), source.pluginId(), source.version(), attempts, proceed)).toList());
    }
    @Test void retryBudgetExhaustionIsDurableErrorNotNoMatch() throws Exception {
        var plan = policy(3, true);
        when(first.lookup(any())).thenThrow(new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT));
        when(second.lookup(any())).thenReturn(missing());
        var saved = new ArrayList<BookMetadataStage.RecordedSource>();
        var result = stage.execute(plan, this::input, (source, value) -> saved.add(new BookMetadataStage.RecordedSource(source, value)), () -> {});
        assertEquals(BookMetadataPlugin.Status.ERROR, result.sources().get(0).result().status());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, result.sources().get(1).result().status());
        verify(first, times(3)).lookup(any());
        clearInvocations(first, second);
        var scope = scope();
        stage.resume(plan, scope, new BookMetadataStage.Checkpoint(scope, saved), id -> { fail(); return null; },
                (source, value) -> fail(), () -> {});
        verifyNoInteractions(first, second);
    }
    @Test void sourceCooldownSkipsRetriesAndStillUsesTheNextSource() throws Exception {
        var plan = policy(3, true);
        when(first.lookup(any())).thenThrow(new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.COOLDOWN));
        var found = new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,
                Map.of("title",FieldValue.of("作品",Confidence.HIGH)),null,true,List.of(),null);
        when(second.lookup(any())).thenReturn(found);
        var result = stage.execute(plan, this::input, (source, value) -> {}, () -> {});
        assertEquals(BookMetadataPlugin.Status.ERROR, result.sources().get(0).result().status());
        assertEquals(found, result.sources().get(1).result());
        verify(first).lookup(any());
        verify(second).lookup(any());
    }
    @Test void stopPolicyRecordsFailureAndResumeDoesNotRestartBudget() throws Exception {
        var plan = policy(2, false);
        when(first.lookup(any())).thenThrow(new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT));
        var saved = new ArrayList<BookMetadataStage.RecordedSource>();
        var failure=assertThrows(BookMetadataStage.SourceFailedException.class, () -> stage.execute(plan, this::input,
                (source, value) -> saved.add(new BookMetadataStage.RecordedSource(source, value)), () -> {}));
        assertEquals(BookMetadataPlugin.Status.ERROR,failure.observations().sources().get(0).result().status());
        assertEquals(1, saved.size()); verify(first, times(2)).lookup(any()); verifyNoInteractions(second);
        clearInvocations(first);
        var scope = scope();
        var resumed=assertThrows(BookMetadataStage.SourceFailedException.class, () -> stage.resume(plan, scope,
                new BookMetadataStage.Checkpoint(scope, saved), this::input, (source, value) -> fail(), () -> {}));
        assertEquals(failure.observations(),resumed.observations());
        verifyNoInteractions(first, second);
    }
    @Test void authenticationDoesNotRetryAndCancellationIsNotAnErrorResult() throws Exception {
        var plan = policy(4, true);
        when(first.lookup(any())).thenThrow(new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.AUTHENTICATION));
        when(second.lookup(any())).thenReturn(missing());
        stage.execute(plan, this::input, (source, value) -> {}, () -> {});
        verify(first, times(1)).lookup(any());
        clearInvocations(first, second);
        doThrow(new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(
                com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INTERRUPTED)).when(first).lookup(any());
        assertThrows(CancellationException.class, () -> stage.execute(plan, this::input, (source, value) -> fail(), () -> {}));
        verify(first, times(1)).lookup(any()); verifyNoInteractions(second);
    }
    @Test void persistenceFailuresAndUnknownPluginFailuresNeverEnterSourceRetryLoop() throws Exception {
        var plan = policy(4, true);
        when(first.lookup(any())).thenReturn(missing());
        assertThrows(IllegalStateException.class, () -> stage.execute(plan, this::input,
                (source, value) -> { throw new IllegalStateException("fixture"); }, () -> {}));
        verify(first, times(1)).lookup(any()); clearInvocations(first);
        when(first.lookup(any())).thenThrow(new IllegalArgumentException("invalid plugin contract"));
        assertThrows(IllegalArgumentException.class, () -> stage.execute(plan, this::input, (source, value) -> fail(), () -> {}));
        verify(first, times(1)).lookup(any()); verifyNoInteractions(second);
    }
    @Test void sourcesAreOrderedAndRecordedBeforeNextLookup() throws Exception {
        var plan = plan(); var events = new ArrayList<String>();
        when(first.lookup(any())).thenAnswer(call -> { events.add("lookup-a"); return missing(); });
        when(second.lookup(any())).thenAnswer(call -> { events.add("lookup-b"); return missing(); });
        var result = stage.execute(plan, this::input, (source, value) -> events.add("save-" + source.sourceId()), () -> {});
        assertEquals(List.of("lookup-a", "save-a", "lookup-b", "save-b"), events);
        assertFalse(result.needsSelection());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, result.sources().get(0).result().status());
    }
    @Test void allVersionsCheckedBeforeAnyLookup() throws Exception {
        var plan = plan();
        when(plugins.captureBookMetadata()).thenReturn(Map.of("a", new Pf4jPluginManager.MetadataCapability("plugin-a", "1", first)));
        assertThrows(IllegalStateException.class, () -> stage.execute(plan, this::input, (s,r) -> {}, () -> {}));
        verifyNoInteractions(first, second);
    }
    @Test void ambiguityQueriesRemainingSourcesBeforeUnifiedDecision() throws Exception {
        var plan = plan(); var recorded = new ArrayList<String>();
        when(first.lookup(any())).thenReturn(new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NEEDS_SELECTION,
                Map.of(), null, false, List.of(), new SourceArbitrationRequest("a", "作品", null, 2, List.of("作品"),
                TitleMatchUtil.MatchReason.MULTIPLE_MATCHES, List.of(
                        new SourceArbitrationRequest.CandidateSummary("a", "a-1", "作品", List.of("作者甲"), null, "初版"),
                        new SourceArbitrationRequest.CandidateSummary("a", "a-2", "作品", List.of("作者乙"), null, "修订版")))));
        when(second.lookup(any())).thenReturn(missing());
        var result = stage.execute(plan, this::input, (s,r) -> recorded.add(s.sourceId()), () -> {});
        assertTrue(result.needsSelection());
        assertEquals(List.of("a", "b"), recorded);
        verify(second, times(1)).lookup(any());
    }
    @Test void foreignSelectionIsRejectedBeforeRecordingOrAdvancing() throws Exception {
        var plan = plan();
        when(first.lookup(any())).thenReturn(new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NEEDS_SELECTION,
                Map.of(), null, false, List.of(), new SourceArbitrationRequest("b", "作品", null, 2, List.of("作品"))));
        assertThrows(IllegalArgumentException.class, () -> stage.execute(plan, this::input,
                (s,r) -> fail("must not persist another source's selection"), () -> {}));
        verifyNoInteractions(second);
    }
    @Test void recordingFailureDoesNotRunNextSource() throws Exception {
        var plan = plan(); when(first.lookup(any())).thenReturn(missing());
        assertThrows(IllegalStateException.class, () -> stage.execute(plan, this::input,
                (s,r) -> { throw new IllegalStateException("fixture persistence failure"); }, () -> {}));
        verifyNoInteractions(second);
    }
    @Test void lateCancellationPreservesObtainedResultBeforeStopping() throws Exception {
        var plan = plan(); var cancelled = new AtomicBoolean(); var recorded = new ArrayList<String>();
        when(first.lookup(any())).thenAnswer(call -> { cancelled.set(true); return missing(); });
        assertThrows(CancellationException.class, () -> stage.execute(plan, this::input,
                (s,r) -> recorded.add(s.sourceId()), () -> { if (cancelled.get()) throw new CancellationException(); }));
        assertEquals(List.of("a"), recorded); verifyNoInteractions(second);
    }

    private BookMetadataStage.RecoveryScope scope() {
        return new BookMetadataStage.RecoveryScope(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), "b".repeat(64));
    }
    @Test void recoveryDoesNotConstructInputsOrLeaseCredentialsForCompletedSource() throws Exception {
        var plan = plan(); var scope = scope();
        var checkpoint = new BookMetadataStage.Checkpoint(scope,
                List.of(new BookMetadataStage.RecordedSource(plan.sources().get(0), missing())));
        when(second.lookup(any())).thenReturn(missing());
        var inputRequests = new ArrayList<String>(); var writes = new ArrayList<String>();
        var result = stage.resume(plan, scope, checkpoint, source -> {
            inputRequests.add(source); return input(source);
        }, (source, value) -> writes.add(source.sourceId()), () -> {});
        assertEquals(List.of("b"), inputRequests);
        assertEquals(List.of("b"), writes);
        assertEquals(2, result.sources().size());
        verifyNoInteractions(first);
    }
    @Test void completedRecoveryPerformsNoRequestsOrWrites() throws Exception {
        var plan = plan(); var scope = scope();
        var checkpoint = new BookMetadataStage.Checkpoint(scope, plan.sources().stream()
                .map(source -> new BookMetadataStage.RecordedSource(source, missing())).toList());
        var result = stage.resume(plan, scope, checkpoint, source -> { fail("no input required"); return null; },
                (source, value) -> fail("no rewrite required"), () -> {});
        assertEquals(2, result.sources().size()); verifyNoInteractions(first, second);
    }
    @Test void foreignFileOrConfigurationCannotReuseResults() {
        var plan = plan(); var scope = scope();
        var checkpoint = new BookMetadataStage.Checkpoint(scope,
                List.of(new BookMetadataStage.RecordedSource(plan.sources().get(0), missing())));
        for (var other : List.of(scope(),
                new BookMetadataStage.RecoveryScope(scope.runId(), scope.taskId(), "c".repeat(64), scope.configurationHash()),
                new BookMetadataStage.RecoveryScope(scope.runId(), scope.taskId(), scope.inputHash(), "c".repeat(64)))) {
            assertThrows(IllegalArgumentException.class, () -> stage.resume(plan, other, checkpoint,
                    this::input, (s,r) -> fail(), () -> {}));
        }
        verifyNoInteractions(first, second);
    }
    @Test void missingPredecessorOrDifferentFrozenVersionCannotBeReplayed() {
        var plan = plan(); var scope = scope();
        for (var source : List.of(plan.sources().get(1), new BookMetadataStage.SourcePlan("a", "plugin-a", "2"))) {
            var checkpoint = new BookMetadataStage.Checkpoint(scope,
                    List.of(new BookMetadataStage.RecordedSource(source, missing())));
            assertThrows(IllegalArgumentException.class, () -> stage.resume(plan, scope, checkpoint,
                    this::input, (s,r) -> fail(), () -> {}));
        }
        verifyNoInteractions(first, second);
    }
    @Test void pendingSelectionIsRestoredWithoutAnotherSearchOnceAllSourcesChecked() throws Exception {
        var plan = plan(); var scope = scope();
        var pending = new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NEEDS_SELECTION,
                Map.of(), null, false, List.of(), new SourceArbitrationRequest("a", "作品", null, 2,
                List.of("作品"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES, List.of(
                        new SourceArbitrationRequest.CandidateSummary("a", "a-1", "作品", List.of("作者甲"), null, "初版"),
                        new SourceArbitrationRequest.CandidateSummary("a", "a-2", "作品", List.of("作者乙"), null, "修订版"))));
        var checkpoint = new BookMetadataStage.Checkpoint(scope, List.of(
                new BookMetadataStage.RecordedSource(plan.sources().get(0), pending),
                new BookMetadataStage.RecordedSource(plan.sources().get(1), missing())));
        assertTrue(stage.resume(plan, scope, checkpoint, source -> { fail(); return null; },
                (s,r) -> fail(), () -> {}).needsSelection());
        verifyNoInteractions(first, second);
    }

    @Test void soleNearTitleSameAuthorWithoutIsbnIsNeitherAutoAdoptedNorPushedToArbitration() {
        // 复现第 25 项：同一作者的两本近名作品（相似度 0.875 >= 0.85 但 < 0.95），无 ISBN 佐证，来源只返回另一部
        assertTrue(TitleMatchUtil.titleSimilarity("长安十二时辰·前传", "长安十二时辰·后传") >= 0.85);
        assertTrue(TitleMatchUtil.titleSimilarity("长安十二时辰·前传", "长安十二时辰·后传") < 0.95);
        var onlyOtherBook = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                new SourceArbitrationRequest("douban", "长安十二时辰·前传", "马伯庸", 1,
                        List.of("长安十二时辰·后传"), TitleMatchUtil.MatchReason.NO_TITLE_MATCH,
                        List.of(new SourceArbitrationRequest.CandidateSummary(
                                "douban", "db-other-1", "长安十二时辰·后传", List.of("马伯庸"),
                                "另一部作品简介", "博集天卷 · 2021"))));
        var evaluated = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("douban", onlyOtherBook, "豆瓣图书")),
                "长安十二时辰·前传", "马伯庸", null);
        assertFalse(evaluated.needsSelection(), "唯一近名不同作品不应推给用户裁决");
        assertTrue(evaluated.conflictCandidates().isEmpty());
        assertNotEquals(BookMetadataPlugin.Status.FOUND, evaluated.sources().get(0).result().status(),
                "唯一近名不同作品不得自动晋升为 FOUND");

        // 正向对照 1：唯一候选精确同名且同作者（即使插件先报 NEEDS_SELECTION）→ 自动晋升采用
        var exactSole = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                new SourceArbitrationRequest("jjwxc", "余生为期GL", "闵然", 1,
                        List.of("余生为期"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                        List.of(new SourceArbitrationRequest.CandidateSummary(
                                "jjwxc", "3676002", "余生为期", List.of("闵然"), "晋江简介", "晋江文学城"))));
        var adoptedGlVariant = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("jjwxc", exactSole, "晋江文学城")),
                "余生为期GL", "闵然", null);
        assertFalse(adoptedGlVariant.needsSelection());
        assertEquals(BookMetadataPlugin.Status.FOUND, adoptedGlVariant.sources().get(0).result().status());

        // 正向对照 2：正式书名本身含 GL 也能正常自动命中
        var literalGl = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                new SourceArbitrationRequest("jjwxc", "我的女友是GL", "某作者", 1,
                        List.of("我的女友是GL"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                        List.of(new SourceArbitrationRequest.CandidateSummary(
                                "jjwxc", "jj-gl-1", "我的女友是GL", List.of("某作者"), "简介", "晋江文学城"))));
        var adoptedLiteralGl = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("jjwxc", literalGl, "晋江文学城")),
                "我的女友是GL", "某作者", null);
        assertFalse(adoptedLiteralGl.needsSelection());
        assertEquals(BookMetadataPlugin.Status.FOUND, adoptedLiteralGl.sources().get(0).result().status());

        // 正向对照 3：多个可信异版确实分不开时才进裁决
        var multiEdition = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false, List.of(),
                new SourceArbitrationRequest("douban", "荆棘之城", "萨拉·沃特斯", 2,
                        List.of("荆棘之城", "荆棘之城"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES,
                        List.of(
                                new SourceArbitrationRequest.CandidateSummary("douban", "db-1", "荆棘之城",
                                        List.of("萨拉·沃特斯"), "初版", "上海人民出版社", "9787208090001", "上海人民出版社", "2010", "zh", 580, null, List.of(), List.of()),
                                new SourceArbitrationRequest.CandidateSummary("douban", "db-2", "荆棘之城",
                                        List.of("萨拉·沃特斯"), "精装版", "译林出版社", "9787544771234", "译林出版社", "2018", "zh", 640, null, List.of(), List.of()))));
        var arbitrated = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("douban", multiEdition, "豆瓣图书")),
                "荆棘之城", "萨拉·沃特斯", null);
        assertTrue(arbitrated.needsSelection());
        assertEquals(2, arbitrated.conflictCandidates().size());
    }

    @Test void pluginDirectFoundNearTitleIsDemotedToNotFoundWhileExplicitIdAndIsbnRemainValid() {
        // 插件直接返回 FOUND 但为同作者近名另一部作品（无 ISBN、非关联 ID 查源）→ 降级为 NOT_FOUND，不采用也不裁决
        var wrongFound = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND,
                Map.of(
                        "title", FieldValue.of("长安十二时辰·后传", Confidence.HIGH),
                        "author", FieldValue.of("马伯庸", Confidence.HIGH),
                        "summary", FieldValue.of("后传简介不应落库", Confidence.HIGH),
                        "externalIds", FieldValue.of(List.of(Map.of("source", "changpei", "identifier", "cp-sequel-999")), Confidence.HIGH)),
                null, true, List.of(), null);
        var evaluated = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("changpei", wrongFound, "长佩文学")),
                "长安十二时辰·前传", "马伯庸", null);
        assertFalse(evaluated.needsSelection());
        assertTrue(evaluated.conflictCandidates().isEmpty());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, evaluated.sources().get(0).result().status());
        assertTrue(evaluated.sources().get(0).result().fields().isEmpty());

        // 明确关联 ID 查源（explicitIdSources）仍保留 FOUND
        var byExplicitId = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("changpei", wrongFound, "长佩文学")),
                "长安十二时辰·前传", "马伯庸", null, java.util.Set.of("changpei"));
        assertFalse(byExplicitId.needsSelection());
        assertEquals(BookMetadataPlugin.Status.FOUND, byExplicitId.sources().get(0).result().status());

        // 明确一致 ISBN 佐证仍保留 FOUND
        var withIsbn = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND,
                Map.of(
                        "title", FieldValue.of("长安十二时辰·精装典藏", Confidence.HIGH),
                        "author", FieldValue.of("马伯庸", Confidence.HIGH),
                        "isbn", FieldValue.of("9787540487645", Confidence.HIGH),
                        "externalIds", FieldValue.of(List.of(Map.of("source", "douban", "identifier", "db-isbn-1")), Confidence.HIGH)),
                null, true, List.of(), null);
        var byIsbn = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("douban", withIsbn, "豆瓣图书")),
                "长安十二时辰", "马伯庸", "978-7-5404-8764-5");
        assertFalse(byIsbn.needsSelection());
        assertEquals(BookMetadataPlugin.Status.FOUND, byIsbn.sources().get(0).result().status());
    }

    @Test void resumeReusesFrozenEvidenceForFullPartialExplicitIdAndIsbnCheckpoints() throws Exception {
        var plan = plan();
        var scope = scope();
        var wrongSequel = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND,
                Map.of(
                        "title", FieldValue.of("长安十二时辰·后传", Confidence.HIGH),
                        "author", FieldValue.of("马伯庸", Confidence.HIGH),
                        "summary", FieldValue.of("后传简介", Confidence.HIGH),
                        "externalIds", FieldValue.of(List.of(Map.of("source", "a", "identifier", "a-sequel")), Confidence.HIGH)),
                null, true, List.of(), null);
        var rightPrequel = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND,
                Map.of(
                        "title", FieldValue.of("长安十二时辰·前传", Confidence.HIGH),
                        "author", FieldValue.of("马伯庸", Confidence.HIGH),
                        "summary", FieldValue.of("前传简介", Confidence.HIGH),
                        "externalIds", FieldValue.of(List.of(Map.of("source", "b", "identifier", "b-prequel")), Confidence.HIGH)),
                null, true, List.of(), null);
        var evidence = new BookMetadataStage.QueryEvidence("长安十二时辰·前传", "马伯庸", null, java.util.Set.of());

        // 1. 来源已全部查完再续跑：后传检查点仍判 NOT_FOUND，不采用也不推裁决，且 0 次重复查源
        var allRecorded = new BookMetadataStage.Checkpoint(scope, List.of(
                new BookMetadataStage.RecordedSource(plan.sources().get(0), wrongSequel),
                new BookMetadataStage.RecordedSource(plan.sources().get(1), missing())));
        var resumedAll = stage.resume(plan, scope, allRecorded, evidence,
                source -> { fail("已完成全部来源不应再读取输入"); return null; },
                (s, r) -> fail("不应重写检查点"), () -> {});
        assertFalse(resumedAll.needsSelection());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, resumedAll.sources().get(0).result().status());
        assertTrue(resumedAll.sources().get(0).result().fields().isEmpty());
        verifyNoInteractions(first, second);

        // 2. 只查完部分来源再续跑：不重查来源 a，只查剩余来源 b；旧后传被降级为 NOT_FOUND，仅采用前传
        when(second.lookup(any())).thenReturn(rightPrequel);
        var partialRecorded = new BookMetadataStage.Checkpoint(scope, List.of(
                new BookMetadataStage.RecordedSource(plan.sources().get(0), wrongSequel)));
        var recordedNow = new java.util.ArrayList<String>();
        var resumedPartial = stage.resume(plan, scope, partialRecorded, evidence,
                source -> new BookMetadataPlugin.Input("长安十二时辰·前传", "马伯庸", null, null,
                        com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(), () -> null, () -> {}),
                (s, r) -> recordedNow.add(s.sourceId()), () -> {});
        assertFalse(resumedPartial.needsSelection());
        assertEquals(BookMetadataPlugin.Status.NOT_FOUND, resumedPartial.sources().get(0).result().status());
        assertEquals(BookMetadataPlugin.Status.FOUND, resumedPartial.sources().get(1).result().status());
        assertEquals("长安十二时辰·前传", resumedPartial.sources().get(1).result().fields().get("title").value());
        assertEquals(List.of("b"), recordedNow);
        verifyNoInteractions(first);
        verify(second, times(1)).lookup(any());

        // 3. 明确指定来源 ID 续跑：即使题名不同，仍保留 FOUND 且 0 次重复查源
        clearInvocations(second);
        var explicitEvidence = new BookMetadataStage.QueryEvidence("长安十二时辰·前传", "马伯庸", null, java.util.Set.of("a"));
        var resumedExplicit = stage.resume(plan, scope, allRecorded, explicitEvidence,
                source -> { fail("不应重查"); return null; }, (s, r) -> fail(), () -> {});
        assertFalse(resumedExplicit.needsSelection());
        assertEquals(BookMetadataPlugin.Status.FOUND, resumedExplicit.sources().get(0).result().status());
        verifyNoInteractions(first, second);
    }

    @Test void singleVolumeCandidateIsPreservedForManualArbitrationNeverAutoAdoptedAndRejectsEditionNotesOrMissingAuthor() {
        var singleVolumeResult = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false,
                List.of("仅找到同作品单卷条目，请人工确认是否采用"),
                new SourceArbitrationRequest("bookwalker", "粉红理论", "Chaoplanoy", 1,
                        List.of("粉紅理論（上）"), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,
                        List.of(new SourceArbitrationRequest.CandidateSummary(
                                "bookwalker", "148360", "粉紅理論（上）", List.of("Chaoplanoy"), null, "单卷条目"))));
        var evaluated = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("bookwalker", singleVolumeResult, "BOOK☆WALKER 台灣漫讀")),
                "粉红理论", "Chaoplanoy", null);
        assertTrue(evaluated.needsSelection(), "唯一单卷候选不能自动晋升采用，必须留给人工裁决");
        assertEquals(1, evaluated.conflictCandidates().size());
        var preserved = evaluated.conflictCandidates().get(0);
        assertEquals("粉紅理論（上）", preserved.title());
        assertEquals(List.of("Chaoplanoy"), preserved.authors());
        assertEquals("148360", preserved.externalId());
        assertEquals("单卷条目", preserved.edition());
        assertNotNull(evaluated.arbitrationReason());
        assertTrue(evaluated.arbitrationReason().contains("单卷"));
        assertEquals(BookMetadataPlugin.Status.NEEDS_SELECTION, evaluated.sources().get(0).result().status());

        // 未知作者或错作者：不保留为单卷候选
        var unknownAuthorResult = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false,
                List.of("仅找到同作品单卷条目，请人工确认是否采用"),
                new SourceArbitrationRequest("bookwalker", "粉红理论", null, 1,
                        List.of("粉紅理論（上）"), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,
                        List.of(new SourceArbitrationRequest.CandidateSummary(
                                "bookwalker", "148360", "粉紅理論（上）", List.of("Chaoplanoy"), null, "单卷条目"))));
        var unknownAuthor = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("bookwalker", unknownAuthorResult, "BOOK☆WALKER 台灣漫讀")),
                "粉红理论", null, null);
        assertFalse(unknownAuthor.needsSelection());
        assertTrue(unknownAuthor.conflictCandidates().isEmpty());

        var wrongAuthor = BookMetadataStage.evaluateUnified(
                List.of(new BookMetadataStage.SourceResult("bookwalker", singleVolumeResult, "BOOK☆WALKER 台灣漫讀")),
                "粉红理论", "其他作者", null);
        assertFalse(wrongAuthor.needsSelection());
        assertTrue(wrongAuthor.conflictCandidates().isEmpty());

        // 普通版本说明（電子書中譯版 / 20周年紀念版）不当作单卷候选
        for (String editionNoteTitle : List.of("粉紅理論（電子書中譯版）", "粉紅理論（20周年紀念版）")) {
            var editionNoteResult = new BookMetadataPlugin.Result(
                    BookMetadataPlugin.Status.NEEDS_SELECTION, Map.of(), null, false,
                    List.of("仅找到同作品单卷条目，请人工确认是否采用"),
                    new SourceArbitrationRequest("bookwalker", "粉红理论", "Chaoplanoy", 1,
                            List.of(editionNoteTitle), TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED,
                            List.of(new SourceArbitrationRequest.CandidateSummary(
                                    "bookwalker", "148360", editionNoteTitle, List.of("Chaoplanoy"), null, "单卷条目"))));
            var evaluatedEdition = BookMetadataStage.evaluateUnified(
                    List.of(new BookMetadataStage.SourceResult("bookwalker", editionNoteResult, "BOOK☆WALKER 台灣漫讀")),
                    "粉红理论", "Chaoplanoy", null);
            assertFalse(evaluatedEdition.needsSelection(), editionNoteTitle);
            assertTrue(evaluatedEdition.conflictCandidates().isEmpty(), editionNoteTitle);
        }
    }
}
