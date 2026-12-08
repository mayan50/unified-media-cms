package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 资料修订记账 — 数据库修订与正式资料文件按同一 revision 协调。
 * PENDING 行即"最小持久待同步项"：存在未确认写回时，缓存清理必须跳过本组。
 */
@Entity
@Table(name = "collection_metadata_revisions")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CollectionMetadataRevision extends BaseEntity {

    @Column(name = "group_id", nullable = false)
    private java.util.UUID groupId;

    @Column(nullable = false)
    private int revision;

    /** PENDING / SYNCED / FAILED。 */
    @Column(nullable = false, length = 24)
    private String state;

    @Column(name = "manifest_sha256", length = 64)
    private String manifestSha256;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    @Column(name = "synced_at")
    private LocalDateTime syncedAt;
}
