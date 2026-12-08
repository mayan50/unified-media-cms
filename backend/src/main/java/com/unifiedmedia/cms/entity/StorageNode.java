package com.unifiedmedia.cms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Map;
import java.util.UUID;

@Data
@Slf4j
@Entity
@Table(name = "storage_nodes")
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class StorageNode extends BaseEntity implements com.unifiedmedia.cms.pipeline.core.StorageConnection {

    @Column(name = "system_usage", length = 64)
    private String systemUsage;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "provider_type", nullable = false, length = 50)
    private String providerType;

    @JsonIgnore
    @ToString.Exclude
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "connection_config", nullable = false, columnDefinition = "jsonb")
    private String connectionConfig;

    @Column(name = "is_readonly")
    @Builder.Default
    private Boolean isReadonly = false;

    @Column(name = "auto_switch_threshold")
    @Builder.Default
    private Long autoSwitchThreshold = 5368709120L;

    @Column(name = "is_maintaining")
    @Builder.Default
    private Boolean isMaintaining = false;

    @JsonIgnore
    @SuppressWarnings("unchecked")
    public Map<String, Object> getConfig() {
        if (connectionConfig == null || connectionConfig.isBlank()) return Map.of();
        try { return MAPPER.readValue(connectionConfig, new TypeReference<>() {}); }
        catch (Exception e) {
            log.warn("Failed to parse storage connectionConfig");
            return Map.of();
        }
    }
}
