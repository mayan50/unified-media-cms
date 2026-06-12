package com.unifiedmedia.cms.entity;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 带 updatedAt 的基础实体 — 在 BaseEntity 基础上增加更新时间自动填充。
 * <p>
 * 适用于需要记录最后修改时间的实体（如 Asset、PipelineTask 等）。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@MappedSuperclass
public abstract class BaseTimedEntity extends BaseEntity {

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** 创建时同时初始化 updatedAt */
    @PrePersist
    void timedPrePersist() {
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
