package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.Function;

/** Ordered source lookups for the fixed workflow, with no graph or node context. */
@Service
public final class BookMetadataStage {
    private static final Set<String> SOURCE_FAILURE_MESSAGES = Arrays.stream(MetadataSourceException.Reason.values())
            .map(reason -> new MetadataSourceException(reason).getMessage())
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final Pf4jPluginManager plugins;
    private final AuthorProfileEnrichment authorProfiles;
    public BookMetadataStage(Pf4jPluginManager plugins) { this(plugins,null); }
    @org.springframework.beans.factory.annotation.Autowired
    public BookMetadataStage(Pf4jPluginManager plugins,AuthorProfileEnrichment authorProfiles) { this.plugins = plugins; this.authorProfiles=authorProfiles; }

    public record SourcePlan(String sourceId, String pluginId, String version, int maxAttempts, boolean continueOnFailure, String displayName) {
        public SourcePlan(String sourceId, String pluginId, String version, int maxAttempts, boolean continueOnFailure) {
            this(sourceId,pluginId,version,maxAttempts,continueOnFailure,sourceId);
        }
        public SourcePlan(String sourceId, String pluginId, String version) {
            this(sourceId, pluginId, version, 1, false);
        }
        public SourcePlan {
            Objects.requireNonNull(sourceId); Objects.requireNonNull(pluginId); Objects.requireNonNull(version);
            displayName = displayName == null || displayName.isBlank() ? sourceId : displayName;
            if (maxAttempts < 1 || maxAttempts > 11) throw new IllegalArgumentException("来源查询次数须在1～11之间");
        }
    }
    public static final class SourceFailedException extends IllegalStateException {
        private final String sourceId;
        private final Result observations;
        public SourceFailedException(String sourceId, Result observations) {
            super("资料来源查询失败，本次运行按配置停止");
            this.sourceId = sourceId; this.observations = Objects.requireNonNull(observations);
        }
        public String sourceId() { return sourceId; }
        /** Internal typed results; the public receipt writer exposes only safe status/field names. */
        public Result observations() { return observations; }
    }
    public record Plan(List<SourcePlan> sources) {
        public Plan {
            sources = List.copyOf(sources);
            if (sources.stream().map(SourcePlan::sourceId).distinct().count() != sources.size())
                throw new IllegalArgumentException("资料来源不能重复");
        }
    }
    public record SourceResult(String sourceId, BookMetadataPlugin.Result result, String displayName) {
        public SourceResult(String sourceId, BookMetadataPlugin.Result result) { this(sourceId,result,sourceId); }
        /** A match can still have failed detail requests. Never expose provider diagnostics publicly. */
        public boolean partialFailure() {
            return result.status()==BookMetadataPlugin.Status.FOUND && (!result.complete() || !result.warnings().isEmpty());
        }
        public boolean warning() { return result.status()==BookMetadataPlugin.Status.ERROR || partialFailure(); }

        String publicFailureSummary() {
            if (result.status() != BookMetadataPlugin.Status.ERROR || result.warnings().isEmpty()) return null;
            String summary = result.warnings().get(0);
            return SOURCE_ATTEMPTS_EXHAUSTED.equals(summary) || SOURCE_FAILURE_MESSAGES.contains(summary) ? summary : null;
        }
    }
    /** Identity of one frozen lookup operation, retained across its retry attempts. */
    public record RecoveryScope(UUID runId, UUID taskId, String inputHash, String configurationHash) {
        public RecoveryScope {
            Objects.requireNonNull(runId); Objects.requireNonNull(taskId);
            if (inputHash == null || !inputHash.matches("[0-9a-f]{64}")
                    || configurationHash == null || !configurationHash.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("恢复需要完整文件与冻结配置身份");
        }
    }
    public record RecordedSource(SourcePlan source, BookMetadataPlugin.Result result) {
        public RecordedSource {
            Objects.requireNonNull(source); Objects.requireNonNull(result);
            if (result.selection() != null && !source.sourceId().equals(result.selection().sourceId()))
                throw new IllegalArgumentException("待选资料与查询来源不一致");
        }
    }
    /** Internal recovery payload, never an API response or a log value (may contain source URLs). */
    public record Checkpoint(RecoveryScope scope, List<RecordedSource> sources) {
        public Checkpoint { Objects.requireNonNull(scope); sources = List.copyOf(sources); }
        @Override public String toString() { return "MetadataCheckpoint[sources=" + sources.size() + "]"; }
    }
    public record Result(List<SourceResult> sources, boolean needsSelection,
                         List<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary> conflictCandidates,
                         String arbitrationReason) {
        public Result(List<SourceResult> sources, boolean needsSelection) {
            this(sources, needsSelection, List.of(), null);
        }
        public Result(List<SourceResult> sources, boolean needsSelection,
                      List<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary> conflictCandidates) {
            this(sources, needsSelection, conflictCandidates, null);
        }
        public Result {
            sources = List.copyOf(sources);
            conflictCandidates = conflictCandidates == null ? List.of() : List.copyOf(conflictCandidates);
        }
    }
    @FunctionalInterface public interface ResultRecorder {
        /** Caller durably records a source result before the next source may run. */
        void record(SourcePlan source, BookMetadataPlugin.Result result) throws Exception;
    }
    @FunctionalInterface public interface AttemptGate {
        /** Reserve before external I/O; false means this frozen source budget is exhausted. */
        boolean reserve(SourcePlan source);
    }
    private static AttemptGate localBudget() {
        var attempts = new HashMap<SourcePlan,Integer>();
        return source -> attempts.merge(source, 1, Integer::sum) <= source.maxAttempts();
    }

