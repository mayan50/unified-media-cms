package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaReview;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaReviewRepository extends JpaRepository<MediaReview, UUID> {
    @org.springframework.data.jpa.repository.Query("select r from MediaReview r where r.assetId=:assetId and r.contentVersionId is null order by r.createdAt desc")
    List<MediaReview> findByAssetIdOrderByCreatedAtDesc(UUID assetId);
    List<MediaReview> findByContentVersionIdOrderByCreatedAtDesc(UUID contentVersionId);
    @org.springframework.data.jpa.repository.Query("select r from MediaReview r where r.assetId=:assetId and r.sourcePlatform=:sourcePlatform and r.contentVersionId is null")
    List<MediaReview> findByAssetIdAndSourcePlatform(UUID assetId, String sourcePlatform);
}
