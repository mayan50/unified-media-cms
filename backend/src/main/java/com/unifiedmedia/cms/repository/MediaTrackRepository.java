package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaTrack;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MediaTrackRepository extends JpaRepository<MediaTrack, UUID> {
    List<MediaTrack> findByAssetIdOrderByTrackIndexAsc(UUID assetId);
}
