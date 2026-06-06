package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.SysOpsTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SysOpsTaskRepository extends JpaRepository<SysOpsTask, UUID> {

    List<SysOpsTask> findByJobId(UUID jobId);

    /**
     * 查询指定 Job 下指定状态的 task。
     */
    List<SysOpsTask> findByJobIdAndStatus(UUID jobId, String status);

    /**
     * 批量将指定 Job 下所有 PENDING task 标记为 CANCELLED。
     */
    @Modifying
    @Query("UPDATE SysOpsTask t SET t.status = 'CANCELLED' WHERE t.job.id = :jobId AND t.status = 'PENDING'")
    void cancelPendingTasksByJobId(@Param("jobId") UUID jobId);
}