    public Plan plan(List<String> orderedSources) {
        var available = plugins.captureBookMetadata();
        return new Plan(orderedSources.stream().map(source -> {
            var capability = available.get(source);
            if (capability == null) throw new IllegalArgumentException("资料来源不可用: " + source);
            return new SourcePlan(source, capability.pluginId(), capability.version());
        }).toList());
    }

    /** Immutable query evidence frozen in the lookup plan, reused identically across initial run and resume. */
    public record QueryEvidence(String title, String author, String isbn, Set<String> explicitIdSources) {
        public static final QueryEvidence EMPTY = new QueryEvidence(null, null, null, Set.of());
        public QueryEvidence {
            explicitIdSources = explicitIdSources == null ? Set.of() : Set.copyOf(explicitIdSources);
        }
        public static QueryEvidence fromLookup(BookMetadataLookupPlan lookup) {
            if (lookup == null || lookup.queries().isEmpty()) return EMPTY;
            String title = null;
            String author = null;
            String isbn = null;
            var explicitIds = new LinkedHashSet<String>();
            for (var q : lookup.queries()) {
                if (title == null && q.title() != null && !q.title().isBlank()) title = q.title();
                if (author == null && q.author() != null && !q.author().isBlank()) author = q.author();
                if (isbn == null && q.isbn() != null && !q.isbn().isBlank()) isbn = q.isbn();
                if (q.externalId() != null && !q.externalId().isBlank()) explicitIds.add(q.source().sourceId());
            }
            return new QueryEvidence(title, author, isbn, explicitIds);
        }
    }

    /** Caller binds inputs/credentials to frozen configuration; errors and cancellation propagate. */
    public Result execute(Plan plan, Function<String, BookMetadataPlugin.Input> inputs,
                          ResultRecorder recorder, Runnable cancellationCheckpoint) throws Exception {
        return executeRemaining(plan, List.of(), QueryEvidence.EMPTY, inputs, recorder, localBudget(), cancellationCheckpoint);
    }

    /** Caller loads an authenticated durable checkpoint; foreign or non-prefix results are rejected before I/O. */
    public Result resume(Plan plan, RecoveryScope expected, Checkpoint checkpoint,
                         Function<String, BookMetadataPlugin.Input> inputs, ResultRecorder recorder,
                         Runnable cancellationCheckpoint) throws Exception {
        return resume(plan, expected, checkpoint, QueryEvidence.EMPTY, inputs, recorder, localBudget(), cancellationCheckpoint);
    }
    public Result resume(Plan plan, RecoveryScope expected, Checkpoint checkpoint, QueryEvidence evidence,
                         Function<String, BookMetadataPlugin.Input> inputs, ResultRecorder recorder,
                         Runnable cancellationCheckpoint) throws Exception {
        return resume(plan, expected, checkpoint, evidence, inputs, recorder, localBudget(), cancellationCheckpoint);
    }
    public Result resume(Plan plan, RecoveryScope expected, Checkpoint checkpoint,
                         Function<String, BookMetadataPlugin.Input> inputs, ResultRecorder recorder,
                         AttemptGate attempts, Runnable cancellationCheckpoint) throws Exception {
        return resume(plan, expected, checkpoint, QueryEvidence.EMPTY, inputs, recorder, attempts, cancellationCheckpoint);
    }
    public Result resume(Plan plan, RecoveryScope expected, Checkpoint checkpoint, QueryEvidence evidence,
                         Function<String, BookMetadataPlugin.Input> inputs, ResultRecorder recorder,
                         AttemptGate attempts, Runnable cancellationCheckpoint) throws Exception {
        Objects.requireNonNull(plan); Objects.requireNonNull(expected); Objects.requireNonNull(checkpoint);
        if (!expected.equals(checkpoint.scope()) || checkpoint.sources().size() > plan.sources().size())
            throw new IllegalArgumentException("资料恢复记录不属于本次文件与配置");
        for (int index = 0; index < checkpoint.sources().size(); index++) {
            var saved = checkpoint.sources().get(index);
            if (!plan.sources().get(index).equals(saved.source())
                    || index + 1 < checkpoint.sources().size()
                    && (saved.result().status() == BookMetadataPlugin.Status.ERROR && !saved.source().continueOnFailure()))
                throw new IllegalArgumentException("资料恢复记录顺序或插件身份不一致");
        }
        return executeRemaining(plan, checkpoint.sources(), evidence == null ? QueryEvidence.EMPTY : evidence,
                inputs, recorder, attempts, cancellationCheckpoint);
    }

