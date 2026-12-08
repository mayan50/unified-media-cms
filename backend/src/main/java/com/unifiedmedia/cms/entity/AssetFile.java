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

    @Column(name = "content_version_id")
    private UUID contentVersionId;

    @Column(name = "publication_purpose", length = 32)
    private String publicationPurpose;

    @Column(name="publication_state", nullable=false, length=24)
    @Builder.Default
    private String publicationState="VALID";

    /** Stored-byte encoding, separate from the version's logical document hash. */
    @Column(name="content_encoding", nullable=false, length=32)
    @Builder.Default
    private String contentEncoding="IDENTITY";

    @Column(name="logical_size")
    private Long logicalSize;

    /** Stable managed storage root for availability checks; not a user-facing output path. */
    @Column(name="resource_root", columnDefinition="text")
    private String resourceRoot;

    @Column(name="resource_state", nullable=false, length=24)
    @Builder.Default
    private String resourceState="UNKNOWN";

    @Column(name="resource_checked_at")
    private java.time.LocalDateTime resourceCheckedAt;

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "storage_node_id", nullable = false)
    private UUID storageNodeId;

    @Column(name = "remote_path", nullable = false, columnDefinition = "text")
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

    /** 完整存储字节 SHA-256；压缩正文的逻辑 hash 位于 AssetContentVersion。 */
    @Column(name = "content_hash", length = 64)
    private String contentHash;
}
