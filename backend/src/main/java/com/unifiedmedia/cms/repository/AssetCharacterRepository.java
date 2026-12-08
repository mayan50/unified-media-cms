package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetCharacter;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AssetCharacterRepository extends JpaRepository<AssetCharacter, UUID> {

    @org.springframework.data.jpa.repository.Query("select c from AssetCharacter c where c.assetId=:assetId and c.contentVersionId is null order by c.sortOrder")
    List<AssetCharacter> findByAssetIdOrderBySortOrder(UUID assetId);
    List<AssetCharacter> findByContentVersionIdOrderBySortOrder(UUID contentVersionId);

    void deleteByAssetId(UUID assetId);
}
