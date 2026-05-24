package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "media_ratings",
       uniqueConstraints = @UniqueConstraint(columnNames = {"asset_id", "source_platform"}))
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MediaRating {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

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

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        if (updatedAt == null) updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() { updatedAt = LocalDateTime.now(); }
}