    private Result executeRemaining(Plan plan, List<RecordedSource> recorded, QueryEvidence evidence,
                                    Function<String, BookMetadataPlugin.Input> inputs,
                                    ResultRecorder recorder, AttemptGate attempts, Runnable cancellationCheckpoint) throws Exception {
        Objects.requireNonNull(plan); Objects.requireNonNull(inputs); Objects.requireNonNull(recorder);
        Objects.requireNonNull(cancellationCheckpoint);
        cancellationCheckpoint.run();
        var available = plugins.captureBookMetadata();
        // Validate the entire frozen list before any source performs network work.
        for (var source : plan.sources()) {
            var capability = available.get(source.sourceId());
            if (capability == null || !source.pluginId().equals(capability.pluginId())
                    || !source.version().equals(capability.version()))
                throw new IllegalStateException("本次运行所需资料插件版本已变化，请恢复原版本后继续");
        }
        var results = new ArrayList<SourceResult>();
        for (var saved : recorded) {
            results.add(new SourceResult(saved.source().sourceId(), saved.result(),saved.source().displayName()));
            if (saved.result().status() == BookMetadataPlugin.Status.ERROR && !saved.source().continueOnFailure())
                throw new SourceFailedException(saved.source().sourceId(),new Result(results,false));
        }
        // 第一阶段：查完本次启用的全部来源后再统一判断；首次运行与续跑均从同一份冻结查询证据起步。
        String queryTitle = evidence != null && evidence.title() != null && !evidence.title().isBlank() ? evidence.title() : null;
        String queryAuthor = evidence != null && evidence.author() != null && !evidence.author().isBlank() ? evidence.author() : null;
        String queryIsbn = evidence != null && evidence.isbn() != null && !evidence.isbn().isBlank() ? evidence.isbn() : null;
        var explicitIdSources = new LinkedHashSet<String>(evidence == null ? Set.of() : evidence.explicitIdSources());
        for (var source : plan.sources().subList(recorded.size(), plan.sources().size())) {
            cancellationCheckpoint.run();
            var input = Objects.requireNonNull(inputs.apply(source.sourceId()));
            if (queryTitle == null && input.title() != null && !input.title().isBlank()) queryTitle = input.title();
            if (queryAuthor == null && input.author() != null && !input.author().isBlank()) queryAuthor = input.author();
            if (queryIsbn == null && input.isbn() != null && !input.isbn().isBlank()) queryIsbn = input.isbn();
            if (input.externalId() != null && !input.externalId().isBlank()) explicitIdSources.add(source.sourceId());
            var result = lookup(source, available.get(source.sourceId()).plugin(), input, attempts, cancellationCheckpoint);
            new RecordedSource(source, result); // Validate source ownership before persistence or adoption.
            // Save an already obtained result before honoring a late cancellation, so recovery
            // can reuse it rather than unnecessarily repeating the source request.
            recorder.record(source, result);
            results.add(new SourceResult(source.sourceId(), result,source.displayName()));
            cancellationCheckpoint.run();
            if (result.status() == BookMetadataPlugin.Status.ERROR && !source.continueOnFailure())
                throw new SourceFailedException(source.sourceId(),new Result(results,false));
        }
        if (queryTitle == null || queryAuthor == null) {
            for (var item : results) {
                var sel = item.result().selection();
                if (sel != null) {
                    if (queryTitle == null && sel.safeQueryTitle() != null && !sel.safeQueryTitle().isBlank())
                        queryTitle = sel.safeQueryTitle();
                    if (queryAuthor == null && sel.safeQueryAuthor() != null && !sel.safeQueryAuthor().isBlank())
                        queryAuthor = sel.safeQueryAuthor();
                }
            }
        }
        return evaluateUnified(results, queryTitle, queryAuthor, queryIsbn, explicitIdSources);
    }

    static Result evaluateUnified(List<SourceResult> results) {
        String queryTitle = null;
        String queryAuthor = null;
        for (var item : results) {
            var sel = item.result().selection();
            if (sel != null) {
                if (queryTitle == null && sel.safeQueryTitle() != null && !sel.safeQueryTitle().isBlank())
                    queryTitle = sel.safeQueryTitle();
                if (queryAuthor == null && sel.safeQueryAuthor() != null && !sel.safeQueryAuthor().isBlank())
                    queryAuthor = sel.safeQueryAuthor();
            }
        }
        return evaluateUnified(results, queryTitle, queryAuthor, null);
    }

    /**
     * 查完全部启用来源后的统一匹配与裁决判定（逐条核对候选，不靠候选数量推定歧义）：
     * - 逐条核对已知题名、作者、来源条目 ID 与版本证据（ISBN/出版社/版本标注），排除近似书名、错作者与仅题名摘要；
     * - 多站可信记录若能确认是同一作品同一版本，自动归并采用并保留全部来源；
     * - 仅当存在多个可信且无法区分的作品或版本（或仅待选来源存在可信候选而无自动命中）时才进入裁决，
     *   且 conflictCandidates 只保留真正有冲突的可信完整候选。
     */
    static Result evaluateUnified(List<SourceResult> results, String queryTitle, String queryAuthor, String queryIsbn) {
        return evaluateUnified(results, queryTitle, queryAuthor, queryIsbn, Set.of());
    }

