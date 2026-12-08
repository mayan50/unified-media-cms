package com.unifiedmedia.cms.pipeline.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 通用资产组装器（PLUGIN-01C）— 显式资产闭环的核心，与 Spring/JPA/PF4J 无关。
 * <p>
 * 职责（全部纯函数，无网络/文件/来源插件依赖）：
 * <ol>
 *   <li>合并元数据 patch（MANY 输入，按注入稳定顺序）；</li>
 *   <li>按 {@link AssetSlot} 对候选分组（候选自声明 slot+role）；</li>
 *   <li>调用 {@link AssetDecisionEngine} 自动决策（单候选也过阈值/可靠度）；</li>
 *   <li>自动接纳明确候选 → {@link ResolvedAssetManifest}；</li>
 *   <li>汇总<b>全部</b>待人工槽位 → {@link AssetArbitrationBatch}（一次展示）；</li>
 *   <li>DISCARD 候选完全不进入 manifest/摘要/可观察结果。</li>
 * </ol>
 * 不含 JJWXC/Douban/TXT/EPUB 特例；槽位定义由调用方（图配置）给出。
 */
public final class AssetAssembler {

    private AssetAssembler() {
    }

    /** 一次组装的输入（不可变快照）。 */
    public record AssemblyInput(
            String taskCorrelationKey,
            /** 元数据 patch 摘要（字段 → 值；已由 EnrichmentResult 合并语义收口） */
            Map<String, String> metadataFields,
            /** 全部候选（可来自多个上游节点；跨上游重复 candidateId → 受控失败） */
            List<MediaArtifactCandidate> candidates,
            /** 槽位定义（slotKey → 槽位）；候选 slot 不在定义中 → 错配非法候选 */
            Map<String, AssetDecisionEngine.AssetSlot> slots,
            /** 各槽位策略（slotKey → 策略；缺失用 defaults） */
            Map<String, AssetDecisionEngine.AssetSelectionPolicy> policies,
            /** 各槽位人工锁定（slotKey → candidateId；可空） */
            Map<String, String> manualLocks,
            /** 主文件槽位 key（可空 = 无主文件） */
            String primarySlotKey
    ) {
        public AssemblyInput {
            Objects.requireNonNull(taskCorrelationKey, "taskCorrelationKey 不能为 null");
            if (taskCorrelationKey.isBlank()) {
                throw new IllegalArgumentException("taskCorrelationKey 不能为空白");
            }
            metadataFields = metadataFields == null ? Map.of() : Map.copyOf(metadataFields);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            slots = slots == null ? Map.of() : Map.copyOf(slots);
            policies = policies == null ? Map.of() : Map.copyOf(policies);
            manualLocks = manualLocks == null ? Map.of() : Map.copyOf(manualLocks);
            // 跨上游 candidateId 唯一性（在组装入口统一把关，防排序掩盖）
            Set<String> seen = new LinkedHashSet<>();
            for (MediaArtifactCandidate c : candidates) {
                if (!seen.add(c.candidateId())) {
                    throw new AssetDecisionEngine.AssetDecisionInputException(
                            "跨上游 candidateId 重复: " + c.candidateId());
                }
            }
        }
    }

