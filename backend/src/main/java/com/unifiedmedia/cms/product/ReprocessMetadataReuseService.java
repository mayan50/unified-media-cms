package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Builds the allowlisted bibliography of an already finished organizer work for reprocessing.
 * The result travels through the existing selected-metadata snapshot channel
 * ({@link BookSelectedMetadata.Snapshot}), so reusing it never performs provider, internet
 * or AI calls. Manual field locks are carried as locked {@link FieldValue}s and re-applied
 * by the ordinary merge/persistence stages. Cover binaries are not transferable through this
 * channel (remote candidates accept HTTP(S) only); the new work keeps any embedded cover.
 */
@Service
@RequiredArgsConstructor
public class ReprocessMetadataReuseService {
    /** Provenance marker inside the selected-metadata patch; no provider plugin owns this source. */
    public static final String REUSE_SOURCE = "reprocess-reuse";
    private static final Set<String> REUSABLE_STATUSES = Set.of("SUCCESS", "WARN");
    private static final String MULTI_FILE_REASON =
            "多文件整理的资料复用请在具体任务上发起重新处理；整运行重跑将按当前配置重新识别";

    public record Availability(boolean available, String reason) {
        public static Availability unavailable(String reason) { return new Availability(false, reason); }
        public static final Availability READY = new Availability(true, null);
    }

    /**
     * The allowlisted bibliography plus the exact single source file it belongs to.
     * The caller must feed the path back through the ordinary selected-inputs channel so
     * ProductService re-validates it against a fresh scan instead of trusting history.
     * expectedContentHash pins the bytes the bibliography was built from: a same-path file
     * replaced before submit is refused at the boundary instead of silently re-binding.
     * Null means a legacy record without captured hash; the execution-time adoption check remains.
     */
    public record ReuseGrant(SelectedMetadata metadata, String sourceFilePath, String expectedContentHash) {}

    private final PipelineTaskRepository tasks;
    private final BookWorkMetadataRepository workMetadata;
    private final AssetRepository assets;
    private final PipelineRunRepository runs;

    @Transactional(readOnly = true)
    public Availability describe(String kind, UUID id) {
        return locate(kind, id, false).availability();
    }

    /** Called inside the reprocessing transaction; every refusal is explicit, never a silent fallback. */
    @Transactional(readOnly = true)
    public ReuseGrant require(String kind, UUID id) {
        var work = locate(kind, id, true);
        if (work.metadata() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, work.availability().reason());
        return new ReuseGrant(work.metadata(), work.sourceFilePath(), work.expectedContentHash());
    }

    private record Located(Availability availability, SelectedMetadata metadata,
                           String sourceFilePath, String expectedContentHash) {}

