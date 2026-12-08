package com.unifiedmedia.cms.pipeline.core;

/**
 * 资产组装需要人工裁决（PLUGIN-01C.1 第四节）— 领域控制流异常，不是节点失败。
 * <p>
 * {@link AssetAssemblerNode} 在 {@link AssetAssembler} 返回
 * PENDING_ARBITRATION 时抛出：Orchestrator 捕获后将该节点 Attempt 记为
 * PENDING_ARBITRATION（绝非 SUCCESS），Task 的 resume checkpoint 不推进 ——
 * 裁决完成后 resume 必然<b>重新执行 AssetAssembler</b>（锁定通过
 * CFG_MANUAL_LOCK_LISTS 注入，候选经 EnrichmentResult/候选重放保持一致）。
 * <p>
 * 载荷为 {@link AssetAssemblyOutcome.AssetArbitrationBatch}（脱敏安全摘要）；
 * 持久化由执行层（LifecycleManager）负责，节点本身不写库。
 */
public final class AssetArbitrationRequiredException extends RuntimeException {

    private final AssetAssemblyOutcome.AssetArbitrationBatch batch;

    public AssetArbitrationRequiredException(AssetAssemblyOutcome.AssetArbitrationBatch batch) {
        super("资产组装需要人工裁决: " + batch.requests().size() + " 个槽位待裁决");
        this.batch = java.util.Objects.requireNonNull(batch, "batch 不能为 null");
    }

    public AssetAssemblyOutcome.AssetArbitrationBatch getBatch() {
        return batch;
    }

    @Override
    public String toString() {
        // 不回显候选摘要内容
        return "AssetArbitrationRequiredException{slots=" + batch.requests().size() + "}";
    }
}
