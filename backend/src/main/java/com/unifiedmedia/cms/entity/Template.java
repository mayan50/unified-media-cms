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
    @Column(name = "graph_payload", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> graphPayload;

    @Column(name = "is_default")
    @Builder.Default
    private Boolean isDefault = false;
}
