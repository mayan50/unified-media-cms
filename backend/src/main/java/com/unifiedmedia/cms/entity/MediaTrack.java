package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "media_tracks")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MediaTrack {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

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

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
    }
}
