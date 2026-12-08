package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * Run 摘要 DTO — 列表用，只返回运行状态、来源、时间及文件数。
 * <p>
 * FIX-01 复核六轮：{@code plannedTotal} 只读自既有冻结清单（显式选择／
 * 目录扫描固化），无清单＝{@code null}（未知）——见 {@link RunDetailDTO}。
 */
public record RunSummaryDTO(
        UUID id,
        UUID jobId,
        String status,
        String triggerType,
        String inputPathSnapshot,
        String sourceFileActionSnapshot,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        LocalDateTime cancelRequestedAt,
        String errorMessage,
        String statusMessage,
        long taskCount,
        Long plannedTotal,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String displayStatus) {

    public RunSummaryDTO {
        errorMessage = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(errorMessage);
        statusMessage = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(statusMessage);
    }

    public static RunSummaryDTO from(PipelineRun run, long taskCount) {
        return from(run,taskCount,run.getStatus()!=null?run.getStatus().name():null);
    }
    public static RunSummaryDTO from(PipelineRun run,long taskCount,String displayStatus){
        return new RunSummaryDTO(
                run.getId(), run.getJobId(),
                run.getStatus() != null ? run.getStatus().name() : null,
                run.getTriggerType() != null ? run.getTriggerType().name() : null,
                run.getInputPathSnapshot(),
                run.getSourceFileActionSnapshot(),
                run.getStartedAt(), run.getFinishedAt(),
                run.getCancelRequestedAt(),
                run.getErrorMessage(), run.getStatusMessage(),
                taskCount,
                com.unifiedmedia.cms.product.SelectedOrganizerInputs.plannedTotal(run.getJobConfigsSnapshot()),
                run.getCreatedAt(), run.getUpdatedAt(),displayStatus);
    }
}
