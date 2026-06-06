package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.TrashFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface TrashFileRepository extends JpaRepository<TrashFile, UUID> {

    /**
     * 查询指定节点的待删除文件，按文件大小降序（优先删大文件释放更多空间）。
     */
    List<TrashFile> findByStorageNodeIdAndStatusOrderByFileSizeDesc(UUID storageNodeId, String status);

    /**
     * 查询所有待删除文件。
     */
    List<TrashFile> findByStatus(String status);

    /**
     * 统计指定节点待删除文件的总大小。
     */
    @Query("SELECT COALESCE(SUM(t.fileSize), 0) FROM TrashFile t WHERE t.storageNode.id = :nodeId AND t.status = :status")
    long sumPendingSizeByNode(@Param("nodeId") UUID nodeId, @Param("status") String status);

    /**
     * 统计指定节点待删除文件数量。
     */
    long countByStorageNodeIdAndStatus(UUID storageNodeId, String status);

    /**
     * 标记为已删除。
     */
    @Modifying
    @Query("UPDATE TrashFile t SET t.status = 'DELETED', t.deletedAt = CURRENT_TIMESTAMP WHERE t.id = :id")
    void markDeleted(@Param("id") UUID id);

    /**
     * 检查指定文件路径是否已在垃圾桶中。
     */
    boolean existsByFilePathAndStatus(String filePath, String status);
}