    /**
     * 执行组装：返回 RESOLVED（全定案）/ PENDING_ARBITRATION（有待裁决）/ FAILED 三态。
     * 相同输入 → 相同输出（decisionId 由 AssetDecisionEngine.stableDecisionId 保证）。
     */
    public static AssetAssemblyOutcome assemble(AssemblyInput input) {
        Objects.requireNonNull(input, "input 不能为 null");

        // 槽位顺序稳定：按 slotKey 字典序决策，输出顺序确定
        List<String> slotKeys = new ArrayList<>(input.slots().keySet());
        slotKeys.sort(Comparator.naturalOrder());

        // PLUGIN-01C.2：候选引用未定义槽位 → 受控失败（绝不静默忽略 ——
        // 静默忽略会让主文件候选凭空消失，发布产物残缺却仍 SUCCESS）
        for (MediaArtifactCandidate c : input.candidates()) {
            if (!input.slots().containsKey(c.slot())) {
                throw new AssetDecisionEngine.AssetDecisionInputException(
                        "候选 " + c.candidateId() + " 引用未定义槽位: " + c.slot());
            }
        }

        List<ResolvedAssetEntry> resolvedEntries = new ArrayList<>();
        List<AssetDecisionEngine.ManualDecisionRequest> pendingRequests = new ArrayList<>();

        for (String slotKey : slotKeys) {
            AssetDecisionEngine.AssetSlot slot = input.slots().get(slotKey);
            // 本槽位候选（candidate.slot 与槽位一致性由决策引擎校验）
            List<MediaArtifactCandidate> slotCandidates = input.candidates().stream()
                    .filter(c -> c.slot().equals(slotKey))
                    .toList();
            AssetDecisionEngine.AssetSelectionPolicy policy = input.policies()
                    .getOrDefault(slotKey, AssetDecisionEngine.AssetSelectionPolicy.defaults());
            String manualLock = input.manualLocks().get(slotKey);

            AssetDecisionEngine.SlotDecision decision = slot.isMultiValue()
                    ? AssetDecisionEngine.decideMultiValue(slot, slotCandidates, policy,
                    input.taskCorrelationKey())
                    : AssetDecisionEngine.decideSingleValue(slot, slotCandidates, policy,
                    manualLock, input.taskCorrelationKey());

            switch (decision.status()) {
                case AUTO_SELECTED, AUTO_ACCEPTED -> resolvedEntries.add(toEntry(slot, decision, input.primarySlotKey()));
                case MANUAL_SELECTION_REQUIRED -> pendingRequests.add(decision.manualRequest());
                case WARN -> {
                    // WARN（DISCARD_WITH_WARN/missingPolicy=WARN）：接受合法部分并保留警示，
                    // 但 discarded 候选不可观察 —— 不进入 entries/摘要
                    if (decision.accepted().isEmpty()) {
                        // 无产出且可选 → 记录为缺失（不出现在 manifest）
                        // 无产出且必需 → 由下方校验失败
                    } else {
                        resolvedEntries.add(toEntry(slot, decision, input.primarySlotKey()));
                    }
                }
                case SKIPPED -> {
                    // 可选槽位无候选：正常跳过，不产出条目
                }
                case FAILED -> {
                    return AssetAssemblyOutcome.failed(
                            decision.reasonCode() == AssetDecisionEngine.SlotDecision.ReasonCode.INVALID_CANDIDATE
                                    ? AssetAssemblyOutcome.FailureReason.INVALID_CANDIDATE_FAIL_POLICY
                                    : AssetAssemblyOutcome.FailureReason.REQUIRED_SLOT_EMPTY);
                }
            }
        }

        // 必需槽位缺失 → 整体失败（屏障：不能发布不完整资产）
        for (String slotKey : slotKeys) {
            AssetDecisionEngine.AssetSlot slot = input.slots().get(slotKey);
            boolean resolved = resolvedEntries.stream().anyMatch(e -> e.slotKey().equals(slotKey));
            if (slot.required() && !resolved) {
                return AssetAssemblyOutcome.failed(AssetAssemblyOutcome.FailureReason.REQUIRED_SLOT_EMPTY);
            }
        }

        if (!pendingRequests.isEmpty()) {
            return AssetAssemblyOutcome.pendingArbitration(
                    AssetAssemblyOutcome.AssetArbitrationBatch.of(
                            input.taskCorrelationKey(), pendingRequests));
        }

        return AssetAssemblyOutcome.resolved(buildManifest(input, resolvedEntries, null, null));
    }

