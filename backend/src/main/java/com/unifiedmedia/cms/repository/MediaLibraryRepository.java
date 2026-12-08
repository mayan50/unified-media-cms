package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.MediaLibrary;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface MediaLibraryRepository extends JpaRepository<MediaLibrary, UUID> {
    boolean existsByNameIgnoreCase(String name);

    /** 资源库管理页与整理弹窗共用的持久化优先级顺序；同序号时以 ID 兜底保证确定次序。 */
    List<MediaLibrary> findAllByOrderByDisplayOrderAscIdAsc();

    interface ActiveScan {
        UUID getLibraryId();
        UUID getJobId();
        UUID getRunId();
    }

    /** 活跃扫描以执行使用的运行快照为准，同一库展示最后提交的运行。 */
    @Query(value = """
            SELECT DISTINCT ON (l.id) l.id AS "libraryId", r.job_id AS "jobId", r.id AS "runId"
            FROM pipeline_runs r
            JOIN media_libraries l ON CAST(l.id AS text) = (r.library_scan_request_snapshot->>'libraryId')
            WHERE l.id IN (:libraryIds)
              AND r.status IN ('QUEUED', 'RUNNING', 'CANCELLING')
              AND r.library_scan_request_snapshot->>'operation' = 'SCAN_LIBRARY'
            ORDER BY l.id, r.created_at DESC, r.id DESC
            """, nativeQuery = true)
    List<ActiveScan> findActiveScans(@Param("libraryIds") List<UUID> libraryIds);

    /**
     * 优先级排列只允许改写 display_order 一列（REQ-LIBRARY-01 2026-11-17 定案）：
     * 定向 JPQL 更新不把一级缓存里的库名、设置、遗留 is_default 等字段整行回写，
     * 因此排序事务绝不会覆盖并发事务对其他库配置的修改。
     */
    @Modifying
    @Query("update MediaLibrary l set l.displayOrder = :displayOrder where l.id = :id")
    int updateDisplayOrder(@Param("id") UUID id, @Param("displayOrder") int displayOrder);
}
