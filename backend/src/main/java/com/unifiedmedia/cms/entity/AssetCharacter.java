package com.unifiedmedia.cms.entity;

import com.unifiedmedia.cms.enums.CharacterType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "asset_characters", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"asset_id", "character_name", "character_type"})
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetCharacter {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "character_name", nullable = false, length = 255)
    private String characterName;

    @Column(name = "avatar_url", length = 512)
    private String avatarUrl;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "character_type", nullable = false, length = 50)
    private CharacterType characterType;

    @Column(name = "real_creator_id")
    private UUID realCreatorId;

    @Column(name = "source", length = 50)
    private String source;

    @Column(name = "sort_order")
    @Builder.Default
    private Integer sortOrder = 0;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
