package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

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
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrashFile {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /**
     * 待删文件所在存储节点。
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "storage_node_id", nullable = false, foreignKey = @ForeignKey(name = "fk_trash_storage_node"))
    private StorageNode storageNode;

    /**
     * 待删除的物理文件绝对路径。
     */
    @Column(name = "file_path", nullable = false, length = 1024)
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
     * 状态：PENDING（待删除）、DELETED（已删除）。
     */
    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @PrePersist
    protected void onCreate() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
