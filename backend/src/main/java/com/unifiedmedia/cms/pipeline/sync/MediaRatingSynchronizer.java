package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaRating;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.MediaRatingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class MediaRatingSynchronizer implements AssetDataSynchronizer {

    private final MediaRatingRepository mediaRatingRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        synchronize(draft,managedAsset,null);
    }

    public void synchronize(AssetDraft draft, Asset managedAsset, java.util.UUID versionId) {
        if (draft.getPendingRatings() == null || draft.getPendingRatings().isEmpty()) return;

        for (Map<String, Object> r : draft.getPendingRatings()) {
            String sourcePlatform = (String) r.getOrDefault("sourcePlatform", "unknown");
            Double ratingValue = r.get("ratingValue") instanceof Number n ? n.doubleValue() : null;
            Double maxValue = r.get("maxValue") instanceof Number n ? n.doubleValue() : 10.0;
            Long ratingCount = r.get("ratingCount") instanceof Number n ? n.longValue() : 0L;

            if (ratingValue == null) continue;

            // upsert: 同一 asset + sourcePlatform 只保留一条
            List<MediaRating> existing = (versionId==null?mediaRatingRepository.findByAssetId(managedAsset.getId())
                    :mediaRatingRepository.findByContentVersionId(versionId))
                    .stream().filter(mr -> sourcePlatform.equals(mr.getSourcePlatform()))
                    .toList();

            MediaRating rating;
            if (!existing.isEmpty()) {
                rating = existing.get(0);
                rating.setRatingValue(BigDecimal.valueOf(ratingValue));
                rating.setMaxValue(BigDecimal.valueOf(maxValue));
                rating.setRatingCount(ratingCount);
            } else {
                rating = MediaRating.builder()
                        .assetId(managedAsset.getId())
                        .contentVersionId(versionId)
                        .sourcePlatform(sourcePlatform)
                        .ratingValue(BigDecimal.valueOf(ratingValue))
                        .maxValue(BigDecimal.valueOf(maxValue))
                        .ratingCount(ratingCount)
                        .build();
            }

            mediaRatingRepository.save(rating);
        }

        draft.getPendingRatings().clear();
    }
}
