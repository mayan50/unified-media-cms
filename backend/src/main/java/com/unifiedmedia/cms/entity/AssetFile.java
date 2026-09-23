package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

@Entity
@Table(name = "asset_files")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AssetFile extends BaseTimedEntity {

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

    /** 内容指纹（MD5），小文件全量计算，大文件采样计算 */
    @Column(name = "content_hash", length = 32)
    private String contentHash;
}
