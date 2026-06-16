package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineTask;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineTaskRepository extends JpaRepository<PipelineTask, UUID>, JpaSpecificationExecutor<PipelineTask> {
    List<PipelineTask> findByJobIdOrderByCreatedAtAsc(UUID jobId);
    void deleteByJobId(UUID jobId);

    /** 精确查询：同一个 Job 下相同 filePath 的 Task（应唯一） */
    Optional<PipelineTask> findByJobIdAndFilePath(UUID jobId, String filePath);

    /** 按状态列表查询（启动恢复用） */
    List<PipelineTask> findByStatusIn(List<String> statuses);

    /**
     * 查询某存储节点上正在执行的 Pipeline Task 数量（防呆检查）。
     * 通过 PipelineTask.assetId 关联 AssetFile/AssetAttachment 的 storageNodeId。
     * 活跃状态：PENDING / QUEUED / RUNNING / PENDING_ARBITRATION
     * 注意：AssetFile.assetId 是 UUID 字段，AssetAttachment.asset 是 ManyToOne 对象关联。
     */
    @Query("SELECT COUNT(DISTINCT t.id) FROM PipelineTask t " +
            "WHERE t.status IN :activeStatuses " +
            "AND (t.assetId IN (SELECT f.assetId FROM AssetFile f WHERE f.storageNodeId = :nodeId) " +
            "     OR t.assetId IN (SELECT a.asset.id FROM AssetAttachment a WHERE a.storageNode.id = :nodeId))")
    long countActiveTasksOnStorageNode(@Param("nodeId") UUID nodeId, @Param("activeStatuses") List<String> activeStatuses);

    /** 批量更新 assetId — 合并资产时迁移 Task 关联 */
    @Modifying
    @Query("UPDATE PipelineTask t SET t.assetId = :targetId WHERE t.assetId = :sourceId")
    void bulkUpdateAssetId(@Param("sourceId") UUID sourceId, @Param("targetId") UUID targetId);
}