    static Result evaluateUnified(List<SourceResult> results, String queryTitle, String queryAuthor, String queryIsbn,
                                  Set<String> explicitIdSources) {
        var explicitIds = explicitIdSources == null ? Set.<String>of() : explicitIdSources;
        var effectiveResults = new ArrayList<SourceResult>(results.size());
        var foundCandidates = new ArrayList<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary>();
        var selectionCandidates = new ArrayList<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary>();
        for (var item : results) {
            if (item.result().status() == BookMetadataPlugin.Status.FOUND) {
                var cand = candidateFromFound(item);
                if (isCredibleMatch(cand, false, queryTitle, queryAuthor, queryIsbn, explicitIds.contains(item.sourceId()))) {
                    foundCandidates.add(cand);
                    effectiveResults.add(item);
                } else {
                    // 插件直接返回 FOUND 但与已知题名/作者/ISBN 证据不符（如近名不同作品）时，降级为 NOT_FOUND，
                    // 确保不采用、不落库其来源 ID 或资料，也不凭唯一返回推给用户裁决。
                    var demoted = new BookMetadataPlugin.Result(
                            BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false,
                            List.of("来源返回近名或作者不符条目，已排除"), null);
                    effectiveResults.add(new SourceResult(item.sourceId(), demoted, item.displayName()));
                }
            } else if (item.result().status() == BookMetadataPlugin.Status.NEEDS_SELECTION) {
                selectionCandidates.addAll(credibleSelectionCandidates(
                        item.result().selection(), item.result().warnings(), queryTitle, queryAuthor, queryIsbn));
                effectiveResults.add(item);
            } else {
                effectiveResults.add(item);
            }
        }

        // 若已有精确/核心同名候选（>=0.95），淘汰仅靠编辑距离擦边命中的近似待选条目
        var combined = new ArrayList<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary>(foundCandidates);
        combined.addAll(selectionCandidates);
        if (queryTitle != null && !queryTitle.isBlank()) {
            boolean hasCoreMatch = combined.stream()
                    .anyMatch(c -> com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(queryTitle, c.title()) >= com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.CORE_TITLE_SIMILARITY);
            if (hasCoreMatch) {
                selectionCandidates.removeIf(c ->
                        com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(queryTitle, c.title()) < com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.CORE_TITLE_SIMILARITY);
            }
        }

        // 按 (source, externalId) 去重，保持来源顺序
        var allCredible = new ArrayList<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary>();
        var seen = new LinkedHashSet<String>();
        for (var c : foundCandidates) {
            String key = c.source() + "::" + (c.externalId() == null ? "" : c.externalId());
            if (seen.add(key)) allCredible.add(c);
        }
        for (var c : selectionCandidates) {
            String key = c.source() + "::" + c.externalId();
            if (seen.add(key)) allCredible.add(c);
        }

        if (allCredible.isEmpty()) {
            return new Result(effectiveResults, false, List.of(), null);
        }
        if (allCredible.size() == 1) {
            if (!foundCandidates.isEmpty()) {
                return new Result(effectiveResults, false, List.of(), null);
            }
            // 唯一可信候选来自 NEEDS_SELECTION：核对证据是否充分；证据充分则自动晋升采用，证据不足则说明具体缺什么
            var sole = allCredible.get(0);
            var sourceEntry = effectiveResults.stream()
                    .filter(r -> r.sourceId().equals(sole.source()))
                    .findFirst().orElse(null);
            String missingReason = missingEvidenceReason(sole, sourceEntry, queryTitle, queryAuthor, queryIsbn);
            if (missingReason == null) {
                var promoted = promoteSoleCandidate(effectiveResults, sole);
                return new Result(promoted, false, List.of(), null);
            }
            return new Result(effectiveResults, true, allCredible, missingReason);
        }

        String conflictReason = detectConflictReason(allCredible);
        if (conflictReason == null && !foundCandidates.isEmpty()) {
            return new Result(effectiveResults, false, List.of(), null);
        }
        if (conflictReason == null) {
            // 多个来源的 NEEDS_SELECTION 指向同一作品同一版本，按优先来源自动晋升采用
            var sole = allCredible.get(0);
            var sourceEntry = effectiveResults.stream().filter(r -> r.sourceId().equals(sole.source())).findFirst().orElse(null);
            String missingReason = missingEvidenceReason(sole, sourceEntry, queryTitle, queryAuthor, queryIsbn);
            if (missingReason == null) {
                return new Result(promoteSoleCandidate(effectiveResults, sole), false, List.of(), null);
            }
            return new Result(effectiveResults, true, allCredible, missingReason);
        }
        return new Result(effectiveResults, true, allCredible, conflictReason);
    }

