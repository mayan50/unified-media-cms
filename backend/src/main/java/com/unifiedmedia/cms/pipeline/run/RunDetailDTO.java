package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.PipelineRun;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * Run 详情 DTO — 单个 Run 查询用，包含配置快照。
 * <p>
 * 不暴露已退役的执行图/编译快照字段。
 * jobConfigsSnapshot 必须是调用方生成的脱敏副本；固定流程的私有计划不对外返回。
 * 本 DTO 不查找插件或全局服务。
 * <p>
 * FIX-01 复核六轮（批次总量与未派发数）：{@code plannedTotal} 只读取自既有
 * 冻结清单（显式选择＝{@code product.selectedInputs}、目录扫描＝派发前固化的
 * {@code product.plannedInputs}），与执行同源；清单不在（无计划快照的历史
 * 记录、尚未完成冻结的进行中批次）＝{@code null}，前端显示未知。未派发数由
 * 前端按 plannedTotal−已建任务行数展示，运行中随补位推进、取消后不再变化。
 */
public record RunDetailDTO(
        UUID id,
        UUID jobId,
        String status,
        String triggerType,
        UUID inputStorageNodeIdSnapshot,
        String inputPathSnapshot,
        String sourceFileActionSnapshot,
        Map<String, Object> jobConfigsSnapshot,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        LocalDateTime cancelRequestedAt,
        String errorMessage,
        String statusMessage,
        long taskCount,
        Long plannedTotal,
        Map<String, Long> taskCounts,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String displayStatus) {

    public RunDetailDTO {
        errorMessage = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(errorMessage);
        statusMessage = com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(statusMessage);
    }

    public static RunDetailDTO from(PipelineRun run, long taskCount,
                                    Map<String, Object> sanitizedJobConfigs) {
        return from(run, taskCount, sanitizedJobConfigs, null);
    }

    public static RunDetailDTO from(PipelineRun run, long taskCount,
                                    Map<String, Object> sanitizedJobConfigs,
                                    Map<String, Long> taskCounts) {
        return from(run,taskCount,sanitizedJobConfigs,taskCounts,run.getStatus()!=null?run.getStatus().name():null);
    }
    public static RunDetailDTO from(PipelineRun run,long taskCount,Map<String,Object> sanitizedJobConfigs,Map<String,Long> taskCounts,String displayStatus){
        return new RunDetailDTO(
                run.getId(), run.getJobId(),
                run.getStatus() != null ? run.getStatus().name() : null,
                run.getTriggerType() != null ? run.getTriggerType().name() : null,
                run.getInputStorageNodeIdSnapshot(),
                run.getInputPathSnapshot(),
                run.getSourceFileActionSnapshot(),
                sanitizedJobConfigs,
                run.getStartedAt(), run.getFinishedAt(),
                run.getCancelRequestedAt(),
                run.getErrorMessage(), run.getStatusMessage(),
                taskCount,
                com.unifiedmedia.cms.product.SelectedOrganizerInputs.plannedTotal(run.getJobConfigsSnapshot()),
                taskCounts == null ? null : Map.copyOf(taskCounts),
                run.getCreatedAt(), run.getUpdatedAt(),displayStatus);
    }
}
