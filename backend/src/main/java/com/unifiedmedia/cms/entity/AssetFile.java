package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.*;

@Entity
@Table(name = "asset_files")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetFile {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "storage_node_id", nullable = false)
    private UUID storageNodeId;

    @Column(name = "remote_path", nullable = false, length = 1024)
    private String remotePath;

    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    @Column(name = "file_size")
    private Long fileSize;

    @Column(name = "mime_type", nullable = false, length = 100)
    private String mimeType;

    @Column(name = "media_category", nullable = false, length = 50)
    private String mediaCategory;

    @Column(name = "media_format", nullable = false, length = 50)
    private String mediaFormat;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "media_details", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> mediaDetails = new HashMap<>();

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (updatedAt == null) updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() { updatedAt = LocalDateTime.now(); }
}
