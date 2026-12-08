package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

/**
 * 资源库 — 独立于存储账户与物理目录的管理边界（REQ-LIBRARY-01）。
 * 一个库可登记多个目录；允许的媒体类型与整理/缓存策略在库级继承默认配置。
 */
@Entity
@Table(name = "media_libraries")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MediaLibrary extends BaseTimedEntity {

    @Column(nullable = false, unique = true, length = 200)
    private String name;

    /** 允许入库的媒体业务大类，取值对齐 MediaCategory（BOOK/COMIC/AUDIO/VIDEO...）。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "allowed_media_types", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private List<String> allowedMediaTypes = new ArrayList<>();

    /** 库级配置覆盖项；键见 LibraryEnums.SettingsKeys，未填项回退部署默认。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "settings", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> settings = new HashMap<>();

    /** LONG_TERM / CACHE_ONLY。 */
    @Column(name = "metadata_retention", nullable = false, length = 24)
    private String metadataRetention;

    /** 完整资料的正式位置（仅缓存策略下必须可写且非本地缓存目录）。 */
    @Column(name = "formal_metadata_node_id")
    private UUID formalMetadataNodeId;

    @Column(name = "formal_metadata_root", columnDefinition = "text")
    private String formalMetadataRoot;

    /** 本地资料根：长期策略=正式位置；仅缓存策略=可淘汰缓存。 */
    @Column(name = "local_metadata_root", columnDefinition = "text")
    private String localMetadataRoot;

    /** 持久化优先级顺序（REQ-LIBRARY-01 2026-11-17 定案）：越靠前优先级越高，管理页与整理弹窗共用，新建库追加到末尾。 */
    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    /**
     * 遗留兼容列（REQ-LIBRARY-01 2026-11-17 撤下默认库概念）：默认库星标、设置接口与预选逻辑均已删除，
     * 业务代码不再写入 true；列与 DTO 字段暂保留以免改写历史迁移和既有数据，后续迁移按实际依赖再决定。
     */
    @Column(name = "is_default", nullable = false)
    @Builder.Default
    private Boolean isDefault = false;
}
