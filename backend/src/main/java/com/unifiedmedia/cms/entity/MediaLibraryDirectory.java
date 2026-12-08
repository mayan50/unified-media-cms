package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/**
 * 库目录 — 库与具体存储节点/根定位的登记关系。
 * 角色区分扫描来源、整理正式目标与资料正式位置；扫描范围不等于写入授权。
 */
@Entity
@Table(name = "media_library_directories")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MediaLibraryDirectory extends BaseEntity {

    @Column(name = "library_id", nullable = false)
    private UUID libraryId;

    @Column(name = "storage_node_id", nullable = false)
    private UUID storageNodeId;

    @Column(name = "root_path", nullable = false, columnDefinition = "text")
    private String rootPath;

    /** SOURCE / TARGET / MEDIA_FORMAL。 */
    @Column(nullable = false, length = 24)
    private String role;

    @Column(name = "display_name", nullable = false, length = 200)
    private String displayName;
}
