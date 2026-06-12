package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

@Entity
@Table(name = "external_ids", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"asset_id", "source"})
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
}
