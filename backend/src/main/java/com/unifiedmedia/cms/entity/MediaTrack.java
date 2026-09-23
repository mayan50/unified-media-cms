package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.util.UUID;

@Entity
@Table(name = "media_tracks")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class MediaTrack extends BaseEntity {

    @Column(name = "asset_id", nullable = false)
    private UUID assetId;

    @Column(name = "track_index", nullable = false)
    private Integer trackIndex;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(name = "start_time_ms")
    @Builder.Default
    private Long startTimeMs = 0L;

    @Column(name = "duration_ms")
    @Builder.Default
    private Long durationMs = 0L;

    @Column(name = "stream_size")
    @Builder.Default
    private Long streamSize = 0L;
}