    private Located locate(String kind, UUID id, boolean build) {
        UUID assetId;
        String sourceFilePath;
        String expectedContentHash;
        if ("task".equals(kind)) {
            var task = tasks.findById(id).orElse(null);
            if (task == null) return fail(build, "任务不存在");
            if (task.getAssetId() == null || !REUSABLE_STATUSES.contains(task.getStatus()))
                return fail(build, "该任务没有成功整理成果，暂无可复用资料");
            assetId = task.getAssetId();
            sourceFilePath = task.getFilePath();
            expectedContentHash = task.getInputContentHash();
        } else if ("run".equals(kind)) {
            // The frozen selection is the authoritative batch scope: when a run is cancelled after
            // one file finished but before the next task row exists, counting only materialized
            // children would let a two-file batch masquerade as a single-file run. The frozen
            // snapshot keeps run-level reuse refused for the whole cancelled batch.
            if (frozenInputPaths(id).size() > 1) return fail(build, MULTI_FILE_REASON);
            var children = tasks.findByRunIdOrderByCreatedAtAsc(id);
            if (children.isEmpty()) return fail(build, "该运行没有任务记录");
            // Reuse is a single-file channel: a batch run covering more than one input file never
            // offers run-level reuse, even when only one file succeeded and the others failed.
            // The specific successful task remains the correct entry point for reuse.
            var inputPaths = children.stream().map(PipelineTask::getFilePath)
                    .filter(path -> path != null && !path.isBlank()).distinct().toList();
            if (inputPaths.size() != 1)
                return fail(build, MULTI_FILE_REASON);
            var reusable = children.stream()
                    .filter(t -> t.getAssetId() != null && REUSABLE_STATUSES.contains(t.getStatus())).toList();
            if (reusable.isEmpty()) return fail(build, "该运行没有成功整理成果，暂无可复用资料");
            var distinct = reusable.stream().map(PipelineTask::getAssetId).distinct().toList();
            if (distinct.size() != 1)
                return fail(build, MULTI_FILE_REASON);
            assetId = distinct.get(0);
            sourceFilePath = inputPaths.get(0);
            expectedContentHash = reusable.get(0).getInputContentHash();
        } else throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "记录类型无效");
        if (sourceFilePath == null || sourceFilePath.isBlank())
            return fail(build, "原任务输入文件缺失，无法按单文件复用");
        if (assets.findMediaTypeById(assetId).filter("BOOK"::equals).isEmpty())
            return fail(build, "仅有图书整理成果支持资料复用");
        var work = workMetadata.findById(assetId).orElse(null);
        if (work == null || work.getTitle() == null || work.getTitle().isBlank())
            return fail(build, "旧成果缺少已保存的图书资料，无法复用");
        return new Located(Availability.READY, build ? toSelectedMetadata(work) : null,
                sourceFilePath, expectedContentHash);
    }

    /** Distinct input paths frozen at submission; legacy runs without the snapshot contribute none. */
    private List<String> frozenInputPaths(UUID runId) {
        var snapshot = runs.findById(runId).map(PipelineRun::getJobConfigsSnapshot).orElse(null);
        if (snapshot == null) return List.of();
        if (!(snapshot.get(SelectedOrganizerInputs.KEY) instanceof List<?> frozen)) return List.of();
        var paths = new LinkedHashSet<String>();
        for (Object item : frozen) {
            if (item instanceof Map<?, ?> entry && entry.get("path") instanceof String path && !path.isBlank())
                paths.add(path);
        }
        return List.copyOf(paths);
    }

    private static Located fail(boolean build, String reason) {
        if (build) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
        return new Located(Availability.unavailable(reason), null, null, null);
    }

    /** Same vocabulary and normalization as a manually adopted scraper candidate. */
    private static SelectedMetadata toSelectedMetadata(BookWorkMetadata work) {
        var locks = work.getLockedFields() == null ? Set.<String>of() : work.getLockedFields();
        var fields = new LinkedHashMap<String, FieldValue>();
        putText(fields, locks, "title", work.getTitle());
        putText(fields, locks, "summary", work.getSummary());
        putText(fields, locks, "originalTitle", work.getOriginalTitle());
        putText(fields, locks, "tagline", work.getTagline());
        put(fields, locks, "publishYear", work.getPublishYear());
        putNames(fields, locks, "aliases", List.copyOf(work.getAliases()));
        if (!work.getAuthors().isEmpty()) {
            putText(fields, locks, "author", String.join("、", work.getAuthors()));
            var people = new ArrayList<Map<String, String>>();
            work.getAuthors().forEach(name -> people.add(Map.of("name", name, "role", "AUTHOR")));
            if (work.getTranslator() != null && !work.getTranslator().isBlank())
                people.add(Map.of("name", work.getTranslator(), "role", "TRANSLATOR"));
            work.getContributors().forEach(c -> people.add(Map.of("name", c.name(), "role", c.role())));
            put(fields, locks, "creators", List.copyOf(people));
        }
        putNames(fields, locks, "tags", work.getTags().stream().map(t -> t.getName()).sorted().toList());
        putNames(fields, locks, "categories", work.getCategories().stream().map(c -> c.getName()).sorted().toList());
        if (!work.getExternalIdentifiers().isEmpty())
            put(fields, locks, "externalIds", work.getExternalIdentifiers().stream()
                    .map(ReprocessMetadataReuseService::identifierView).toList());
        putText(fields, locks, "subtitle", work.getSubtitle());
        putText(fields, locks, "publisher", work.getPublisher());
        putText(fields, locks, "publishedDate", work.getPublishedDate());
        putText(fields, locks, "language", work.getLanguage());
        put(fields, locks, "pages", work.getPages());
        putText(fields, locks, "seriesName", work.getSeriesName());
        putText(fields, locks, "completionStatus", work.getCompletionStatus());
        put(fields, locks, "rating", work.getRating());
        putText(fields, locks, "translator", work.getTranslator());
        putText(fields, locks, "isbn", work.getIsbn());
        Object profiles = work.getExtraData() == null ? null : work.getExtraData().get("authorProfiles");
        if (profiles instanceof List<?> list && !list.isEmpty()) put(fields, locks, "authorProfiles", list);
        if (!fields.containsKey("title")) throw new IllegalArgumentException("候选资料缺少名称，不能采用");
        var normalized = BookTaxonomy.normalize(new EnrichmentResult(REUSE_SOURCE, fields), BookMetadataVocabulary.EMPTY);
        return new SelectedMetadata(REUSE_SOURCE, null, normalized.fields());
    }

    private static Map<String, Object> identifierView(AssetContentVersion.Identifier identifier) {
        var view = new LinkedHashMap<String, Object>();
        view.put("source", identifier.source());
        view.put("identifier", identifier.identifier());
        if (identifier.url() != null) view.put("url", identifier.url());
        return view;
    }

    private static void put(Map<String, FieldValue> fields, Set<String> locks, String key, Object value) {
        if (value == null) return;
        if (value instanceof String text && text.isBlank()) return;
        fields.put(key, locks.contains(key) ? FieldValue.locked(value, Confidence.HIGH)
                : FieldValue.of(value, Confidence.HIGH));
    }

    /**
     * Text columns carry an explicit empty result when the field was cleared and locked.
     * An unlocked blank is ordinary "no data" and stays omitted so file-extracted content may fill it.
     */
    private static void putText(Map<String, FieldValue> fields, Set<String> locks, String key, String value) {
        boolean locked = locks.contains(key);
        if (value == null || value.isBlank()) {
            if (locked) fields.put(key, FieldValue.locked("", Confidence.HIGH));
            return;
        }
        fields.put(key, locked ? FieldValue.locked(value, Confidence.HIGH)
                : FieldValue.of(value, Confidence.HIGH));
    }

    /** Name collections distinguish a cleared-and-locked empty set from an unobserved field. */
    private static void putNames(Map<String, FieldValue> fields, Set<String> locks, String key, List<String> names) {
        boolean locked = locks.contains(key);
        if (names.isEmpty() && !locked) return;
        fields.put(key, locked ? FieldValue.locked(List.copyOf(names), Confidence.HIGH)
                : FieldValue.of(List.copyOf(names), Confidence.HIGH));
    }
}
