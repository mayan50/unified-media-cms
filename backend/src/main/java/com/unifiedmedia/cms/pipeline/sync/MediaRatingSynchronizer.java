package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaRating;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.MediaRatingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 评分同步器 — 预留，等刮削节点接入评分数据后启用。
 * 当前 draft 暂无 pending 评分字段，待后续加。
 */
@Component
@RequiredArgsConstructor
public class MediaRatingSynchronizer implements AssetDataSynchronizer {

    private final MediaRatingRepository mediaRatingRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        // 预留：draft.getPendingRatings() → merge into media_ratings
        // 当前不做任何事，占位等接入
    }
}
