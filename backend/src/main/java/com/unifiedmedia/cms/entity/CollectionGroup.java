package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

/**
 * 收藏版本组 — 一个可整体选择、整理与维护的资源集合（REQ-COLLECTION-01）。
 * 10 卷 PDF 是一组、上下册 EPUB 是另一组、50 章 ZIP 是第三组；
 * 不是每个文件一个版本，也不降级为普通附件。
 */
@Entity
@Table(name = "collection_groups")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CollectionGroup extends BaseTimedEntity {

    @Column(name = "library_id", nullable = false)
    private UUID libraryId;

    /** 可空：保守关联下允许先入库、后成组到作品。 */
    @Column(name = "asset_id")
    private UUID assetId;

    /** 同作品归一身份键（库内），不同版本组可共享 workKey 但永不自动合并。 */
    @Column(name = "work_key", nullable = false, length = 120)
    private String workKey;

    /** 库内唯一的可携带组键，重扫据此幂等，不依赖行 UUID。 */
    @Column(name = "group_key", nullable = false, length = 240)
    private String groupKey;

    /** CHAPTERS / VOLUMES / OMNIBUS / SINGLE。 */
    @Column(name = "organization_mode", nullable = false, length = 24)
    private String organizationMode;

    @Column(nullable = false, length = 500)
    private String title;

    /** 版本特征：上色/修复、水印、质量证据、收录范围等差异原样描述。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "version_traits", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> versionTraits = new HashMap<>();

    /** 来源原词与识别证据，与采用结果分开保存。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_snapshot", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> sourceSnapshot = new HashMap<>();

    /** 已采用的人工/刮削资料；只在本组生效，不跨组跨库传播。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "adopted_metadata", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> adoptedMetadata = new HashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locked_fields", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private List<String> lockedFields = new ArrayList<>();

    @Column(name = "automation_locked", nullable = false)
    @Builder.Default
    private boolean automationLocked = false;

    @Column(name = "metadata_revision", nullable = false)
    @Builder.Default
    private int metadataRevision = 1;

    /** SYNCED / PENDING_SYNC / SYNC_FAILED / CONFLICT。 */
    @Column(name = "sync_state", nullable = false, length = 24)
    private String syncState;

    /** 正式资料清单定位（存储节点内相对/绝对路径，按适配器口径解析）。 */
    @Column(name = "formal_locator", columnDefinition = "text")
    private String formalLocator;

    /**
     * 本组正式资料的固定位置（REQ-LIBRARY-01 2026-11-19 定案）。
     * 未固定时跟随库级当前正式位置；库级位置变更时，既有组在此固定其原位置，
     * 之后读写继续按原位置进行，只有新入库的组才写入新位置。
     * 固定而节点为空表示“本库历史默认的本地正式区”，不随库级默认位置漂移。
     */
    @Column(name = "formal_storage_node_id")
    private UUID formalStorageNodeId;

    @Column(name = "formal_metadata_root", columnDefinition = "text")
    private String formalMetadataRoot;

    @Column(name = "formal_location_pinned", nullable = false)
    @Builder.Default
    private boolean formalLocationPinned = false;

    @Column(name = "cached_manifest_path", columnDefinition = "text")
    private String cachedManifestPath;

    @Column(name = "cached_cover_path", columnDefinition = "text")
    private String cachedCoverPath;

    @Column(name = "manifest_sha256", length = 64)
    private String manifestSha256;

    @Column(name = "last_sync_error", columnDefinition = "text")
    private String lastSyncError;

    /** ACTIVE / PARTIAL（期望项未到齐）。 */
    @Column(nullable = false, length = 24)
    @Builder.Default
    private String status = "ACTIVE";
}
