package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssetFileRepository extends JpaRepository<AssetFile, UUID> {
    List<AssetFile> findByAssetId(UUID assetId);

    @Transactional
    void deleteByAssetId(UUID assetId);

    /**
     * 按存储节点 ID 查询所有主文件（用于存储迁移）。
     */
    List<AssetFile> findByStorageNodeId(UUID storageNodeId);

    /**
     * 原子切换主文件的存储节点（迁移 Step 2）。
     */
    @Modifying
    @Query("UPDATE AssetFile f SET f.storageNodeId = :nodeId WHERE f.id = :id")
    void updateStorageNodeId(@Param("id") UUID id, @Param("nodeId") UUID nodeId);

    /**
     * 统计指定存储节点上的主文件数量。
     */
    long countByStorageNodeId(UUID storageNodeId);

    /**
     * 统计指定存储节点上主文件的总大小。
     */
    @Query("SELECT COALESCE(SUM(f.fileSize), 0) FROM AssetFile f WHERE f.storageNodeId = :nodeId")
    long sumFileSizeByStorageNodeId(@Param("nodeId") UUID nodeId);

    /**
     * 按存储节点和资产分类查询主文件（用于按分类迁移）。
     * 关联 assets 表按 mediaType 过滤。
     */
    @Query("SELECT f FROM AssetFile f, Asset a WHERE f.assetId = a.id AND f.storageNodeId = :nodeId AND a.mediaType = :mediaType")
    List<AssetFile> findByStorageNodeIdAndMediaType(@Param("nodeId") UUID nodeId, @Param("mediaType") String mediaType);

    /**
     * 按存储节点和资产分类统计主文件。
     */
    @Query("SELECT a.mediaType AS mediaType, COUNT(f) AS cnt, COALESCE(SUM(f.fileSize), 0) AS totalSize " +
            "FROM AssetFile f, Asset a WHERE f.assetId = a.id AND f.storageNodeId = :nodeId GROUP BY a.mediaType")
    List<Object[]> countByStorageNodeIdGroupByMediaType(@Param("nodeId") UUID nodeId);

    /**
     * 按远程路径和存储节点查找主文件 — 用于重复检测（同文件重跑时复用已有记录）。
     */
    Optional<AssetFile> findByRemotePathAndStorageNodeId(String remotePath, UUID storageNodeId);

    /**
     * 按内容指纹查找 — 用于 MD5 去重（同内容不同路径的文件关联同一资产）。
     */
    @Query("SELECT af FROM AssetFile af WHERE af.contentHash = :hash AND af.contentHash IS NOT NULL")
    List<AssetFile> findByContentHash(@Param("hash") String contentHash);
}
