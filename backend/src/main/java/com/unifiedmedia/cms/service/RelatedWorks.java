package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.AssetRecommendation;
import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import java.text.Normalizer;
import java.util.*;

/** Deterministic, evidence-only associations within the visible library, never reader behavior. */
final class RelatedWorks {
    private RelatedWorks() {}
    private record Match(AssetSummaryDTO work, boolean series, boolean author, int overlap,
                         List<AssetRecommendation.Reason> reasons) {}

    static List<AssetRecommendation> match(AssetSummaryDTO source, List<AssetSummaryDTO> library, int limit) {
        if (limit <= 0 || normalized(source.getMediaType()).isEmpty()) return List.of();
        List<Match> matches = new ArrayList<>();
        for (var work : library) {
            if (Objects.equals(source.getId(), work.getId()) || !Objects.equals(source.getMediaType(), work.getMediaType())) continue;
            List<AssetRecommendation.Reason> reasons = new ArrayList<>();
            boolean series = !normalized(source.getSeriesName()).isEmpty()
                    && normalized(source.getSeriesName()).equals(normalized(work.getSeriesName()));
            if (series) reasons.add(new AssetRecommendation.Reason("SERIES", work.getSeriesName()));
            var authors = shared(source.getAuthorNames(), work.getAuthorNames()).stream()
                    .filter(name -> !Set.of("佚名", "未知", "匿名", "unknown", "anonymous").contains(normalized(name))).toList();
            authors.stream().limit(1).forEach(name -> reasons.add(new AssetRecommendation.Reason("AUTHOR", name)));
            var categories = shared(source.getCategoryNames(), work.getCategoryNames());
            var tags = shared(source.getTagNames(), work.getTagNames());
            tags.stream().limit(1).forEach(name -> reasons.add(new AssetRecommendation.Reason("TAG", name)));
            categories.stream().limit(1).forEach(name -> reasons.add(new AssetRecommendation.Reason("CATEGORY", name)));
            if (!reasons.isEmpty()) matches.add(new Match(work, series, !authors.isEmpty(), categories.size() * 2 + tags.size(), List.copyOf(reasons)));
        }
        return matches.stream().sorted(Comparator.comparing(Match::series).reversed()
                .thenComparing(Comparator.comparing(Match::author).reversed())
                .thenComparing(Comparator.comparingInt(Match::overlap).reversed())
                .thenComparing(m -> normalized(m.work().getTitle())).thenComparing(m -> m.work().getId()))
                .limit(Math.min(limit, 20)).map(m -> new AssetRecommendation(m.work().getId(), m.work().getTitle(),
                        m.work().getCoverUrl(), m.work().getMediaType(), m.work().getAuthors(), m.work().getCoverProxyUrl(),
                        m.reasons().stream().limit(2).toList())).toList();
    }

    private static List<String> shared(List<String> first, List<String> second) {
        Set<String> keys = new HashSet<>();
        if (first != null) for (String value : first) if (!normalized(value).isEmpty()) keys.add(normalized(value));
        Map<String, String> result = new TreeMap<>();
        if (second != null) for (String value : second) if (keys.contains(normalized(value))) result.putIfAbsent(normalized(value), value.trim());
        return List.copyOf(result.values());
    }

    private static String normalized(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }
}
