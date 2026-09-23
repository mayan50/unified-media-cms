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
        if (draft.getPendingReviews() == null || draft.getPendingReviews().isEmpty()) return;

        for (Map<String, Object> r : draft.getPendingReviews()) {
            MediaReview review = MediaReview.builder()
                    .assetId(managedAsset.getId())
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

            mediaReviewRepository.save(review);
        }

        draft.getPendingReviews().clear();
    }
}