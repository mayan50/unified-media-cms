package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;

/** Book-only image quality preference, after identity confidence and manual locks. */
public final class BookCoverQuality {
    private BookCoverQuality() {}

    public static List<MediaArtifactCandidate> prefer(List<MediaArtifactCandidate> candidates,
            AssetDecisionEngine.AssetSelectionPolicy policy, boolean manuallyChosen) {
        if (manuallyChosen) return candidates;
        var eligible = candidates.stream().filter(c -> !c.invalid() && c.slot().equals(AssetSlots.COVER)
                && c.role().equals(AssetRoleRef.standard(AssetRole.COVER))
                && c.mediaCategory() == MediaCategory.IMAGE
                && c.confidenceScore() * policy.reliabilityOf(c.source()) + MediaArtifactCandidate.SCORE_EPSILON >= policy.autoSelectThreshold()
                && Boolean.TRUE.equals(c.attributes().get("bookCoverMeasured")) && dimensions(c).isPresent()).toList();
        if (eligible.size() < 2) return candidates;
        var selected = eligible.stream().min(Comparator
                .comparingInt(BookCoverQuality::tier).reversed()
                .thenComparing(Comparator.comparingLong((MediaArtifactCandidate c) -> dimensions(c).orElseThrow().pixels()).reversed())
                .thenComparingDouble(c -> Math.abs(dimensions(c).orElseThrow().aspectRatio() - 2.0 / 3))
                .thenComparing(MediaArtifactCandidate::candidateId)).orElseThrow();
        // Keep malformed items for the engine's configured invalid-candidate policy.
        // Do not manufacture a higher identity score from better image quality.
        return candidates.stream().filter(c -> c.invalid() || !c.slot().equals(AssetSlots.COVER)
                || !eligible.contains(c) || c.candidateId().equals(selected.candidateId())).toList();
    }

    private static int tier(MediaArtifactCandidate c) {
        var size = dimensions(c).orElseThrow();
        boolean portrait = size.aspectRatio() >= 0.45 && size.aspectRatio() <= 0.9;
        boolean readable = Math.min(size.width(), size.height()) >= 320;
        return portrait && readable ? 3 : portrait ? 2 : readable ? 1 : 0;
    }

    private static Optional<CoverImageDimensions> dimensions(MediaArtifactCandidate c) {
        Object w = c.attributes().get("width"), h = c.attributes().get("height");
        if (!(w instanceof Number width) || !(h instanceof Number height)) return Optional.empty();
        if (width.doubleValue() != width.intValue() || height.doubleValue() != height.intValue()
                || width.intValue() <= 0 || height.intValue() <= 0) return Optional.empty();
        return Optional.of(new CoverImageDimensions(width.intValue(), height.intValue()));
    }
}
