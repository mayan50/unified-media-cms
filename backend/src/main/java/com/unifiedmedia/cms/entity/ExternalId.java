package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "external_ids", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"asset_id", "source", "identifier"})
})
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class ExternalId extends BaseEntity {

    @Column(name = "asset_id")
    private UUID assetId;

    @Column(nullable = false, length = 50)
    private String source;

    @Column(nullable = false, length = 100)
    private String identifier;

    private String url;

    /**
     * 版本/发行属性扩展（jsonb）。
     * <p>
     * 不同 source 的 metadata 结构不同：
     * <ul>
     *   <li>isbn → { "format": "平装", "printFormat": "纸质", "price": "38.00", "publisher": "...", "language": "zh", "pages": 302 }</li>
     *   <li>jjwxc → { "format": "网络连载", "completionStatus": "completed", "wordCount": 1200000 }</li>
     * </ul>
     * 同一作品可以有多个 ISBN（平装/精装/电子版），每个 ISBN 的 metadata 独立存储。
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", columnDefinition = "jsonb")
    @Builder.Default
    private Map<String, Object> metadata = new HashMap<>();
}
