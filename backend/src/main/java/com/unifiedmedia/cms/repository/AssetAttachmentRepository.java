package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetAttachment;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AssetAttachmentRepository extends JpaRepository<AssetAttachment, UUID> {

    boolean existsByStorageNodeIdAndRelativePath(UUID storageNodeId, String relativePath);

    /** 批量查询：一次性获取多个资产的附件（预加载 asset 和 storageNode） */
    @EntityGraph(attributePaths = {"asset", "storageNode"})
    List<AssetAttachment> findByAssetIdIn(List<UUID> assetIds);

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

    @EntityGraph(attributePaths = {"storageNode"})
    List<AssetAttachment> findByIdIn(List<UUID> attachmentIds);

    /**
     * 按存储节点 ID 查询所有附件（用于存储迁移）。
     */
    @EntityGraph(attributePaths = {"asset", "storageNode"})
    List<AssetAttachment> findByStorageNodeId(UUID storageNodeId);

    /**
     * 按 Asset ID 批量删除附件（单条 SQL，避免 N+1 DELETE）。
     */
    @Modifying
    @Query("DELETE FROM AssetAttachment a WHERE a.asset.id = :assetId")
    void deleteByAssetId(@Param("assetId") UUID assetId);

    /**
     * 清除同 Asset + 同 Role 下的 primary 标记。
     * 用于 setPrimary 操作：先清除旧 primary，再设置新 primary。
     */
    @Modifying
    @Query("UPDATE AssetAttachment a SET a.isPrimary = false WHERE a.asset.id = :assetId AND a.attachmentRole = :role AND a.isPrimary = true")
    void clearPrimaryByAssetIdAndRole(UUID assetId, String role);

    /**
     * 原子切换附件的存储节点（迁移 Step 2）。
     */
    @Modifying
    @Query("UPDATE AssetAttachment a SET a.storageNode.id = :nodeId WHERE a.id = :id")
    void updateStorageNodeId(@Param("id") UUID id, @Param("nodeId") UUID nodeId);

    /**
     * 统计指定存储节点上的附件数量。
     */
    long countByStorageNodeId(UUID storageNodeId);

    /**
     * 统计指定存储节点上附件的总大小。
     */
    @Query("SELECT COALESCE(SUM(a.fileSize), 0) FROM AssetAttachment a WHERE a.storageNode.id = :nodeId")
    long sumFileSizeByStorageNodeId(@Param("nodeId") UUID nodeId);

    /**
     * 按存储节点和资产分类查询附件（用于按分类迁移）。
     * 关联 assets 表按 mediaType 过滤。
     */
    @EntityGraph(attributePaths = {"asset", "storageNode"})
    @Query("SELECT a FROM AssetAttachment a WHERE a.storageNode.id = :nodeId AND a.asset.mediaType = :mediaType")
    List<AssetAttachment> findByStorageNodeIdAndMediaType(@Param("nodeId") UUID nodeId, @Param("mediaType") String mediaType);

    /**
     * 按存储节点和资产分类统计附件数量。
     */
    @Query("SELECT a.asset.mediaType AS mediaType, COUNT(a) AS cnt, COALESCE(SUM(a.fileSize), 0) AS totalSize " +
            "FROM AssetAttachment a WHERE a.storageNode.id = :nodeId GROUP BY a.asset.mediaType")
    List<Object[]> countByStorageNodeIdGroupByMediaType(@Param("nodeId") UUID nodeId);

    /**
     * 按存储节点和附件角色统计。
     */
    @Query("SELECT a.attachmentRole AS role, COUNT(a) AS cnt, COALESCE(SUM(a.fileSize), 0) AS totalSize " +
            "FROM AssetAttachment a WHERE a.storageNode.id = :nodeId GROUP BY a.attachmentRole")
    List<Object[]> countByStorageNodeIdGroupByRole(@Param("nodeId") UUID nodeId);
}
