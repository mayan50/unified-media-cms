package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Map;

@Entity
@Table(name = "templates")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Template extends BaseTimedEntity {

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column
    private String description;

    @JdbcTypeCode(SqlTypes.JSON)
    // GRAPH-01B：Graph V2 持久化。原始 JSON Map 只在本实体持久化适配层存在；
    // Service/Controller/Compiler 一律经 GraphCodecs 转 GraphDefinitionV2，不读 raw key。
    @Column(name = "graph_definition", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> graphDefinition;

    @Column(name = "is_default")
    @Builder.Default
    private Boolean isDefault = false;

    /**
     * GRAPH-01B.1：编辑器画布布局（节点 ID → {x,y} 数字坐标）。
     * 不属于 GraphDefinitionV2、不参与编译/执行；仅编辑器恢复视图用。
     * null = 未保存过布局（前端回退默认排列）。
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "editor_layout", columnDefinition = "jsonb")
    private Map<String, Object> editorLayout;
}
