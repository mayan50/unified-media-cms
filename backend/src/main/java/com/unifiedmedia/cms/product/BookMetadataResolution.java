package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import java.util.*;
import static com.unifiedmedia.cms.content.BookMetadataValues.presentProperties;

/** Metadata decision logic, independent of node contexts and persistence orchestration. */
public final class BookMetadataResolution {
    private BookMetadataResolution() {}
    // Only whole, unambiguous notices are excluded. A synopsis mentioning a new book,
    // or a notice followed by plot text, must remain intact for review.
    private static final java.util.regex.Pattern NON_SYNOPSIS = java.util.regex.Pattern.compile(
            "(?:暂无(?:作品)?(?:简介|介绍|文案)|(?:作品)?(?:简介|介绍|文案)(?:暂缺|待补充)"
            + "|新书(?:委决难下|尚未确定|还没决定|尚未决定)[，,。\\s]*"
            + "(?:不知(?:道)?(?:开|写|选)哪(?:一)?本好[，,。\\s]*)?"
            + "(?:还请|请)(?:诸位|各位)?(?:读者|书友)(?:品评一二[，,\\s]*)?"
            + "帮我(?:做个选择|选一(?:本|下)))[。！!\\s]*");
    public record Result(ResolvedMetadata metadata, List<MetadataCompletenessChecker.MissingMetadataField> missing) {
        public Result { missing = List.copyOf(missing); }
    }
    public static Result resolve(List<EnrichmentResult> patches, AssetDraft draft, MediaDetailDraft detail,
                                 List<String> required, boolean coverAvailable) {
        var normalized = new ArrayList<EnrichmentResult>();
        for (var patch : patches) {
            var candidate = BookTaxonomy.normalize(patch, BookMetadataVocabulary.EMPTY);
            var summary = candidate.fields().get("summary");
            if (summary != null && !summary.locked() && summary.value() instanceof String text
                    && NON_SYNOPSIS.matcher(text.strip()).matches()) {
                // Source checkpoints keep the original result; filter only the adoption copy,
                // before priority selection so another source or body analysis can fill it.
                var fields = new LinkedHashMap<>(candidate.fields());
                fields.remove("summary");
                candidate = new EnrichmentResult(candidate.source(), fields, candidate.sourcePriority());
            }
            normalized.add(candidate);
        }
        var ranked = normalized.stream().map(com.unifiedmedia.cms.pipeline.core.RankedMetadataPatch::of).toList();
        var mergeOutcome = MetadataPatchMerger.mergeRanked(ranked, MetadataPatchMerger.DEFAULT_THRESHOLD);
        var merged = new LinkedHashMap<>(mergeOutcome.winners());
        var winnerDecision = mergeOutcome.decisions().stream()
                .collect(java.util.stream.Collectors.toMap(com.unifiedmedia.cms.pipeline.core.MetadataMergeDecision::field,
                        d -> d, (a, b) -> a, LinkedHashMap::new));
        // The merger treats blank/empty values as "no data"; a manually cleared-and-locked field is
        // instead an explicit empty result. Re-attach locked empties (human selection/reuse channels)
        // under the SAME field-level competition rules as non-empty values, so a higher-priority
        // locked non-empty is not unconditionally cleared by a lower-priority locked empty:
        // lock still beats any unlocked value; equal lock state competes by priority, confidence,
        // then the stable source id. The merge strategy can then clear the draft and keep the lock.
        var lockedEmpties = new LinkedHashMap<String, List<LockedEmpty>>();
        for (var patch : normalized) {
            patch.fields().forEach((key, value) -> {
                if (value.locked() && value.value() != null
                        && MetadataCompletenessChecker.isMissing(value.value()))
                    lockedEmpties.computeIfAbsent(key, k -> new ArrayList<>())
                            .add(new LockedEmpty(value, patch.source(), patch.sourcePriority()));
            });
        }
        lockedEmpties.forEach((key, empties) -> {
            var bestEmpty = empties.stream().min(LockedEmpty.COMPETITION).orElseThrow();
            var current = merged.get(key);
            if (current == null || !current.locked()) {
                merged.put(key, bestEmpty.value());
                return;
            }
            var decision = winnerDecision.get(key);
            int winnerPriority = decision == null ? 0 : decision.adoptedSourcePriority();
            int byPriority = Integer.compare(bestEmpty.priority(), winnerPriority);
            if (byPriority > 0) merged.put(key, bestEmpty.value());
            else if (byPriority == 0) {
                var winnerConfidence = decision == null || decision.adoptedConfidence() == null
                        ? current.confidence() : decision.adoptedConfidence();
                int byConfidence = Integer.compare(bestEmpty.value().confidence().ordinal(), winnerConfidence.ordinal());
                if (byConfidence < 0) merged.put(key, bestEmpty.value());
                else if (byConfidence == 0) {
                    String winnerSource = decision == null ? "" : decision.adoptedSourceId();
                    if (bestEmpty.source().compareTo(winnerSource) < 0) merged.put(key, bestEmpty.value());
                }
            }
        });
        List<Map<String,Object>> sources = List.of();
        for (var patch : normalized) {
            var evidence = patch.fields().get(BookTaxonomy.SOURCES);
            if (evidence != null) sources = BookTaxonomy.mergeSources(sources, evidence.value());
        }
        if (!sources.isEmpty()) merged.put(BookTaxonomy.SOURCES, FieldValue.of(sources, Confidence.HIGH));
        var candidates = ResolvedMetadata.of(merged);
        apply(draft, detail, candidates);
        var effective = effectiveMetadata(draft, detail, candidates);
        var missing = MetadataCompletenessChecker.check(MetadataCompletenessChecker.parseRequiredFields(required),
                snapshotFinalValues(draft, detail, effective), coverAvailable).missingFields();
        return new Result(effective, missing);
    }
    /** A locked empty candidate with the ranking context its originating patch carried. */
    private record LockedEmpty(FieldValue value, String source, int priority) {
        // Same deterministic order as MetadataPatchMerger.compare: priority desc, confidence
        // ordinal asc (HIGH first), then stable source id lexicographic asc.
        static final Comparator<LockedEmpty> COMPETITION = Comparator
                .comparingInt((LockedEmpty e) -> -e.priority())
                .thenComparingInt(e -> e.value().confidence().ordinal())
                .thenComparing(e -> e.source());
    }

