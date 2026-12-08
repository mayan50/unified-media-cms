package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;

import java.util.UUID;

/**
 * 作业运行期执行策略：按冻结快照类型（图书整理、图书独立操作、资源库扫描及未来新媒体流程）
 * 各自负责执行整次 Run 或恢复单个 Task，使 {@link com.unifiedmedia.cms.service.PipelineJobService}
 * 专注于通用的执行权领取、取消边界收敛与终态聚合，不再硬编码具体业务域执行分支。
 */
public interface RunExecutionStrategy {

    /** 当前策略是否支持执行该 Run（基于已冻结的快照）。 */
    boolean supports(PipelineRun run);

    /**
     * 在已持有 Run 执行权且通过取消检查后执行该 Run。
     *
     * @param run        已领取执行权的权威 Run 实体
     * @param onlyTaskId 非空表示单任务恢复；空表示整次 Run 执行
     */
    void execute(PipelineRun run, UUID onlyTaskId);
}
