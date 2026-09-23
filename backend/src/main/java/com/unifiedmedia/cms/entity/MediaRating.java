package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "media_ratings",
       uniqueConstraints = @UniqueConstraint(columnNames = {"asset_id", "source_platform"}))
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MediaRating extends BaseTimedEntity {

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "source_platform", nullable = false, length = 50)
    private String sourcePlatform;

    @Column(name = "rating_value", nullable = false, precision = 4, scale = 2)
    private BigDecimal ratingValue;

    @Column(name = "max_value", nullable = false, precision = 4, scale = 1)
    @Builder.Default
    private BigDecimal maxValue = new BigDecimal("10.0");

    @Column(name = "rating_count")
    @Builder.Default
    private Long ratingCount = 0L;
}
