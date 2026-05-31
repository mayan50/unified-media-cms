package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetCharacter;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AssetCharacterRepository extends JpaRepository<AssetCharacter, UUID> {

    List<AssetCharacter> findByAssetIdOrderBySortOrder(UUID assetId);

    void deleteByAssetId(UUID assetId);
}
