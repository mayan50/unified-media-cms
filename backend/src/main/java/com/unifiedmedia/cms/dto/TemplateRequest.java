package com.unifiedmedia.cms.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

@Data
public class TemplateRequest {
    @NotBlank
    private String name;
    private String description;
    /** Graph V2 定义（raw Map 形态进入 DTO；Service 经 GraphCodecs 唯一边界转类型化模型）。 */
    private Map<String, Object> graphDefinition;
    /** 编辑器画布布局（节点 ID → {x,y}）；可选。应用层校验后持久化到 templates.editor_layout。 */
    private Map<String, Object> editorLayout;
    private Boolean isDefault;
}
