package com.unifiedmedia.cms.pipeline.core;

import java.util.List;
import java.util.Objects;

/**
 * 资产组装结果（PLUGIN-01C 5.2）— 封闭三态，不用 null/异常/字符串代表业务状态。
 *
 * @param status    组装状态
 * @param manifest  RESOLVED 时的最终清单（其余状态为 null）
 * @param batch     PENDING_ARBITRATION 时的裁决批次（其余状态可为 null）
 * @param failReason FAILED 时的安全失败原因码（其余状态为 null）
 */
public record AssetAssemblyOutcome(
        AssemblyStatus status,
        ResolvedAssetManifest manifest,
        AssetArbitrationBatch batch,
        FailureReason failReason
) {

    public enum AssemblyStatus {
        /** 全部槽位定案，可进入发布规划。 */
        RESOLVED,
        /** 存在必要人工裁决 —— 任务暂停，等待批量裁决。 */
        PENDING_ARBITRATION,
        /** 结构性失败（如必需槽位无合法候选且策略 FAIL）。 */
        FAILED
    }

    /** 安全失败原因码（错误消息不含候选原始引用）。 */
    public enum FailureReason {
        REQUIRED_SLOT_EMPTY,
        INVALID_CANDIDATE_FAIL_POLICY,
        STRUCTURE_INVALID
    }

    public AssetAssemblyOutcome {
        Objects.requireNonNull(status, "status 不能为 null");
        switch (status) {
            case RESOLVED -> {
                Objects.requireNonNull(manifest, "RESOLVED 必须携带 manifest");
                if (manifest.hasPendingArbitration()) {
                    throw new IllegalArgumentException("RESOLVED 的 manifest 不得含待裁决项");
                }
                if (failReason != null) {
                    throw new IllegalArgumentException("RESOLVED 不得携带 failReason");
                }
            }
            case PENDING_ARBITRATION -> {
                Objects.requireNonNull(batch, "PENDING_ARBITRATION 必须携带裁决批次");
                if (batch.requests().isEmpty()) {
                    throw new IllegalArgumentException("PENDING_ARBITRATION 的裁决批次不能为空");
                }
                if (manifest != null || failReason != null) {
                    throw new IllegalArgumentException("PENDING_ARBITRATION 不得携带 manifest/failReason");
                }
            }
            case FAILED -> {
                Objects.requireNonNull(failReason, "FAILED 必须携带 failReason");
                if (manifest != null || batch != null) {
                    throw new IllegalArgumentException("FAILED 不得携带 manifest/batch");
                }
            }
        }
    }

    public static AssetAssemblyOutcome resolved(ResolvedAssetManifest manifest) {
        return new AssetAssemblyOutcome(AssemblyStatus.RESOLVED, manifest, null, null);
    }

    public static AssetAssemblyOutcome pendingArbitration(AssetArbitrationBatch batch) {
        return new AssetAssemblyOutcome(AssemblyStatus.PENDING_ARBITRATION, null, batch, null);
    }

    public static AssetAssemblyOutcome failed(FailureReason reason) {
        return new AssetAssemblyOutcome(AssemblyStatus.FAILED, null, null, reason);
    }

    // ==================== 裁决批次（5.3 版本化安全载荷） ====================

    /**
     * 版本化的批量裁决载荷 — 全部字段为安全摘要：
     * 候选以 {@link AssetDecisionEngine.ManualDecisionRequest}（内含脱敏摘要）表达，
     * 绝不携带完整 {@link MediaSourceReference}、签名 URL、Cookie 或认证头。
     */
    public record AssetArbitrationBatch(
            int schemaVersion,
            String taskCorrelationKey,
            List<AssetDecisionEngine.ManualDecisionRequest> requests
    ) {
        public static final int CURRENT_SCHEMA_VERSION = 1;

        public AssetArbitrationBatch {
            if (schemaVersion != CURRENT_SCHEMA_VERSION) {
                throw new IllegalArgumentException("不支持的裁决批次 schema 版本: " + schemaVersion);
            }
            Objects.requireNonNull(taskCorrelationKey, "taskCorrelationKey 不能为 null");
            if (taskCorrelationKey.isBlank()) {
                throw new IllegalArgumentException("taskCorrelationKey 不能为空白");
            }
            requests = requests == null ? List.of() : List.copyOf(requests);
            for (AssetDecisionEngine.ManualDecisionRequest r : requests) {
                Objects.requireNonNull(r, "requests 条目不能为 null");
            }
        }

        public static AssetArbitrationBatch of(String taskCorrelationKey,
                                               List<AssetDecisionEngine.ManualDecisionRequest> requests) {
            return new AssetArbitrationBatch(CURRENT_SCHEMA_VERSION, taskCorrelationKey, requests);
        }
    }
}