    /** 唯一候选的证据充分性检查：返回 null 表示证据充分可自动采用，否则说明具体缺少什么证据。 */
    private static String missingEvidenceReason(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary cand,
            SourceResult sourceEntry, String queryTitle, String queryAuthor, String queryIsbn) {
        if (!cand.isAdoptable()) return "缺少来源条目 ID 或作品题名";
        String expectedTitle = queryTitle != null && !queryTitle.isBlank() ? queryTitle
                : (sourceEntry != null && sourceEntry.result().selection() != null ? sourceEntry.result().selection().safeQueryTitle() : null);
        String expectedAuthor = queryAuthor != null && !queryAuthor.isBlank() ? queryAuthor
                : (sourceEntry != null && sourceEntry.result().selection() != null ? sourceEntry.result().selection().safeQueryAuthor() : null);
        if (isSingleVolumeFallbackCandidate(cand, expectedTitle, expectedAuthor, queryIsbn)) {
            return "候选为单卷条目，不能自动代表整部作品，请人工确认是否采用";
        }
        String expectedIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(queryIsbn);
        if (expectedIsbn != null) {
            String candIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(cand.isbn());
            if (candIsbn == null) return "缺少可核对的 ISBN 版本证据（期望 " + expectedIsbn + "）";
            if (!expectedIsbn.equals(candIsbn)) return "候选 ISBN 与文件不一致（期望 " + expectedIsbn + "）";
        }
        String normAuthor = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.normalizeAuthor(queryAuthor);
        if (normAuthor.isEmpty()) {
            boolean hasMoreWarning = sourceEntry != null && sourceEntry.result().warnings().stream()
                    .anyMatch(w -> w != null && (w.contains("还有更多结果") || w.contains("还有下一页")));
            if (hasMoreWarning) return "来源分页未完且缺少作者线索，无法确认唯一作品";
            if (queryTitle != null && !queryTitle.isBlank()
                    && com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(queryTitle, cand.title()) < 0.95) {
                return "缺少作者线索且候选书名仅为近似匹配";
            }
            if (cand.authors().isEmpty()) {
                return "缺少可核对的作者信息";
            }
        }
        return null;
    }

