package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.Template;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 模板对外 DTO。graphDefinition 必须由服务端先脱敏，禁止直接序列化 Template 实体。
 * raw Map 为 Graph V2 的 JSON 形态（唯一 Codec 边界产出），前端按 GraphDefinitionV2Dto 解释。
 */
public record TemplateResponse(
        UUID id,
        String name,
        String description,
        Map<String, Object> graphDefinition,
        Map<String, Object> editorLayout,
        Boolean isDefault,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static TemplateResponse from(Template template, Map<String, Object> sanitizedGraph,
                                        Map<String, Object> editorLayout) {
        return new TemplateResponse(
                template.getId(),
                template.getName(),
                template.getDescription(),
                sanitizedGraph,
                editorLayout,
                template.getIsDefault(),
                template.getCreatedAt(),
                template.getUpdatedAt());
    }
}
