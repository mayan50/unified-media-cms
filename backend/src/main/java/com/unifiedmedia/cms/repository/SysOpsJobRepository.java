package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.SysOpsJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface SysOpsJobRepository extends JpaRepository<SysOpsJob, UUID> {

    /**
     * 查找孤儿 Job：状态为 PENDING 且创建时间超过指定时间仍未执行。
     * 用于定时兜底扫描。
     */
    @Query("SELECT j FROM SysOpsJob j WHERE j.status = 'PENDING' AND j.createdAt < :threshold")
    List<SysOpsJob> findOrphanedJobs(@Param("threshold") LocalDateTime threshold);

    /**
     * 查找正在运行的 Job。
     */
    List<SysOpsJob> findByStatus(String status);

    /**
     * 检查指定节点是否有活跃的迁移 Job（RUNNING 或 PAUSED）。
     * 使用 native query 对 JSONB payload 做 text 类型转换后 LIKE 匹配。
     */
    @Query(value = "SELECT COUNT(*) > 0 FROM sys_ops_jobs WHERE status IN ('RUNNING', 'PAUSED') " +
            "AND CAST(payload AS TEXT) LIKE CONCAT('%', :nodeId, '%')",
            nativeQuery = true)
    boolean existsActiveJobInvolvingNode(@Param("nodeId") String nodeId);
}
