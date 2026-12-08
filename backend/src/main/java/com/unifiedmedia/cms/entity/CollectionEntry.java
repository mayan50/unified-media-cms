package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

/**
 * 组内有序条目 — 章/卷/册/集。
 * 保存可靠顺序与已知收录范围；卷册范围不机械推定，上下册可作为条目保留。
 */
@Entity
@Table(name = "collection_entries")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CollectionEntry extends BaseTimedEntity {

    @Column(name = "group_id", nullable = false)
    private UUID groupId;

    /** 组内稳定来源键（相对路径/编号口径），重扫幂等依据之一。 */
    @Column(name = "source_key", nullable = false, length = 240)
    private String sourceKey;

    @Column(name = "display_name", nullable = false, length = 500)
    private String displayName;

    @Column(nullable = false)
    private int position;

    /** 已知收录范围，如 {"from":1,"to":5}；未知留空，不臆造。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "coverage", columnDefinition = "jsonb")
    private Map<String, Object> coverage;

    /** 条目级差异（局部水印/质量等）。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "traits", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> traits = new HashMap<>();

    /** 确有独立出版身份的条目可持独立出版资料；否则为空。 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "publication_metadata", columnDefinition = "jsonb")
    private Map<String, Object> publicationMetadata;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locked_fields", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private List<String> lockedFields = new ArrayList<>();
}
