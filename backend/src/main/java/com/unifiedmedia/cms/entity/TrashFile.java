package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;

/**
 * 垃圾桶文件表 — 异步 GC 机制。
 * <p>
 * 迁移完成后源文件入此表，task 标记 COMPLETED。
 * 物理删除由定时 GC 或紧急 GC 异步执行，不因删除失败回滚迁移事务。
 */
@Entity
@Table(name = "trash_files", indexes = {
        @Index(name = "idx_trash_node_status", columnList = "storage_node_id, status")
})
@Getter
@Setter
@EqualsAndHashCode(callSuper = true, exclude = "storageNode")
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class TrashFile extends BaseEntity {
    /**
     * 登记解除（字节保留）：版本显式删除后，本版本对受管归档的发布登记被释放。
     * 清单恢复把它与 PENDING/DELETED 一样视为显式删除权威，拒绝旧清单重新挂账；
     * 定时回收的 keyset 只选 PENDING，RELEASED 行永不驱动物理删除，原格式 COPY/MOVE 字节默认保留。
     */
    public static final String STATUS_RELEASED = "RELEASED";

    @Column(name="publication_owner_asset_id")
    private java.util.UUID publicationOwnerAssetId;
    @Column(name="publication_owner_version_id")
    private java.util.UUID publicationOwnerVersionId;
    @Column(name="publication_role", length=64)
    private String publicationRole;

    @Column(name = "move_target_node_id")
    private java.util.UUID moveTargetNodeId;

    @Column(name = "move_target_path", columnDefinition = "text")
    private String moveTargetPath;

    @Column(name = "publication_locator_confirmed", nullable = false)
    private boolean publicationLocatorConfirmed;

    @Column(name = "expected_content_hash", length = 64)
    private String expectedContentHash;

    @Column(name = "cleanup_source_revision", columnDefinition = "text")
    private String cleanupSourceRevision;

    /** Canonical parent plus portable file name, used only to recognize a missing archive during restore. */
    @Column(name = "restore_path", columnDefinition = "text")
    private String restorePath;

    /**
     * 待删文件所在存储节点。
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "storage_node_id", nullable = false, foreignKey = @ForeignKey(name = "fk_trash_storage_node"))
    private StorageNode storageNode;

    /**
     * 待删除的物理文件绝对路径。
     */
    @Column(name = "file_path", nullable = false, columnDefinition = "text")
    private String filePath;

    /**
     * 文件大小（字节），用于统计可释放空间。
     */
    @Column(name = "file_size")
    private Long fileSize;

    /**
     * 来源标识：MIGRATION（迁移产生）、ORPHAN_CLEANUP（孤儿文件）等。
     */
    @Column(nullable = false, length = 50)
    private String source;

    /**
     * 状态：PENDING（待物理回收）、DELETED（已物理删除）、RELEASED（登记解除但字节保留）。
     */
    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;
}
