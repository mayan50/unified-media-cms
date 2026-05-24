package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaReview;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.MediaReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 评论同步器 — 预留，等刮削节点接入评论抓取后启用。
 * 当前刮削节点（DoubanScraper）暂未抓取评论，同步器先占位。
 */
@Component
@RequiredArgsConstructor
public class MediaReviewSynchronizer implements AssetDataSynchronizer {

    private final MediaReviewRepository mediaReviewRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        // 预留：draft.getPendingReviews() → merge into media_reviews
    }
}
