package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

@Entity
@Table(name = "asset_attachments", indexes = {
        @Index(name = "idx_attachment_asset_role", columnList = "asset_id, attachment_role")
})
@Getter
@Setter
@EqualsAndHashCode(callSuper = true, exclude = {"asset", "storageNode"})
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AssetAttachment extends BaseEntity {
    @Column(name = "content_hash", length = 64)
    private String contentHash;

    /**
     * 所属资产。
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "asset_id", nullable = false, foreignKey = @ForeignKey(name = "fk_attachment_asset"))
    private Asset asset;

    /**
     * 存储节点。
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "storage_node_id", nullable = false, foreignKey = @ForeignKey(name = "fk_attachment_storage_node"))
    private StorageNode storageNode;

    /**
     * 附件UI职责：COVER, BACKDROP, SUBTITLE, TRAILER 等。
     */
    @Column(name = "attachment_role", nullable = false, length = 50)
    private String attachmentRole;

    /**
     * 显示用文件名（如"封面.jpg"），独立于 relative_path。
     */
    @Column(name = "file_name", nullable = false, length = 255)
    private String fileName;

    /**
     * 明确资源地址：LOCAL 绝对路径、WEBDAV 服务入口内路径、S3 完整对象 key。
     */
    @Column(name = "relative_path", nullable = false, columnDefinition = "text")
    private String relativePath;

    /**
     * 互斥锁：同一 asset_id + role 下只能有一个 TRUE。
     */
    @Column(name = "is_primary", nullable = false)
    @Builder.Default
    private Boolean isPrimary = false;

    /**
     * 物理文件 MIME 类型。
     */
    @Column(name = "mime_type", length = 128)
    private String mimeType;

    /** Explicit provenance, never inferred from filename or sandbox scheme. */
    @Column(name = "generated_cover", nullable = false)
    @Builder.Default
    private Boolean generatedCover = false;

    @Column(name="generated_cover_layout",length=64)
    private String generatedCoverLayout;
    @Column(name="generated_cover_palette",length=64)
    private String generatedCoverPalette;
    @Column(name="generated_cover_background_id")
    private java.util.UUID generatedCoverBackgroundId;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name="generated_cover_recipe",columnDefinition="jsonb")
    private com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe generatedCoverRecipe;

    /**
     * 物理文件大小（字节）。
     */
    @Column(name = "file_size")
    private Long fileSize;

    /**
     * 如果是刮削来的，记录第三方原始外链（仅做历史记录防腐）。
     */
    @Column(name = "source_url", length = 512)
    private String sourceUrl;

    /**
     * 附件语种标记（如 zh-CN, en-US），与 languages 表的 code 对应。
     * 仅字幕、音轨类附件使用，其他角色为 null。
     */
    @Column(name = "language", length = 16)
    private String language;

    /**
     * 运行时生成 VFS URI，不持久化。
     * 格式: {providerType}://{nodeId}/{relativePath}
     * providerType 统一转小写（如 LOCAL → local），保证协议名一致性。
     */
    @Transient
    public String getVfsUri() {
        if (storageNode == null || relativePath == null) return null;
        String providerType = storageNode.getProviderType();
        String nodeId = storageNode.getId().toString();
        return providerType.toLowerCase() + "://" + nodeId + "/" + relativePath;
    }
}
