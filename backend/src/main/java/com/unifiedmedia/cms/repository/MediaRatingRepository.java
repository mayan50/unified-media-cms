package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaRating;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaRatingRepository extends JpaRepository<MediaRating, UUID> {
    List<MediaRating> findByAssetId(UUID assetId);
}
