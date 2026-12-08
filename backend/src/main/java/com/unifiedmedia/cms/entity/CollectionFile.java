package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

/**
 * 收藏文件归属 — 把物理文件（asset_files 行）挂到组与有序条目上。
 * 一条目可多文件、一文件可覆盖多条目（entry 可空的合订场景）；
 * 物理定位、hash、节点仍由 AssetFile 唯一持有，本表不另造地址系统。
 */
@Entity
@Table(name = "collection_files")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CollectionFile extends BaseEntity {

    @Column(name = "group_id", nullable = false)
    private UUID groupId;

    @Column(name = "entry_id")
    private UUID entryId;

    /** 一份物理文件在全库只能有一个正式收藏归属，避免重名双登记。 */
    @Column(name = "asset_file_id", nullable = false, unique = true)
    private UUID assetFileId;

    /** FORMAL_MEDIA / DERIVED / CACHE_COPY。 */
    @Column(name = "file_role", nullable = false, length = 24)
    private String fileRole;

    @Column(nullable = false)
    @Builder.Default
    private int position = 0;

    @Column(name = "coverage_note", columnDefinition = "text")
    private String coverageNote;

    @Column(name = "content_sha256", nullable = false, length = 64)
    private String contentSha256;
}
