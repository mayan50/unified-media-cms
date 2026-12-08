package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaRating;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaRatingRepository extends JpaRepository<MediaRating, UUID> {
    @org.springframework.data.jpa.repository.Query("select r from MediaRating r where r.assetId=:assetId and r.contentVersionId is null")
    List<MediaRating> findByAssetId(UUID assetId);
    List<MediaRating> findByContentVersionId(UUID contentVersionId);
}
