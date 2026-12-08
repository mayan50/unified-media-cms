package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.LibraryScanJob;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * LIBRARY-01 作业整合：library_scan_jobs 只作为原任务承载扫描的逐项检查点存储，
 * 每行通过 pipelineJobId 挂到 PipelineJob，不再有独立调度历史查询。
 */
public interface LibraryScanJobRepository extends JpaRepository<LibraryScanJob, UUID> {

    /** 由承载作业（PipelineJob）反查检查点作业行。 */
    Optional<LibraryScanJob> findByPipelineJobId(UUID pipelineJobId);

    /** 删除资源库时清理挂在该库的扫描作业检查点行（library_id 非空外键会挡住删除）。 */
    void deleteByLibraryIdOrSourceLibraryIdOrTargetLibraryId(
            UUID libraryId, UUID sourceLibraryId, UUID targetLibraryId);
}
