package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaReview;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.MediaReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class MediaReviewSynchronizer implements AssetDataSynchronizer {

    private final MediaReviewRepository mediaReviewRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        synchronize(draft,managedAsset,null);
    }

    public void synchronize(AssetDraft draft, Asset managedAsset, java.util.UUID versionId) {
        if (draft.getPendingReviews() == null || draft.getPendingReviews().isEmpty()) return;

        var existing=versionId==null?mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(managedAsset.getId()).stream()
                .filter(review->review.getContentVersionId()==null).collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new))
                :new java.util.ArrayList<>(mediaReviewRepository.findByContentVersionIdOrderByCreatedAtDesc(versionId));
        for (Map<String, Object> r : draft.getPendingReviews()) {
            if(existing.stream()
                    .anyMatch(old->java.util.Objects.equals(old.getAuthor(),r.getOrDefault("author",""))
                            && java.util.Objects.equals(old.getContent(),r.getOrDefault("content",""))
                            && java.util.Objects.equals(old.getSourcePlatform(),r.get("sourcePlatform")))) continue;
            MediaReview review = MediaReview.builder()
                    .assetId(managedAsset.getId())
                    .contentVersionId(versionId)
                    .author((String) r.getOrDefault("author", ""))
                    .avatarUrl((String) r.get("avatarUrl"))
                    .content((String) r.getOrDefault("content", ""))
                    .sourcePlatform((String) r.get("sourcePlatform"))
                    .build();

            Object ratingObj = r.get("rating");
            if (ratingObj instanceof BigDecimal bd) {
                review.setRating(bd);
            } else if (ratingObj instanceof Number n) {
                review.setRating(BigDecimal.valueOf(n.doubleValue()));
            }

            existing.add(mediaReviewRepository.save(review));
        }

        draft.getPendingReviews().clear();
    }
}
