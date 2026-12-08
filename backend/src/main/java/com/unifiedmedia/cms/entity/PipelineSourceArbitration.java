package com.unifiedmedia.cms.entity;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * PLUGIN-03B 五：来源级裁决持久化状态机 — 显式、类型化，取代
 * {@code task.manualOverride} 的"跳过全部 scraper"含义。
 *
 * <ul>
 *   <li>{@code PENDING} — 该来源待裁决（当前待裁决 sourceId）；</li>
 *   <li>{@code RESOLVED} — 已人工解决（/scrape/apply 同事务记录），resume 跳过；</li>
 *   <li>{@code SKIPPED} — 显式跳过该来源（skip API）。</li>
 * </ul>
 * skip-all 不按行表达：Task.sourceArbitrationMode = SKIP_ALL（显式枚举，不靠空值猜测）。
 */
@Entity
@Table(name = "pipeline_source_arbitrations")
@org.hibernate.annotations.SQLRestriction("input_retired = false")
@Data
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineSourceArbitration extends BaseTimedEntity {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RESOLVED = "RESOLVED";
    public static final String STATUS_SKIPPED = "SKIPPED";

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    /** 裁决发生时归属的 Run（恢复激活后可追溯；创建时可为空） */
    @Column(name = "run_id")
    private UUID runId;

    /** 来源标识（如 "jjwxc" / "douban"；未知 sourceId 一律 fail closed） */
    @Column(name = "source_id", nullable = false, length = 64)
    private String sourceId;

    @Column(nullable = false, length = 16)
    private String status;

    /** 安全摘要（脱敏边界之后；绝不持久化凭据/完整远程 URL/绝对路径/原始响应正文） */
    @Column(name = "safe_summary", length = 500)
    private String safeSummary;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;
}
