package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.StorageNode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface StorageNodeRepository extends JpaRepository<StorageNode, UUID> {

    java.util.Optional<StorageNode> findByName(String name);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT n FROM StorageNode n WHERE n.id=:id")
    java.util.Optional<StorageNode> lockResourceConnection(@Param("id") UUID id);

    /**
     * 查询所有可写入的节点（非只读），用于溢出降级时寻找备用着陆点。
     */
    List<StorageNode> findByIsReadonlyFalse();

    /** 服务入口/桶是资源身份，不允许重解释已有文件、清理记录、路由或工作流快照。 */
    @Query(value = """
            SELECT EXISTS(SELECT 1 FROM asset_files WHERE storage_node_id=:id)
                OR EXISTS(SELECT 1 FROM asset_attachments WHERE storage_node_id=:id)
                OR EXISTS(SELECT 1 FROM trash_files WHERE storage_node_id=:id AND status IN ('PENDING','STAGED'))
                OR EXISTS(SELECT 1 FROM storage_routings WHERE primary_node_id=:id)
                OR EXISTS(SELECT 1 FROM app_settings WHERE setting_key='managed_resource_location'
                    AND setting_value->>'storageNodeId'=CAST(:id AS text))
                OR EXISTS(SELECT 1 FROM pipeline_jobs WHERE input_storage_node_id=:id
                    OR jsonb_path_exists(book_request, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text)))
                    OR jsonb_path_exists(book_operation, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text)))
                    OR jsonb_path_exists(job_configs, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text))))
                OR EXISTS(SELECT 1 FROM pipeline_runs WHERE input_storage_node_id_snapshot=:id
                    OR jsonb_path_exists(book_plan, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text)))
                    OR jsonb_path_exists(book_operation, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text)))
                    OR jsonb_path_exists(job_configs_snapshot, '$.** ? (@ == $node)', jsonb_build_object('node',CAST(:id AS text))))
                OR EXISTS(SELECT 1 FROM cover_background_resources WHERE storage_node_id=:id)
                OR EXISTS(SELECT 1 FROM organizer_directory_watches WHERE storage_node_id=:id)
            """, nativeQuery = true)
    boolean hasResourceReferences(@Param("id") UUID id);
}
