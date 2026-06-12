package com.unifiedmedia.cms.entity;

import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

@Entity
@Table(name = "asset_creators", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"asset_id", "creator_id", "role"})
})
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class AssetCreator extends BaseEntity {

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "creator_id", nullable = false)
    private UUID creatorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 32, nullable = false)
    @Builder.Default
    private CreatorRole role = CreatorRole.AUTHOR;
}