    private static List<SourceResult> promoteSoleCandidate(
            List<SourceResult> results,
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary sole) {
        var fields = new LinkedHashMap<String, com.unifiedmedia.cms.pipeline.core.FieldValue>();
        fields.put("title", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.title(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (!sole.authors().isEmpty()) {
            fields.put("author", com.unifiedmedia.cms.pipeline.core.FieldValue.of(String.join("、", sole.authors()), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
            fields.put("creators", com.unifiedmedia.cms.pipeline.core.FieldValue.of(
                    sole.authors().stream().map(a -> Map.of("name", a, "role", "AUTHOR")).toList(),
                    com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        }
        if (sole.summary() != null && !sole.summary().isBlank())
            fields.put("summary", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.summary(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.isbn() != null && !sole.isbn().isBlank())
            fields.put("isbn", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.isbn(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.publisher() != null && !sole.publisher().isBlank())
            fields.put("publisher", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.publisher(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.publishedDate() != null && !sole.publishedDate().isBlank())
            fields.put("publishedDate", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.publishedDate(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.language() != null && !sole.language().isBlank())
            fields.put("language", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.language(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.pages() != null)
            fields.put("pages", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.pages(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (sole.completionStatus() != null && !sole.completionStatus().isBlank())
            fields.put("completionStatus", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.completionStatus(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (!sole.categories().isEmpty())
            fields.put("categories", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.categories(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        if (!sole.tags().isEmpty())
            fields.put("tags", com.unifiedmedia.cms.pipeline.core.FieldValue.of(sole.tags(), com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        fields.put("externalIds", com.unifiedmedia.cms.pipeline.core.FieldValue.of(
                List.of(Map.of("source", sole.source(), "identifier", sole.externalId())),
                com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
        var promotedResult = new BookMetadataPlugin.Result(
                BookMetadataPlugin.Status.FOUND, Map.copyOf(fields), null, true, List.of(), null);
        var out = new ArrayList<SourceResult>(results.size());
        for (var r : results) {
            if (r.sourceId().equals(sole.source()) && r.result().status() == BookMetadataPlugin.Status.NEEDS_SELECTION) {
                out.add(new SourceResult(r.sourceId(), promotedResult, r.displayName()));
            } else {
                out.add(r);
            }
        }
        return List.copyOf(out);
    }

    private static String detectConflictReason(
            List<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary> allCredible) {
        for (int i = 0; i < allCredible.size(); i++) {
            for (int j = i + 1; j < allCredible.size(); j++) {
                var a = allCredible.get(i);
                var b = allCredible.get(j);
                if (!isConfirmedSameEdition(a, b)) {
                    var authorsA = a.authors().stream().map(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil::normalizeAuthor)
                            .filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());
                    var authorsB = b.authors().stream().map(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil::normalizeAuthor)
                            .filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());
                    if (!authorsA.isEmpty() && !authorsB.isEmpty() && Collections.disjoint(authorsA, authorsB)) {
                        return "存在多个不同作者的同名作品，需人工确认";
                    }
                    String isbnA = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(a.isbn());
                    String isbnB = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(b.isbn());
                    if (isbnA != null && isbnB != null && !isbnA.equals(isbnB)) {
                        return "存在多个不同 ISBN 出版版本，需人工确认目标版本";
                    }
                    String pubA = normalizeEditionToken(a.publisher());
                    String pubB = normalizeEditionToken(b.publisher());
                    if (!pubA.isEmpty() && !pubB.isEmpty() && !pubA.equals(pubB)) {
                        return "存在多个不同出版社版本，需人工确认目标版本";
                    }
                    return "存在多个版本证据不足以自动区分的可信候选，需人工确认";
                }
            }
        }
        return null;
    }

    /** FOUND 与 NEEDS_SELECTION 共用的单条候选可信度核对（与 TitleMatchUtil.CORE_TITLE_SIMILARITY 保持一致）。 */
    static boolean isCredibleMatch(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary cand,
            boolean requireAdoptableId, String expectedTitle, String expectedAuthor,
            String expectedIsbnRaw, boolean explicitIdProvided) {
        if (cand == null) return false;
        if (requireAdoptableId ? !cand.isAdoptable() : (cand.title() == null || cand.title().isBlank())) return false;
        if (explicitIdProvided) return true;
        String expectedIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(expectedIsbnRaw);
        String candIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(cand.isbn());
        boolean isbnCorroborated = expectedIsbn != null && candIsbn != null && expectedIsbn.equals(candIsbn);
        if (expectedIsbn != null && candIsbn != null && !expectedIsbn.equals(candIsbn)) return false;
        if (expectedTitle != null && !expectedTitle.isBlank() && !isbnCorroborated) {
            String expectedVolume = extractVolumeSuffix(expectedTitle);
            if (!expectedVolume.equals(extractVolumeSuffix(cand.title()))) return false;
            double sim = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(expectedTitle, cand.title());
            if (sim < com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.CORE_TITLE_SIMILARITY) return false;
        }
        String normAuthor = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.normalizeAuthor(expectedAuthor);
        if (!normAuthor.isEmpty() && !isbnCorroborated) {
            boolean authorMatched = cand.authors().stream()
                    .map(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil::normalizeAuthor)
                    .anyMatch(normAuthor::equals);
            if (!authorMatched) return false;
        }
        return true;
    }

    static List<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary> credibleSelectionCandidates(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest selection,
            String queryTitle, String queryAuthor, String queryIsbn) {
        return credibleSelectionCandidates(selection, List.of(), queryTitle, queryAuthor, queryIsbn);
    }

    static List<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary> credibleSelectionCandidates(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest selection,
            List<String> sourceWarnings,
            String queryTitle, String queryAuthor, String queryIsbn) {
        if (selection == null || selection.candidates().isEmpty()) return List.of();
        String expectedTitle = queryTitle != null && !queryTitle.isBlank() ? queryTitle : selection.safeQueryTitle();
        String expectedAuthor = queryAuthor != null && !queryAuthor.isBlank() ? queryAuthor : selection.safeQueryAuthor();
        boolean warnedSingleVolume = sourceWarnings != null && sourceWarnings.stream()
                .anyMatch(w -> w != null && w.contains("单卷"));

        var out = new ArrayList<com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary>();
        for (var cand : selection.candidates()) {
            if (isCredibleMatch(cand, true, expectedTitle, expectedAuthor, queryIsbn, false)) {
                out.add(cand);
            } else if ((warnedSingleVolume || (cand.edition() != null && cand.edition().contains("单卷")))
                    && isSingleVolumeFallbackCandidate(cand, expectedTitle, expectedAuthor, queryIsbn)) {
                out.add(withSingleVolumeEdition(cand));
            }
        }
        return out;
    }

    private static com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary withSingleVolumeEdition(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary cand) {
        if (cand.edition() != null && !cand.edition().isBlank()) return cand;
        return new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary(
                cand.source(), cand.externalId(), cand.title(), cand.authors(), cand.summary(), "单卷条目",
                cand.isbn(), cand.publisher(), cand.publishedDate(), cand.language(), cand.pages(),
                cand.completionStatus(), cand.categories(), cand.tags());
    }

    static boolean isSingleVolumeFallbackCandidate(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary cand,
            String expectedTitle, String expectedAuthor, String expectedIsbnRaw) {
        if (cand == null || !cand.isAdoptable()) return false;
        String expectedIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(expectedIsbnRaw);
        String candIsbn = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(cand.isbn());
        if (expectedIsbn != null && candIsbn != null && !expectedIsbn.equals(candIsbn)) return false;
        if (expectedTitle == null || expectedTitle.isBlank()) return false;
        if (!extractVolumeSuffix(expectedTitle).isEmpty()) return false;
        if (extractVolumeSuffix(cand.title()).isEmpty()) return false;
        String strippedCand = stripVolumeSuffix(cand.title());
        if (strippedCand.isEmpty()) return false;
        double sim = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(
                normalizeForSingleVolume(expectedTitle), normalizeForSingleVolume(strippedCand));
        if (sim < com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.CORE_TITLE_SIMILARITY) return false;
        String normAuthor = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.normalizeAuthor(
                normalizeForSingleVolume(expectedAuthor));
        if (normAuthor.isEmpty()) return false;
        return cand.authors().stream()
                .map(a -> com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.normalizeAuthor(normalizeForSingleVolume(a)))
                .anyMatch(a -> !a.isEmpty() && normAuthor.equals(a));
    }

    private static boolean isConfirmedSameEdition(
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary a,
            com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary b) {
        // 同一来源的不同条目视为不同作品/版本
        if (a.source() != null && a.source().equals(b.source())
                && a.externalId() != null && b.externalId() != null
                && !a.externalId().equals(b.externalId())) {
            return false;
        }
        // 书名冲突
        if (a.title() != null && b.title() != null
                && com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.titleSimilarity(a.title(), b.title())
                < com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.DEFAULT_SIMILARITY_THRESHOLD) {
            return false;
        }
        // 作者冲突
        var authorsA = a.authors().stream().map(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil::normalizeAuthor)
                .filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());
        var authorsB = b.authors().stream().map(com.unifiedmedia.cms.pipeline.core.TitleMatchUtil::normalizeAuthor)
                .filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.toSet());
        if (!authorsA.isEmpty() && !authorsB.isEmpty() && Collections.disjoint(authorsA, authorsB)) {
            return false;
        }
        // 版本证据核对（ISBN / 出版社 / 版本标注）
        String isbnA = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(a.isbn());
        String isbnB = com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(b.isbn());
        if (isbnA != null && isbnB != null) {
            return isbnA.equals(isbnB);
        }
        String pubA = normalizeEditionToken(a.publisher());
        String pubB = normalizeEditionToken(b.publisher());
        if (!pubA.isEmpty() && !pubB.isEmpty() && !pubA.equals(pubB)) {
            return false;
        }
        String edA = normalizeEditionToken(a.edition());
        String edB = normalizeEditionToken(b.edition());
        if (!edA.isEmpty() && !edB.isEmpty() && !edA.equals(edB)) {
            return false;
        }
        // 一方带明确出版/版本证据而另一方缺乏对应证据时，不能自动推定同一版本
        boolean hasEditionA = isbnA != null || !pubA.isEmpty() || !edA.isEmpty();
        boolean hasEditionB = isbnB != null || !pubB.isEmpty() || !edB.isEmpty();
        return hasEditionA == hasEditionB;
    }

    private static String normalizeEditionToken(String text) {
        if (text == null || text.isBlank()) return "";
        return text.replaceAll("[\\s\\p{Z}·•・.．\\-—_（）()\\[\\]【】]+", "").toLowerCase(Locale.ROOT);
    }

    private static final ThreadLocal<com.ibm.icu.text.Transliterator> TRAD_TO_SIMP =
            ThreadLocal.withInitial(() -> com.ibm.icu.text.Transliterator.getInstance("Traditional-Simplified"));

    private static final java.util.regex.Pattern VOLUME_SUFFIX_PATTERN = java.util.regex.Pattern.compile(
            "(?i)(?:[【（(\\[])\\s*((?:第\\s*)?[一二三四五六七八九十百零〇0-9]+\\s*[卷册冊]|[卷册冊]\\s*[一二三四五六七八九十百零〇0-9]+|[上中下](?:[卷册冊])?|[0-9]{1,3}|vol(?:ume)?\\.?\\s*[0-9]{1,3})\\s*(?:[】）)\\]])\\s*$");

    private static String extractVolumeSuffix(String title) {
        if (title == null || title.isBlank()) return "";
        var m = VOLUME_SUFFIX_PATTERN.matcher(java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC).strip());
        return m.find() ? m.group(1).replaceAll("\\s+", "").toLowerCase(Locale.ROOT) : "";
    }

    private static String stripVolumeSuffix(String title) {
        if (title == null || title.isBlank()) return "";
        return VOLUME_SUFFIX_PATTERN.matcher(java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC).strip())
                .replaceFirst("").strip();
    }

    private static String normalizeForSingleVolume(String text) {
        if (text == null || text.isBlank()) return "";
        String nfkc = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC);
        return TRAD_TO_SIMP.get().transliterate(nfkc).strip();
    }

    @SuppressWarnings("unchecked")
    static com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary candidateFromFound(SourceResult item) {
        var fields = item.result().fields();
        String title = fieldText(fields, "title");
        if (title == null || title.isBlank()) return null;
        String externalId = extractExternalId(fields, item.sourceId());
        var authors = extractAuthors(fields);
        String summary = fieldText(fields, "summary");
        String isbn = fieldText(fields, "isbn");
        String publisher = fieldText(fields, "publisher");
        String publishedDate = fieldText(fields, "publishedDate");
        String language = fieldText(fields, "language");
        Integer pages = fields.get("pages") != null && fields.get("pages").value() instanceof Number n ? n.intValue() : null;
        String completionStatus = fieldText(fields, "completionStatus");
        var categories = extractStringList(fields, "categories");
        var tags = extractStringList(fields, "tags");
        if (fields.get("extraData") != null && fields.get("extraData").value() instanceof Map<?, ?> extra) {
            if (isbn == null && extra.get("isbn") instanceof String s && !s.isBlank()) isbn = s;
            if (publisher == null && extra.get("publisher") instanceof String s && !s.isBlank()) publisher = s;
            if (publishedDate == null && extra.get("publishedDate") instanceof String s && !s.isBlank()) publishedDate = s;
            if (language == null && extra.get("language") instanceof String s && !s.isBlank()) language = s;
            if (pages == null && extra.get("pages") instanceof Number n) pages = n.intValue();
        }
        String edition = com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary
                .buildEditionLabel(publisher, publishedDate, isbn);
        return new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest.CandidateSummary(
                item.sourceId(), externalId, title, authors, summary, edition,
                isbn, publisher, publishedDate, language, pages, completionStatus, categories, tags);
    }

    private static String extractExternalId(Map<String, com.unifiedmedia.cms.pipeline.core.FieldValue> fields, String sourceId) {
        var extField = fields.get("externalIds");
        if (extField != null && extField.value() instanceof Collection<?> list) {
            String fallback = null;
            for (Object obj : list) {
                if (obj instanceof Map<?, ?> m) {
                    Object idObj = m.get("identifier");
                    String id = idObj != null ? idObj.toString() : null;
                    if (id == null || id.isBlank()) continue;
                    if (sourceId.equals(m.get("source"))) return id;
                    if (fallback == null) fallback = id;
                }
            }
            if (fallback != null) return fallback;
        }
        return null;
    }

    private static List<String> extractAuthors(Map<String, com.unifiedmedia.cms.pipeline.core.FieldValue> fields) {
        var out = new LinkedHashSet<String>();
        var creatorsField = fields.get("creators");
        if (creatorsField != null && creatorsField.value() instanceof Collection<?> list) {
            for (Object obj : list) {
                if (obj instanceof Map<?, ?> m && "AUTHOR".equalsIgnoreCase(String.valueOf(m.get("role")))) {
                    Object name = m.get("name");
                    if (name instanceof String s && !s.isBlank()) out.add(s.strip());
                }
            }
        }
        if (out.isEmpty()) {
            String author = fieldText(fields, "author");
            if (author != null && !author.isBlank()) out.add(author.strip());
        }
        return List.copyOf(out);
    }

    private static List<String> extractStringList(Map<String, com.unifiedmedia.cms.pipeline.core.FieldValue> fields, String key) {
        var field = fields.get(key);
        if (field == null || !(field.value() instanceof Collection<?> list)) return List.of();
        var out = new ArrayList<String>();
        for (Object obj : list) {
            if (obj instanceof String s && !s.isBlank()) out.add(s.strip());
        }
        return List.copyOf(out);
    }

    private static String fieldText(Map<String, com.unifiedmedia.cms.pipeline.core.FieldValue> fields, String key) {
        var field = fields.get(key);
        return field != null && field.value() instanceof String text ? text : null;
    }

    static final String SOURCE_ATTEMPTS_EXHAUSTED = "来源查询次数已用尽，未重复发起请求";

    private BookMetadataPlugin.Result lookup(SourcePlan plan, BookMetadataPlugin plugin,
                                              BookMetadataPlugin.Input input, AttemptGate attempts, Runnable cancellation) throws Exception {
        String failureMessage = SOURCE_ATTEMPTS_EXHAUSTED;
        for (int attempt = 1; attempt <= plan.maxAttempts(); attempt++) {
            cancellation.run();
            if (!attempts.reserve(plan)) break;
            try (var configuration = input.configuration().get()) {
                cancellation.run();
                var result = lookupWithVariants(plan, plugin, input, configuration, cancellation);
                return authorProfiles==null?result:authorProfiles.complete(plan.sourceId(),result,cancellation);
            }
            catch (com.unifiedmedia.cms.pipeline.spi.MetadataSourceException failure) {
                if (failure.getReason() == com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.INTERRUPTED)
                    throw new java.util.concurrent.CancellationException();
                cancellation.run();
                failureMessage = failure.getMessage();
                if (!failure.retryable()) break;
            }
        }
        return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.ERROR, Map.of(), null, false,
                List.of(failureMessage), null);
    }

    private BookMetadataPlugin.Result lookupWithVariants(SourcePlan plan, BookMetadataPlugin plugin,
                                                         BookMetadataPlugin.Input input,
                                                         com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration configuration,
                                                         Runnable cancellation) throws Exception {
        var primary = Objects.requireNonNull(plugin.lookupConfigured(input, configuration));
        if (primary.status() == BookMetadataPlugin.Status.FOUND
                || primary.status() == BookMetadataPlugin.Status.ERROR
                || (input.externalId() != null && !input.externalId().isBlank())
                || input.title() == null || input.title().isBlank()) {
            return primary;
        }
        boolean shouldTryVariants = primary.status() == BookMetadataPlugin.Status.NOT_FOUND
                || (primary.status() == BookMetadataPlugin.Status.NEEDS_SELECTION
                    && credibleSelectionCandidates(primary.selection(), input.title(), input.author(), input.isbn()).isEmpty());
        if (!shouldTryVariants) return primary;
        var variants = com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.queryVariants(input.title(), null);
        BookMetadataPlugin.Result best = primary;
        for (int i = 1; i < variants.size(); i++) {
            cancellation.run();
            String variantTitle = variants.get(i);
            var variantInput = new BookMetadataPlugin.Input(variantTitle, input.author(), input.isbn(),
                    input.externalId(), input.cache(), input.credential(), input.cancellationCheckpoint(),
                    input.configuration());
            var candidate = Objects.requireNonNull(plugin.lookupConfigured(variantInput, configuration));
            if (candidate.status() == BookMetadataPlugin.Status.FOUND) {
                return candidate;
            }
            if (best.status() == BookMetadataPlugin.Status.NOT_FOUND
                    && candidate.status() == BookMetadataPlugin.Status.NEEDS_SELECTION) {
                best = candidate;
            }
        }
        return best;
    }
}
