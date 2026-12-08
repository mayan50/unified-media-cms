package com.unifiedmedia.cms.pipeline.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 单槽位最终资产（PLUGIN-01C）— 组装清单中一个槽位的定案内容。
 * <p>
 * 不可变值对象；{@code sourceReferenceDisplay} 必须是 {@link MediaSourceReference#toDisplayString()}
 * 脱敏形态（绝不含完整 URL/query/凭据）；{@code selectionReason} 用受控枚举。
 *
 * @param slotKey               槽位标识（如 "cover"、"illustration"）
 * @param role                  资产角色引用
 * @param cardinality           槽位基数
 * @param candidateIds          最终采纳的候选 ID 列表（ONE 槽位恰好 1 个；多值 ≥1）
 * @param sourceReferenceDisplay 脱敏来源展示（如 "https://img.example.com/…"）
 * @param source                来源提供方标识
 * @param mediaFormat           物理格式（可 UNKNOWN）
 * @param logicalName           逻辑文件名（可空）
 * @param selectionReason       选择原因（受控枚举）
 * @param mainArtifact          是否主文件/正文产物
 */
public record ResolvedAssetEntry(
        String slotKey,
        AssetRoleRef role,
        PortCardinality cardinality,
        List<String> candidateIds,
        String sourceReferenceDisplay,
        String source,
        MediaFormat mediaFormat,
        String logicalName,
        SelectionReason selectionReason,
        boolean mainArtifact
) {

    /** 选择原因（受控枚举 — 不用自由字符串）。 */
    public enum SelectionReason {
        AUTO_SINGLE_CANDIDATE,
        AUTO_THRESHOLD_MARGIN,
        AUTO_STRONG_EVIDENCE,
        AUTO_MULTI_ACCEPTED,
        MANUAL_LOCK,
        MANUAL_ARBITRATION
    }

    public ResolvedAssetEntry {
        Objects.requireNonNull(slotKey, "slotKey 不能为 null");
        Objects.requireNonNull(role, "role 不能为 null");
        Objects.requireNonNull(cardinality, "cardinality 不能为 null");
        Objects.requireNonNull(selectionReason, "selectionReason 不能为 null");
        if (slotKey.isBlank()) {
            throw new IllegalArgumentException("slotKey 不能为空白");
        }
        candidateIds = candidateIds == null ? List.of() : List.copyOf(candidateIds);
        if (candidateIds.isEmpty()) {
            throw new IllegalArgumentException("最终资产条目必须至少含一个候选 ID");
        }
        if (!cardinality.allowsMultiple() && candidateIds.size() != 1) {
            throw new IllegalArgumentException("ONE 槽位 " + slotKey + " 只能含一个最终资产，实际 "
                    + candidateIds.size());
        }
        if (cardinality.requiresAtLeastOne() && candidateIds.isEmpty()) {
            throw new IllegalArgumentException("NON_EMPTY_MANY 槽位 " + slotKey + " 不能为空");
        }
    }

    /** 安全 toString：不输出引用/凭据。 */
    @Override
    public String toString() {
        return "ResolvedAssetEntry{slot=" + slotKey + ", role=" + role + ", cardinality=" + cardinality
                + ", candidates=" + candidateIds.size() + ", source=" + source
                + ", reason=" + selectionReason + ", main=" + mainArtifact + "}";
    }

    /**
     * 按槽位 key 构建只读映射的辅助（供 Manifest 使用，保证键顺序稳定）。
     */
    public static Map<String, ResolvedAssetEntry> toSlotMap(List<ResolvedAssetEntry> entries) {
        Map<String, ResolvedAssetEntry> map = new LinkedHashMap<>();
        for (ResolvedAssetEntry e : entries) {
            map.put(e.slotKey(), e);
        }
        return map;
    }
}
