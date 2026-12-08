package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.RunTriggerType;

/**
 * 作业启动冻结策略：按作业业务类型（图书整理、图书独立操作、资源库扫描及未来新媒体流程）
 * 各自负责校验请求并构建不可变的 {@link PipelineRun} 快照，使 {@link PipelineRunService}
 * 不再直接依赖具体业务域配置类或堆叠 if-else。
 */
public interface JobRunStarter {

    /** 当前策略是否支持启动该作业。 */
    boolean supports(PipelineJob job);

    /** 在 Job 行锁与插件租约保护内校验作业请求并构造待保存的 {@code QUEUED} 状态 Run 快照。 */
    PipelineRun prepareRun(PipelineJob job, RunTriggerType triggerType);
}