    public static void apply(AssetDraft draft, MediaDetailDraft detail, ResolvedMetadata resolved) {
        if (draft == null || resolved.fields().isEmpty()) return;
        new com.unifiedmedia.cms.pipeline.sync.DefaultMetadataMergeStrategy().merge(draft, detail,
                new EnrichmentResult("metadata-resolver", new LinkedHashMap<>(resolved.fields())), Confidence.LOW);
    }

    public static Map<String, Object> snapshotFinalValues(AssetDraft draft, MediaDetailDraft detail, ResolvedMetadata resolved) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (draft != null) {
            values.put("title", draft.getTitle());
            values.put("author", draft.getAuthor());
            values.put("summary", draft.getSummary());
            values.put("aliases",draft.getAliases());values.put("originalTitle",draft.getOriginalTitle());
            values.put("tagline", draft.getTagline());
            values.put("publishYear", draft.getPublishYear());
            values.put("categories", union(draft.getCurrentCategories(), draft.getPendingCategoryNames()));
            values.put("tags", union(draft.getCurrentTags(), draft.getPendingTagNames()));
            values.put("coverUrl", draft.getCoverUrl());
            var creators=new java.util.EnumMap<com.unifiedmedia.cms.pipeline.core.CreatorRole,List<String>>(com.unifiedmedia.cms.pipeline.core.CreatorRole.class);
            creators.putAll(draft.getCurrentCreators());creators.putAll(draft.getPendingCreators());
            values.put("creators",creators.entrySet().stream().flatMap(e->e.getValue().stream()
                    .map(name->Map.of("name",name,"role",e.getKey().name()))).toList());
            values.put("externalIds",draft.getPendingExternalIds().stream().map(com.unifiedmedia.cms.content.BookMetadataValues::presentProperties).toList());
            var reviews=new java.util.ArrayList<Map<String,Object>>();
            for(var r:concat(draft.getCurrentReviews(),draft.getPendingReviews())) {
                Map<String,Object> item=new LinkedHashMap<>();item.put("author",r.get("author"));
                item.put("rating10",r.get("rating"));item.put("comment",r.get("content"));item.put("avatarUrl",r.get("avatarUrl"));
                item.put("source",r.get("sourcePlatform")!=null?r.get("sourcePlatform"):r.get("source"));reviews.add(presentProperties(item));
            }
            values.put("reviews",reviews.stream().distinct().toList());
            var ratings=new LinkedHashMap<Object,Map<String,Object>>();
            for(var r:concat(draft.getCurrentRatings(),draft.getPendingRatings())) {
                Map<String,Object> item=new LinkedHashMap<>();
                item.put("sourcePlatform",r.get("sourcePlatform")!=null?r.get("sourcePlatform"):r.get("source"));
                item.put("value",r.get("ratingValue")!=null?r.get("ratingValue"):r.get("value"));
                item.put("maxValue",r.get("maxValue")!=null?r.get("maxValue"):r.get("max"));
                item.put("count",r.get("ratingCount")!=null?r.get("ratingCount"):r.get("count"));
                ratings.put(item.get("sourcePlatform"),presentProperties(item));
            }
            values.put("ratings",List.copyOf(ratings.values()));
            var characters=draft.getPendingCharacters().isEmpty()?draft.getCurrentCharacters():draft.getPendingCharacters();
            values.put("characters",characters.stream().map(c->{
                Map<String,Object> item=new LinkedHashMap<>(c);item.put("role",item.remove("type"));return presentProperties(item);
            }).toList());
        }
        if (detail instanceof com.unifiedmedia.cms.pipeline.core.BookDetailDraft book) {
            values.put("language", book.getLanguage());
            values.put("subtitle", book.getSubtitle());
            values.put("publisher", book.getPublisher());
            values.put("publishedDate", book.getPublishedDate());
            values.put("pages", book.getPages());
            values.put("wordCount", book.getWordCount());
            values.put("chapterCount", book.getChapterCount());
            values.put("seriesName", book.getSeriesName());
            values.put("completionStatus", book.getCompletionStatus());
            values.put("rating", book.getRating());
            values.put("seriesNumber",book.getSeriesNumber());values.put("totalBooks",book.getTotalBooks());
            var extra=book.getExtraData()==null?Map.<String,Object>of():presentProperties(book.getExtraData());
            values.put("extraData",book.getExtraData()==null?null:extra);
            values.put("authorProfiles",extra.get("authorProfiles"));
            values.put("translator",book.getExtraData()==null?null:book.getExtraData().get("translator"));
            values.put("isbn",book.getExtraData()==null?null:book.getExtraData().get("isbn"));
        }
        // 保留未来字段的检查能力；已应用到 Draft 的已知字段以上方最终值为准。
        resolved.fields().forEach((k, v) -> {
            // null 是已知字段的最终空值，不允许被拒绝的来源候选重新补进来。
            if (!values.containsKey(k)) values.put(k, v.value());
        });
        return values;
    }

    private static <T> List<T> concat(List<T> current,List<T> pending) {
        var list=new java.util.ArrayList<T>(current);list.addAll(pending);return list;
    }
    /** 输出有效草稿，不让被锁拒绝的候选值流入转换；保留确实采用的候选来源。 */
    public static ResolvedMetadata effectiveMetadata(AssetDraft draft, MediaDetailDraft detail, ResolvedMetadata candidates) {
        if (draft == null) return candidates;
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        ResolvedMetadata allowedCandidates = draft.isAutomationLocked()
                ? ResolvedMetadata.of(Map.of()) : candidates;
        snapshotFinalValues(draft, detail, allowedCandidates).forEach((key, raw) -> {
            boolean locked = draft.isAutomationLocked()
                    || draft.isFieldLocked(key)
                    || detail instanceof com.unifiedmedia.cms.pipeline.core.BookDetailDraft book
                    && book.isFieldLocked(key);
            boolean blank = raw == null || raw instanceof String text && text.isBlank();
            Object value = raw instanceof java.util.Set<?> set ? List.copyOf(set) : raw;
            boolean emptyList = value instanceof List<?> list && list.isEmpty();
            // 人工清空并锁定的字段以空锁继续传递（注册时据此落锁并保持空值）；
            // 未锁定的空值仍是“无数据”，照旧省略，让后续来源可以补缺。
            if (blank || emptyList) {
                if (!locked) return;
                if (blank && !(raw instanceof String)) return;
                value = emptyList ? List.of() : "";
            }
            FieldValue candidate = candidates.fields().get(key);
            // 相同文字不代表人工值来自本次来源，不能给人工锁值冒认来源。
            boolean adopted = !locked && candidate != null && java.util.Objects.equals(candidate.value(), value);
            fields.put(key, new FieldValue(value,
                    adopted ? candidate.confidence() : com.unifiedmedia.cms.pipeline.core.Confidence.HIGH,
                    adopted ? candidate.sourceUrl() : null, locked));
        });
        return ResolvedMetadata.of(fields);
    }

    private static java.util.Set<String> union(java.util.Set<String> current, java.util.Set<String> pending) {
        java.util.Set<String> values = new java.util.LinkedHashSet<>();
        if (current != null) values.addAll(current);
        if (pending != null) values.addAll(pending);
        return java.util.Set.copyOf(values);
    }

}
