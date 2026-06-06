package com.unifiedmedia.cms.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Data
@Entity
@Table(name = "storage_nodes")
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageNode {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "provider_type", nullable = false, length = 50)
    private String providerType; // LOCAL, MINIO, S3

    @JsonIgnore
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "connection_config", nullable = false, columnDefinition = "jsonb")
    private String connectionConfig;

    /**
     * 存储根路径（从 config JSONB 提升为一级字段，遵循 3NF）。
     * 本地存储示例："/"，"/data/media"
     * 远端存储可留空，由 connectionConfig 中的 endpoint/bucket 等字段决定。
     */
    @Column(name = "base_path", length = 1024)
    private String basePath;

    @Column(name = "is_readonly")
    @Builder.Default
    private Boolean isReadonly = false;

    /**
     * 自动切换阈值（字节）。
     * 当节点剩余容量低于此值时，写入操作溢出到其他可用节点。
     * 默认 5GB = 5368709120。
     */
    @Column(name = "auto_switch_threshold")
    @Builder.Default
    private Long autoSwitchThreshold = 5368709120L;

    /**
     * 维护中标志（运维临时状态）。
     * 当节点正在执行跨节点迁移时设为 true，路由引擎和溢出降级跳过此节点。
     * 迁移完成后设回 false。
     * 与 isReadonly 语义分离：isReadonly 是业务属性（冷备盘），isMaintaining 是临时运维状态。
     */
    @Column(name = "is_maintaining")
    @Builder.Default
    private Boolean isMaintaining = false;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    /**
     * 解析 connectionConfig JSON 为 Map。
     * 便捷方法，供需要读取配置项的代码使用（如 basePath 迁移）。
     */
    @JsonIgnore
    @SuppressWarnings("unchecked")
    public Map<String, Object> getConfig() {
        if (connectionConfig == null || connectionConfig.isBlank()) return Map.of();
        try { return MAPPER.readValue(connectionConfig, new TypeReference<>() {}); }
        catch (Exception e) { return Map.of(); }
    }

    @JsonProperty("connectionConfig")
    public Object getConnectionConfigParsed() {
        if (connectionConfig == null) return null;
        try { return MAPPER.readValue(connectionConfig, new TypeReference<>() {}); }
        catch (Exception e) { return connectionConfig; }
    }

    @PrePersist
    protected void onCreate() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
