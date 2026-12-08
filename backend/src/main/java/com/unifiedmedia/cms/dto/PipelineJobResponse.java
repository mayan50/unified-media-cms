package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.PipelineJob;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/** Job 对外 DTO；配置 Map 必须由服务端先脱敏，禁止直接序列化实体。 */
public record PipelineJobResponse(
        UUID id,
        String name,
        UUID templateId,
        String status,
        String errorMessage,
        UUID inputStorageNodeId,
        String inputPathText,
        String sourceFileAction,
        String triggerMode,
        Boolean triggerEnabled,
        String cronExpression,
        Integer intervalSeconds,
        Map<String, Object> triggerConfig,
        Map<String, Object> jobConfigs,
        Instant lastTriggeredAt,
        Instant nextTriggeredAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static PipelineJobResponse from(
            PipelineJob job,
            Map<String, Object> sanitizedTriggerConfig,
            Map<String, Object> sanitizedJobConfigs) {
        return new PipelineJobResponse(
                job.getId(), job.getName(), job.getTemplateId(), job.getStatus(), job.getErrorMessage(),
                job.getInputStorageNodeId(), job.getInputPathText(),
                job.getSourceFileAction(), job.getTriggerMode(), job.getTriggerEnabled(),
                job.getCronExpression(), job.getIntervalSeconds(), sanitizedTriggerConfig,
                sanitizedJobConfigs, job.getLastTriggeredAt(), job.getNextTriggeredAt(),
                job.getCreatedAt(), job.getUpdatedAt());
    }
}
