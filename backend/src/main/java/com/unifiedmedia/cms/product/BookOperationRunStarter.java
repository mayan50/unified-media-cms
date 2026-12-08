package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.run.JobRunStarter;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 图书独立操作（如格式转换/封面刷新等）启动冻结策略。 */
@Component
@Order(10)
public class BookOperationRunStarter implements JobRunStarter {

    @Override
    public boolean supports(PipelineJob job) {
        return job != null && job.getBookOperation() != null;
    }

    @Override
    public PipelineRun prepareRun(PipelineJob job, RunTriggerType triggerType) {
        new ObjectMapper().convertValue(job.getBookOperation(), BookOperationPlan.class);
        return PipelineRun.builder()
                .jobId(job.getId())
                .status(PipelineRunStatus.QUEUED)
                .triggerType(triggerType)
                .inputStorageNodeIdSnapshot(job.getInputStorageNodeId())
                .inputPathSnapshot(job.getInputPathText())
                .sourceFileActionSnapshot("NONE")
                .jobConfigsSnapshot(PipelineRunService.deepCopy(job.getJobConfigs()))
                .bookOperation(PipelineRunService.deepCopy(job.getBookOperation()))
                .build();
    }
}
