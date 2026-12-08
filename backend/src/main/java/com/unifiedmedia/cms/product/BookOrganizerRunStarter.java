package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.pipeline.run.JobRunStarter;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** 图书整理（Novel Organizer）启动冻结策略：在提交前冻结运行计划与原件处理动作。 */
@Component
@Order(20)
public class BookOrganizerRunStarter implements JobRunStarter {

    private final BookRunConfiguration bookConfiguration;

    public BookOrganizerRunStarter(BookRunConfiguration bookConfiguration) {
        this.bookConfiguration = bookConfiguration;
    }

    @Override
    public boolean supports(PipelineJob job) {
        return job != null && job.getBookRequest() != null;
    }

    @Override
    public PipelineRun prepareRun(PipelineJob job, RunTriggerType triggerType) {
        var json = new ObjectMapper();
        var request = json.convertValue(job.getBookRequest(), BookRunConfiguration.Request.class);
        var frozen = bookConfiguration.freeze(request, PipelineRunService.deepCopy(job.getJobConfigs()));
        return PipelineRun.builder()
                .jobId(job.getId())
                .status(PipelineRunStatus.QUEUED)
                .triggerType(triggerType)
                .inputStorageNodeIdSnapshot(job.getInputStorageNodeId())
                .inputPathSnapshot(job.getInputPathText())
                // 书类 Run 的原件处理方式以冻结计划为准（执行与页面共用同一份）
                .sourceFileActionSnapshot(frozen.plan().publication().sourceAction().name())
                .jobConfigsSnapshot(new LinkedHashMap<>(frozen.privateConnections()))
                .bookPlan(json.convertValue(frozen.plan(), new TypeReference<Map<String, Object>>() {}))
                .build();
    }
}
