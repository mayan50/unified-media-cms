package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.PipelineJob;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.lang.Nullable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineJobRepository extends JpaRepository<PipelineJob, UUID>, JpaSpecificationExecutor<PipelineJob> {
    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, UUID id);
    long countByStatus(String status);
    long countByStatusIn(List<String> statuses);
    List<PipelineJob> findByStatus(String status);
    List<PipelineJob> findByTriggerEnabledTrueAndTriggerModeNot(String triggerMode);

    /**
     * 定向更新 lastTriggeredAt（DEV-03.1）：避免用启动前读取的旧 Job 实体整体保存，
     * 覆盖并发的状态投影更新或用户修改。仅当 Run 创建成功后调用。
     */
    @Modifying
    @Query("UPDATE PipelineJob j SET j.lastTriggeredAt = :ts WHERE j.id = :jobId")
    void updateLastTriggeredAt(@Param("jobId") UUID jobId, @Param("ts") java.time.Instant ts);

    /** 存量敏感配置迁移（SEC-01C.4A）：迁移事务内按主键悲观写锁加载（锁内重读最新 Graph）。 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PipelineJob e where e.id = :id")
    Optional<PipelineJob> findByIdForUpdate(@Param("id") UUID id);

    /** keyset 分页：只取 ID（不加载 Graph 列），按 ID 升序，游标为上一页最大 ID。 */
    @Query("select e.id from PipelineJob e where (:lastSeenId is null or e.id > :lastSeenId) order by e.id asc")
    List<UUID> findIdsAfter(@Nullable UUID lastSeenId, Pageable pageable);
}