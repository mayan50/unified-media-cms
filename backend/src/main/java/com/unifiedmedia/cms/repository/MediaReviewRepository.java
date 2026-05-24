package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaReview;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaReviewRepository extends JpaRepository<MediaReview, UUID> {
    List<MediaReview> findByAssetIdOrderByCreatedAtDesc(UUID assetId);
    List<MediaReview> findByAssetIdAndSourcePlatform(UUID assetId, String sourcePlatform);
}
