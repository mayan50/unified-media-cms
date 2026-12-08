package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.*;

/** 逐文件扫描记账：未变化文件 SKIPPED_UNCHANGED，失败保留现场可重试，不批量标缺失。 */
@Entity
@Table(name = "library_scan_items")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LibraryScanItem extends BaseTimedEntity {

    @Column(name = "job_id", nullable = false)
    private UUID jobId;

    @Column(name = "relative_path", nullable = false, columnDefinition = "text")
    private String relativePath;

    @Column(name = "content_sha256", length = 64)
    private String contentSha256;

    /** PENDING / PROCESSED / SKIPPED_UNCHANGED / FAILED / CANCELLED。 */
    @Column(nullable = false, length = 24)
    private String state;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "outcome", columnDefinition = "jsonb", nullable = false)
    @Builder.Default
    private Map<String, Object> outcome = new HashMap<>();

    @Column(columnDefinition = "text")
    private String error;

    @Column(nullable = false)
    @Builder.Default
    private int attempts = 0;
}
