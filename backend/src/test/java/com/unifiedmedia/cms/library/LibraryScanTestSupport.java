package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.LibraryScanJob;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.library.service.LibraryScanRequest;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.service.PipelineJobService;

import java.util.UUID;

/**
 * LIBRARY-01 作业整合后的测试辅助：扫描提交一律走原任务承载路径
 * （PipelineJobService.submitLibraryScanJob → startRun → executeRun 同步执行），
 * 不存在独立的旧调度入口；返回内部检查点作业（library_scan_jobs）终态供断言。
 */
public final class LibraryScanTestSupport {

    private LibraryScanTestSupport() {}

    /** 库内扫描（LIBRARY 范围）同步执行并返回终态检查点作业。 */
    public static LibraryScanJob runScan(PipelineJobService jobService, LibraryScanJobRepository scanJobs,
            UUID libraryId, UUID sourceDirectoryId, UUID targetDirectoryId,
            String ingestMode, String triggerKind) {
        return runScan(jobService, scanJobs, new LibraryScanRequest(libraryId, sourceDirectoryId,
                targetDirectoryId, ingestMode, triggerKind, LibraryEnums.ScanScope.LIBRARY, null, null));
    }

    /** 任意范围（含 CROSS_LIBRARY）扫描同步执行并返回终态检查点作业。 */
    public static LibraryScanJob runScan(PipelineJobService jobService, LibraryScanJobRepository scanJobs,
            LibraryScanRequest request) {
        var job = jobService.submitLibraryScanJob(
                "IT-扫描-" + UUID.randomUUID().toString().substring(0, 8), request);
        var run = jobService.startRun(job.id());
        jobService.executeRun(run.getId());
        return scanJobs.findByPipelineJobId(job.id()).orElseThrow();
    }
}