    /** 节点层入口：带真实 runId/taskId。 */
    public static AssetAssemblyOutcome assemble(AssemblyInput input, java.util.UUID runId,
                                                java.util.UUID taskId) {
        Objects.requireNonNull(runId, "runId 不能为 null");
        Objects.requireNonNull(taskId, "taskId 不能为 null");
        AssetAssemblyOutcome outcome = assemble(input);
        if (outcome.status() == AssetAssemblyOutcome.AssemblyStatus.RESOLVED) {
            return AssetAssemblyOutcome.resolved(
                    buildManifest(input, manifestEntries(outcome), runId, taskId));
        }
        return outcome;
    }

    @SuppressWarnings("unchecked")
    private static List<ResolvedAssetEntry> manifestEntries(AssetAssemblyOutcome outcome) {
        return outcome.manifest().entries();
    }

    private static ResolvedAssetManifest buildManifest(AssemblyInput input,
                                                       List<ResolvedAssetEntry> entries,
                                                       java.util.UUID runId,
                                                       java.util.UUID taskId) {
        ResolvedAssetManifest.Builder builder = ResolvedAssetManifest.builder(
                runId == null ? stubId() : runId,
                taskId == null ? stubId() : taskId,
                input.taskCorrelationKey());
        builder.primaryArtifactSlot(input.primarySlotKey());
        entries.forEach(builder::addEntry);
        input.metadataFields.forEach(builder::metadata);
        return builder.build();
    }

    private static java.util.UUID stubId() {
        // 纯内核签名兼容：assemble(input) 复用节点层校验；UUID 仅占位且不出现在 RESOLVED 外部路径
        return new java.util.UUID(0L, 0L);
    }

    /** SlotDecision → ResolvedAssetEntry（DISCARD 候选已被引擎排除，不进入）。 */
    private static ResolvedAssetEntry toEntry(AssetDecisionEngine.AssetSlot slot,
                                              AssetDecisionEngine.SlotDecision decision) {
        return toEntry(slot, decision, null);
    }

    private static ResolvedAssetEntry toEntry(AssetDecisionEngine.AssetSlot slot,
                                              AssetDecisionEngine.SlotDecision decision,
                                              String mainSlotKey) {
        List<MediaArtifactCandidate> accepted = decision.accepted();
        if (accepted.isEmpty() && decision.selected() != null) {
            accepted = List.of(decision.selected());
        }
        List<String> ids = accepted.stream().map(MediaArtifactCandidate::candidateId).toList();
        MediaArtifactCandidate first = accepted.get(0);
        ResolvedAssetEntry.SelectionReason reason = switch (decision.reasonCode()) {
            case MANUAL_LOCK -> ResolvedAssetEntry.SelectionReason.MANUAL_LOCK;
            case SINGLE_VALID_CANDIDATE -> ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE;
            case STRONG_EVIDENCE_ID_EXACT -> ResolvedAssetEntry.SelectionReason.AUTO_STRONG_EVIDENCE;
            case THRESHOLD_AND_MARGIN -> ResolvedAssetEntry.SelectionReason.AUTO_THRESHOLD_MARGIN;
            case AUTO_ACCEPTED, AUTO_ACCEPTED_WITH_DEDUP, AUTO_ACCEPTED_WITH_WARNINGS ->
                    ResolvedAssetEntry.SelectionReason.AUTO_MULTI_ACCEPTED;
            default -> ResolvedAssetEntry.SelectionReason.AUTO_THRESHOLD_MARGIN;
        };
        // PLUGIN-01C.2：主产物判定不再依赖来源 scheme（沙盒候选也可是主产物）——
        // 槽位是否主发布产物由 AssemblyInput.primarySlotKey 显式表达。
        boolean main = slot.slotKey().equals(mainSlotKey)
                || first.role().toPersistedRole().map(AssetRole::isMainFile).orElse(false);
        return new ResolvedAssetEntry(slot.slotKey(), slot.role(), slot.cardinality(),
                ids, first.sourceReference().toDisplayString(), first.source(),
                first.mediaFormat(), first.logicalName(), reason, main);
    }
}
