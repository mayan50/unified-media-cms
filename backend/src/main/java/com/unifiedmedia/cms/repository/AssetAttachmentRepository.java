package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetAttachment;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AssetAttachmentRepository extends JpaRepository<AssetAttachment, UUID> {

    /**
     * 按 Asset ID 查询所有附件（预加载 storageNode 避免懒加载异常）。
     */
    @EntityGraph(attributePaths = {"storageNode"})
    List<AssetAttachment> findByAssetId(UUID assetId);

    /**
     * 按 Asset ID + 角色查询附件（预加载 storageNode）。
     */
    @EntityGraph(attributePaths = {"storageNode"})
    List<AssetAttachment> findByAssetIdAndAttachmentRole(UUID assetId, String attachmentRole);

    /**
     * 按存储节点 ID 查询所有附件（用于存储迁移）。
     */
    @EntityGraph(attributePaths = {"asset", "storageNode"})
    List<AssetAttachment> findByStorageNodeId(UUID storageNodeId);

    /**
     * 清除同 Asset + 同 Role 下的 primary 标记。
     * 用于 setPrimary 操作：先清除旧 primary，再设置新 primary。
     */
    @Modifying
    @Query("UPDATE AssetAttachment a SET a.isPrimary = false WHERE a.asset.id = :assetId AND a.attachmentRole = :role AND a.isPrimary = true")
    void clearPrimaryByAssetIdAndRole(UUID assetId, String role);
}
