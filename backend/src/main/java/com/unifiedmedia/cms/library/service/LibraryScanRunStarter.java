package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.run.JobRunStarter;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 资源库扫描作业启动冻结策略。 */
@Component
@Order(30)
public class LibraryScanRunStarter implements JobRunStarter {

    @Override
    public boolean supports(PipelineJob job) {
        return job != null && job.getLibraryScanRequest() != null;
    }

    @Override
    public PipelineRun prepareRun(PipelineJob job, RunTriggerType triggerType) {
        // LIBRARY-01 作业整合：库扫描请求快照（含检查点作业 internalJobId），启动时冻结、执行不可变。
        LibraryScanRequest.fromMap(job.getLibraryScanRequest());
        return PipelineRun.builder()
                .jobId(job.getId())
                .status(PipelineRunStatus.QUEUED)
                .triggerType(triggerType)
                .inputStorageNodeIdSnapshot(job.getInputStorageNodeId())
                .inputPathSnapshot(job.getInputPathText())
                .sourceFileActionSnapshot("NONE")
                .jobConfigsSnapshot(PipelineRunService.deepCopy(job.getJobConfigs()))
                .libraryScanRequestSnapshot(PipelineRunService.deepCopy(job.getLibraryScanRequest()))
                .build();
    }
}
