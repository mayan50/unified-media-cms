package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 任务级最终资产组装清单（PLUGIN-01C）— AssetAssembler 的权威输出。
 * <p>
 * 不可变值对象，与 Spring/JPA/PF4J/数据库对象完全解耦：
 * <ul>
 *   <li>{@code primaryArtifactSlot}：主文件/正文产物槽位（可空 —— 纯元数据任务无主文件）；</li>
 *   <li>{@code entries}：全部已定案槽位（ONE 槽位最多一个条目由 {@link ResolvedAssetEntry} 保证）；</li>
 *   <li>{@code pendingDecisionIds}：未解决的必要裁决 ID（非空时整体不得发布）；</li>
 *   <li>{@code metadataSummary}：最终元数据的字段级安全摘要（仅字段名 → 截断字符串）；</li>
 *   <li>{@code taskCorrelationKey}：与 Task/Run 的稳定关联（不直接含敏感 URL）。</li>
 * </ul>
 * {@code hasPendingArbitration()} 为发布屏障判定的唯一事实源。
 * toString 不输出原始 URL/凭据。
 */
public record ResolvedAssetManifest(
        UUID runId,
        UUID taskId,
        String taskCorrelationKey,
        String primaryArtifactSlot,
        List<ResolvedAssetEntry> entries,
        List<String> pendingDecisionIds,
        Map<String, String> metadataSummary,
        MediaSourceReference primarySourceDisplay
) {

    public ResolvedAssetManifest {
        Objects.requireNonNull(runId, "runId 不能为 null");
        Objects.requireNonNull(taskId, "taskId 不能为 null");
        Objects.requireNonNull(taskCorrelationKey, "taskCorrelationKey 不能为 null");
        if (taskCorrelationKey.isBlank()) {
            throw new IllegalArgumentException("taskCorrelationKey 不能为空白");
        }
        entries = entries == null ? List.of() : List.copyOf(entries);
        pendingDecisionIds = pendingDecisionIds == null ? List.of() : List.copyOf(pendingDecisionIds);
        // 防御性复制 + 禁 null 元素
        for (ResolvedAssetEntry e : entries) {
            Objects.requireNonNull(e, "entries 条目不能为 null");
        }
        for (String id : pendingDecisionIds) {
            Objects.requireNonNull(id, "pendingDecisionIds 条目不能为 null");
        }
        // 同一 ONE 槽位不得出现多个条目
        Map<String, Integer> slotCount = new LinkedHashMap<>();
        for (ResolvedAssetEntry e : entries) {
            slotCount.merge(e.slotKey(), 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : slotCount.entrySet()) {
            if (e.getValue() > 1) {
                throw new IllegalArgumentException("槽位 " + e.getKey() + " 出现 " + e.getValue()
                        + " 个条目（ONE 槽位必须唯一）");
            }
        }
        metadataSummary = sanitizeMetadata(metadataSummary);
    }

    private static Map<String, String> sanitizeMetadata(Map<String, String> input) {
        if (input == null || input.isEmpty()) return Map.of();
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : input.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isBlank() || key.length() > 64) {
                throw new IllegalArgumentException("metadataSummary 键非法");
            }
            String value = e.getValue();
            if (value != null && value.length() > 256) {
                value = value.substring(0, 255) + "…";
            }
            copy.put(key, value);
        }
        return Map.copyOf(copy);
    }

    /** 是否还有未解决的必要裁决（发布屏障判定）。 */
    public boolean hasPendingArbitration() {
        return !pendingDecisionIds.isEmpty();
    }

    /** 主文件条目（可空）。 */
    public java.util.Optional<ResolvedAssetEntry> primaryEntry() {
        if (primaryArtifactSlot == null) return java.util.Optional.empty();
        return entries.stream()
                .filter(e -> e.slotKey().equals(primaryArtifactSlot))
                .findFirst();
    }

    /** 安全 toString：不含 URL/凭据。 */
    @Override
    public String toString() {
        return "ResolvedAssetManifest{run=" + runId + ", task=" + taskId
                + ", slots=" + entries.size() + ", pending=" + pendingDecisionIds.size()
                + ", metadata=" + metadataSummary.size() + "}";
    }

    /** 构建器（防御性复制入口）。 */
    public static Builder builder(UUID runId, UUID taskId, String taskCorrelationKey) {
        return new Builder(runId, taskId, taskCorrelationKey);
    }

    public static final class Builder {
        private final UUID runId;
        private final UUID taskId;
        private final String taskCorrelationKey;
        private String primaryArtifactSlot;
        private final List<ResolvedAssetEntry> entries = new ArrayList<>();
        private final List<String> pendingDecisionIds = new ArrayList<>();
        private final Map<String, String> metadataSummary = new LinkedHashMap<>();
        private MediaSourceReference primarySourceDisplay;

        private Builder(UUID runId, UUID taskId, String taskCorrelationKey) {
            this.runId = runId;
            this.taskId = taskId;
            this.taskCorrelationKey = taskCorrelationKey;
        }

        public Builder primaryArtifactSlot(String slot) {
            this.primaryArtifactSlot = slot;
            return this;
        }

        public Builder addEntry(ResolvedAssetEntry entry) {
            this.entries.add(Objects.requireNonNull(entry));
            return this;
        }

        public Builder addPendingDecision(String decisionId) {
            this.pendingDecisionIds.add(Objects.requireNonNull(decisionId));
            return this;
        }

        public Builder metadata(String key, String value) {
            this.metadataSummary.put(key, value);
            return this;
        }

        public Builder primarySourceDisplay(MediaSourceReference ref) {
            this.primarySourceDisplay = ref;
            return this;
        }

        public ResolvedAssetManifest build() {
            return new ResolvedAssetManifest(runId, taskId, taskCorrelationKey, primaryArtifactSlot,
                    List.copyOf(entries), List.copyOf(pendingDecisionIds),
                    Map.copyOf(metadataSummary), primarySourceDisplay);
        }
    }
}
