package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetCreator;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AssetCreatorRepository extends JpaRepository<AssetCreator, UUID> {
    List<AssetCreator> findByAssetId(UUID assetId);
    void deleteByAssetId(UUID assetId);
    boolean existsByAssetIdAndCreatorIdAndRole(UUID assetId, UUID creatorId, CreatorRole role);

    /** 批量查询：一次性获取多个资产的创作者关系 */
    List<AssetCreator> findByAssetIdIn(List<UUID> assetIds);
}
