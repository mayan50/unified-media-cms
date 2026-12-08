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
    List<TrashFile> findByPublicationOwnerAssetIdAndSourceIn(UUID owner, List<String> sources);

    @org.springframework.data.jpa.repository.Query(value="SELECT id FROM trash_files WHERE status='PENDING' AND id>:after ORDER BY id LIMIT :limit",nativeQuery=true)
    java.util.List<java.util.UUID> pendingAfter(@org.springframework.data.repository.query.Param("after") java.util.UUID after,@org.springframework.data.repository.query.Param("limit") int limit);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TrashFile t WHERE t.id=:id")
    java.util.Optional<TrashFile> lockContentCleanup(@Param("id") UUID id);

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

    /**
     * 显式删除权威：该节点上的这个绝对路径、这份内容指纹是否已被既有删除入口判定为
     * 待删/已删/登记解除（PENDING 等待定时回收、DELETED 行保留的删除事实，或 RELEASED
     * 登记已解除但字节保留）。清单恢复据此拒绝把用户明确删除的版本重新登记；
     * RETAINED/STAGED 仍是在途或在册正文，不在此列。
     * 权威按“路径 + 指纹”识别同一文件化身：定时回收后同路径出现的合法新文件（不同哈希）
     * 不被旧删除事实误伤；缺少指纹的历史行保持 fail-closed，仍按路径拦截。
     */
    @Query("SELECT count(t) > 0 FROM TrashFile t WHERE t.storageNode.id = :nodeId "
            + "AND t.filePath = :filePath AND t.status IN :statuses "
            + "AND (t.expectedContentHash IS NULL OR t.expectedContentHash = :contentHash)")
    boolean existsCondemned(@Param("nodeId") UUID nodeId,
                            @Param("filePath") String filePath,
                            @Param("contentHash") String contentHash,
                            @Param("statuses") java.util.Collection<String> statuses);

    boolean existsByStorageNodeIdAndRestorePathAndExpectedContentHashAndStatusIn(
            UUID nodeId, String restorePath, String expectedContentHash, java.util.Collection<String> statuses);
}
