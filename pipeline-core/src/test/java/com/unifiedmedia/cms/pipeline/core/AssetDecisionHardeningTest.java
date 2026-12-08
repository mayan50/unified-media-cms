package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-01B.1 收口回归矩阵（任务书第九节 24 项 + 2.1/2.2 反例测试）。
 * <p>
 * 覆盖：100-Task 批量、裁决 ID 唯一、多槽位汇总、allowNone、槽位错配、
 * 人工锁定、精确 ID 候选冲突、可靠度排序、阈值/margin adjustedScore 边界、
 * 多值 AUTO_ACCEPTED/WARN/FAILED、candidateId 重复规则、输入不可变、确定性。
 */
class AssetDecisionHardeningTest {

    private static final MediaSourceReference REF =
            MediaSourceReference.parse("https://img.example.com/c/1.jpg");

    private static AssetDecisionEngine.AssetSelectionPolicy policy(double threshold, double margin,
            AssetDecisionEngine.InvalidCandidatePolicy invalidPolicy) {
        return new AssetDecisionEngine.AssetSelectionPolicy(threshold, margin,
                AssetDecisionEngine.MissingPolicy.WARN, invalidPolicy, Map.of());
    }

    private static AssetDecisionEngine.AssetSelectionPolicy policy(double threshold, double margin) {
        return policy(threshold, margin, AssetDecisionEngine.InvalidCandidatePolicy.DISCARD);
    }

    private static MediaArtifactCandidate cand(String id, String source, double score,
                                               AssetDecisionEngine.AssetSlot slot) {
        return MediaArtifactCandidate.valid(id, MediaCategory.IMAGE, MediaFormat.JPG,
                slot.role(), slot.slotKey(), source, REF, score);
    }

    private static AssetDecisionEngine.AssetSlot coverSlot() {
        return new AssetDecisionEngine.AssetSlot("cover",
                AssetRoleRef.standard(AssetRole.COVER), PortCardinality.OPTIONAL_ONE, false);
    }

    private static AssetDecisionEngine.AssetSlot requiredCoverSlot() {
        return new AssetDecisionEngine.AssetSlot("cover",
                AssetRoleRef.standard(AssetRole.COVER), PortCardinality.ONE, true);
    }

    private static AssetDecisionEngine.AssetSlot illustrationSlot() {
        return new AssetDecisionEngine.AssetSlot("illustration",
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.MANY, false);
    }

    private static MediaArtifactCandidate withEvidenceId(String id, String source, double score,
                                                         AssetDecisionEngine.AssetSlot slot,
                                                         String expectedId, double reliability) {
        return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG,
                slot.role(), slot.slotKey(), source, expectedId, REF, score,
                List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of(expectedId),
                        CandidateEvidence.EvidenceValue.of(expectedId), reliability)),
                null, null, null, Map.of(), false, null);
    }

    // ==================== 1. 100 Task：90 自动 / 10 裁决 ====================

    @Test
    @DisplayName("回归1: 100 Task → 90 自动 10 裁决，计数精确")
    void regression1_hundredTasksCounts() {
        List<AssetDecisionEngine.TaskSlotRequest> tasks = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            tasks.add(new AssetDecisionEngine.TaskSlotRequest("t-auto-" + i, List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("c-" + i, "s", 0.9, coverSlot())), policy(0.6, 0.2), null))));
        }
        for (int i = 0; i < 10; i++) {
            tasks.add(new AssetDecisionEngine.TaskSlotRequest("t-conflict-" + i, List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("x-" + i, "s", 0.8, coverSlot()),
                                    cand("y-" + i, "t", 0.8, coverSlot())),
                            policy(0.6, 0.2), null))));
        }
        var batch = AssetDecisionEngine.decideBatch(tasks);
        assertEquals(100, batch.taskDecisions().size());
        assertEquals(90, batch.autoSelectedCount());
        assertEquals(10, batch.manualRequiredCount());
        assertEquals(0, batch.failedCount());
        assertEquals(90, batch.totalAutoCompleted());
    }

    // ==================== 2. 10 个裁决请求 ID 全唯一 ====================

    @Test
    @DisplayName("回归2: 10 个裁决 decisionId 全唯一且稳定")
    void regression2_tenUniqueDecisionIds() {
        List<AssetDecisionEngine.TaskSlotRequest> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(new AssetDecisionEngine.TaskSlotRequest("t-" + i, List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("x-" + i, "s", 0.8, coverSlot()),
                                    cand("y-" + i, "t", 0.8, coverSlot())),
                            policy(0.6, 0.2), null))));
        }
        var batch = AssetDecisionEngine.decideBatch(tasks);
        var ids = batch.taskDecisions().stream()
                .map(t -> t.slotDecisions().get(0).manualRequest().decisionId())
                .toList();
        assertEquals(10, ids.size());
        assertEquals(10, ids.stream().distinct().count(), "全部唯一");
        // 稳定性：再次运行相同输入得到相同 ID
        var rerun = AssetDecisionEngine.decideBatch(tasks);
        var ids2 = rerun.taskDecisions().stream()
                .map(t -> t.slotDecisions().get(0).manualRequest().decisionId())
                .toList();
        assertEquals(ids, ids2);
        // 不含明文 correlationKey
        for (String id : ids) {
            assertFalse(id.contains("t-"), "decisionId 不暴露明文 taskKey: " + id);
            assertTrue(id.startsWith("dec-"));
        }
    }

    // ==================== 3. 同一 Task 两个歧义槽位一次汇总 ====================

    @Test
    @DisplayName("回归3: 同一 Task 两个歧义槽位 → 单 TaskDecision 汇总 2 个裁决")
    void regression3_twoSlotsOneTask() {
        var backdropSlot = new AssetDecisionEngine.AssetSlot("backdrop",
                AssetRoleRef.standard(AssetRole.BACKDROP), PortCardinality.OPTIONAL_ONE, false);
        var task = new AssetDecisionEngine.TaskSlotRequest("t", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(),
                        List.of(cand("a", "s", 0.8, coverSlot()), cand("b", "t", 0.8, coverSlot())),
                        policy(0.6, 0.2), null),
                new AssetDecisionEngine.SlotRequest(backdropSlot,
                        List.of(cand("c", "s", 0.7, backdropSlot), cand("d", "t", 0.7, backdropSlot)),
                        policy(0.6, 0.2), null)));
        var batch = AssetDecisionEngine.decideBatch(List.of(task));
        assertEquals(1, batch.taskDecisions().size());
        assertEquals(2, batch.taskDecisions().get(0).slotDecisions().size());
        assertEquals(2, batch.manualRequiredCount());
        // 两个 decisionId 不同（同 Task 不同 slot）
        var req1 = batch.taskDecisions().get(0).slotDecisions().get(0).manualRequest();
        var req2 = batch.taskDecisions().get(0).slotDecisions().get(1).manualRequest();
        assertNotEquals(req1.decisionId(), req2.decisionId());
    }

    // ==================== 4/5. allowNone 规则 ====================

    @Test
    @DisplayName("回归4: 可选封面冲突 → allowNone=true")
    void regression4_optionalCoverAllowsNone() {
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(cand("a", "s", 0.8, coverSlot()), cand("b", "t", 0.8, coverSlot())),
                policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        assertTrue(d.manualRequest().allowNone());
        assertFalse(d.manualRequest().required());
    }

    @Test
    @DisplayName("回归5: 必需封面冲突 → allowNone=false")
    void regression5_requiredCoverForbidsNone() {
        var d = AssetDecisionEngine.decideSingleValue(requiredCoverSlot(),
                List.of(cand("a", "s", 0.8, requiredCoverSlot()),
                        cand("b", "t", 0.8, requiredCoverSlot())),
                policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        assertFalse(d.manualRequest().allowNone());
        assertTrue(d.manualRequest().required());
    }

    @Test
    @DisplayName("2.5: ManualDecisionRequest allowNone 与 required 永不矛盾（canonical 校验）")
    void allowNoneContradictionRejected() {
        var summaries = List.of(new AssetDecisionEngine.ManualDecisionRequest.CandidateSummary(
                "a", "s", null, MediaCategory.IMAGE, MediaFormat.JPG, "cover", "cover",
                null, 0.8, 0.8, REF.toDisplayString(), null, null));
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.ManualDecisionRequest(
                "dec-1", "t", "cover", AssetRoleRef.standard(AssetRole.COVER),
                AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT,
                summaries, true, true, PortCardinality.ONE, "a", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.ManualDecisionRequest(
                "dec-1", "t", "cover", AssetRoleRef.standard(AssetRole.COVER),
                AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT,
                summaries, false, false, PortCardinality.ONE, "a", List.of()));
    }

    @Test
    @DisplayName("2.5: AssetSlot required 与 cardinality 的非空语义必须一致")
    void slotCardinalityAndRequiredMustAgree() {
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSlot(
                "cover", AssetRoleRef.standard(AssetRole.COVER), PortCardinality.ONE, false));
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSlot(
                "illustration", AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.MANY, true));
        assertDoesNotThrow(() -> new AssetDecisionEngine.AssetSlot(
                "cover", AssetRoleRef.standard(AssetRole.COVER), PortCardinality.OPTIONAL_ONE, false));
        assertDoesNotThrow(() -> new AssetDecisionEngine.AssetSlot(
                "illustration", AssetRoleRef.standard(AssetRole.ILLUSTRATION),
                PortCardinality.NON_EMPTY_MANY, true));
    }

    // ==================== 6. 单一合法候选自动选择 ====================

    @Test
    @DisplayName("回归6: 单一合法候选 → AUTO_SELECTED")
    void regression6_singleValidCandidate() {
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(cand("only", "s", 0.6, coverSlot())), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE, d.reasonCode());
    }

    // ==================== 7/8. role/slot 错配 ====================

    @Test
    @DisplayName("回归7: 单一候选 role 不匹配（COVER 槽位收到 ILLUSTRATION）→ 不选择")
    void regression7_roleMismatchRejected() {
        var illCandidate = MediaArtifactCandidate.valid("ill", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), "cover", "s", REF, 0.9);
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(illCandidate), policy(0.6, 0.2), null, "t");
        // 错配视为非法候选 → 被丢弃 → 无候选 → WARN（missingPolicy）
        assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        assertNull(d.selected());
    }

    @Test
    @DisplayName("回归8: 单一候选 slot 不匹配 → 不选择")
    void regression8_slotMismatchRejected() {
        var otherSlotCandidate = MediaArtifactCandidate.valid("c", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.COVER), "backdrop", "s", REF, 0.9);
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(otherSlotCandidate), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        assertNull(d.selected());
    }

    @Test
    @DisplayName("2.3: 多值槽位 role/slot 错配同样进入非法路径")
    void multiValueMismatchRejected() {
        var coverCandidate = MediaArtifactCandidate.valid("c", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.COVER), "illustration", "s", REF, 0.9);
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                List.of(coverCandidate), policy(0.6, 0.2), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        assertTrue(d.accepted().isEmpty());
    }

    // ==================== 9/10. 人工锁定 ====================

    @Test
    @DisplayName("回归9: 人工锁定合法候选 → 成功")
    void regression9_manualLockValid() {
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(cand("a", "s", 0.9, coverSlot()), cand("b", "t", 0.95, coverSlot())),
                policy(0.6, 0.2), "a", "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals("a", d.selected().candidateId());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.MANUAL_LOCK, d.reasonCode());
    }

    @Test
    @DisplayName("回归10: 人工锁定跨槽位候选 → 失效，走正常决策")
    void regression10_manualLockCrossSlotIgnored() {
        // 锁定的是 backdrop 槽位的候选 ID —— cover 槽位中不存在 → 锁定失效
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(cand("a", "s", 0.9, coverSlot()), cand("b", "t", 0.99, coverSlot())),
                policy(0.6, 0.2), "backdrop-candidate", "t");
        // 锁定失效 → 正常判定；margin 0.99-0.90=0.09 < 0.2 → 人工（绝不引用跨槽位候选）
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        assertNull(d.selected());
    }

    // ==================== 11. 两个精确 ID 候选冲突 ====================

    @Test
    @DisplayName("2.2/回归11: 两个不同候选都带精确证据 → 不武断选择，进人工")
    void regression11_twoExactCandidatesConflict() {
        var a = withEvidenceId("exact-a", "jjwxc", 0.9, coverSlot(), "12345", 1.0);
        var b = withEvidenceId("exact-b", "douban", 0.95, coverSlot(), "12345", 1.0);
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(a, b), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT, d.reasonCode());
    }

    @Test
    @DisplayName("2.2: 两个同内容精确候选仍是两个来源主张 → 必须人工裁决")
    void twoExactCandidatesSameContentStillConflict() {
        var b = new MediaArtifactCandidate("exact-b", MediaCategory.IMAGE, MediaFormat.JPG,
                coverSlot().role(), "cover", "jjwxc", "12345", REF, 0.9,
                List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("12345"),
                        CandidateEvidence.EvidenceValue.of("12345"), 1.0)),
                "deadbeefdeadbeef", null, null, Map.of(), false, null);
        var aWithSameHash = new MediaArtifactCandidate("exact-a", MediaCategory.IMAGE, MediaFormat.JPG,
                coverSlot().role(), "cover", "jjwxc", "12345", REF, 0.9,
                List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("12345"),
                        CandidateEvidence.EvidenceValue.of("12345"), 1.0)),
                "deadbeefdeadbeef", null, null, Map.of(), false, null);
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(aWithSameHash, b), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT, d.reasonCode());
    }

    @Test
    @DisplayName("2.2: 唯一精确候选 → 自动选择")
    void singleExactCandidateAutoSelected() {
        var a = withEvidenceId("exact-a", "jjwxc", 0.1, coverSlot(), "12345", 1.0);
        var b = cand("other", "douban", 0.9, coverSlot());
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(a, b), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals("exact-a", d.selected().candidateId());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.STRONG_EVIDENCE_ID_EXACT, d.reasonCode());
    }

    @Test
    @DisplayName("2.2: 唯一精确候选但来源 reliability=0 → 不得绕过禁用策略")
    void singleExactCandidateZeroReliabilityBlocked() {
        var policyDisabledSource = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("jjwxc", 0.0));
        var a = withEvidenceId("exact-a", "jjwxc", 0.1, coverSlot(), "12345", 1.0);
        var b = cand("other", "douban", 0.65, coverSlot());
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(a, b), policyDisabledSource, null, "t");
        // 强证据不绕过禁用来源：回落普通判定 —— a 调整分 0，b 调整分 0.65 达阈值但仅 1 候选差值不适用？
        // b 唯一非零分候选；a 调整分 0 → margin 足够 → b 自动选择（绝不是 a）
        if (d.status() == AssetDecisionEngine.DecisionStatus.AUTO_SELECTED) {
            assertNotEquals("exact-a", d.selected().candidateId(),
                    "reliability=0 的来源不得凭强证据当选");
            assertNotEquals(AssetDecisionEngine.SlotDecision.ReasonCode.STRONG_EVIDENCE_ID_EXACT, d.reasonCode());
        } else {
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        }
    }

    @Test
    @DisplayName("2.2: 精确证据自身 reliability=0 不构成强证据")
    void exactEvidenceWithZeroReliabilityIsNotStrong() {
        var a = withEvidenceId("exact-a", "jjwxc", 0.1, coverSlot(), "12345", 0.0);
        var b = cand("other", "douban", 0.9, coverSlot());
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(a, b), policy(0.6, 0.2), null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals("other", d.selected().candidateId());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.THRESHOLD_AND_MARGIN, d.reasonCode());
    }

    @Test
    @DisplayName("2.2: 精确证据不绕过槽位校验（精确候选 slot 错配 → 非法）")
    void exactEvidenceNotBypassSlotCheck() {
        var wrongSlot = MediaArtifactCandidate.valid("exact-wrong", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), "backdrop", "s", REF, 0.9);
        var withExact = new MediaArtifactCandidate("exact-wrong", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), "backdrop", "s", "999", REF, 0.9,
                List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("999"),
                        CandidateEvidence.EvidenceValue.of("999"), 1.0)),
                null, null, null, Map.of(), false, null);
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(withExact), policy(0.6, 0.2), null, "t");
        // slot 错配 → 非法 → 丢弃 → 无候选 → WARN
        assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        assertNull(d.selected());
    }

    // ==================== 12-15. adjustedScore 边界 ====================

    @Test
    @DisplayName("2.1 反例: 高原始分×低可靠度不得当选（A: 0.95×0.1 vs B: 0.20×1.0）")
    void regression12_reliabilityChangesRanking() {
        var disablePolicy = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,
                Map.of("flaky", 0.1));
        var a = cand("a-flaky", "flaky", 0.95, coverSlot());
        var b = cand("b-solid", "solid", 0.20, coverSlot());
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                List.of(a, b), disablePolicy, null, "t");
        // A adjusted = 0.095 < 阈值 0.6；B adjusted = 0.20 < 0.6 → 双双不达阈值 → 人工
        // 无论结果，A 绝不因原始分当选
        if (d.status() == AssetDecisionEngine.DecisionStatus.AUTO_SELECTED) {
            assertEquals("b-solid", d.selected().candidateId(),
                    "排序必须由 B 领先（A adjusted=0.095 < B 0.20）");
        } else {
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
            // 摘要中 adjustedScore 必须反映调整：A 的 adjusted < B 的 adjusted
            var req = d.manualRequest();
            var aSummary = req.candidateSummaries().stream()
                    .filter(s -> s.candidateId().equals("a-flaky")).findFirst().orElseThrow();
            var bSummary = req.candidateSummaries().stream()
                    .filter(s -> s.candidateId().equals("b-solid")).findFirst().orElseThrow();
            assertTrue(bSummary.adjustedScore() > aSummary.adjustedScore(),
                    "调整分排序：B(" + bSummary.adjustedScore() + ") > A(" + aSummary.adjustedScore() + ")");
            assertTrue(aSummary.baseScore() > bSummary.baseScore(),
                    "原始分仍保留区分展示：A base > B base");
        }
    }

    @Test
    @DisplayName("回归13: adjustedScore 未达阈值 → 不自动（原始分达阈值也不行）")
    void regression13_adjustedBelowThresholdNoAuto() {
        var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("flaky", 0.5));
        var a = cand("a", "flaky", 0.9, coverSlot());   // adjusted 0.45 < 0.6
        var b = cand("b", "flaky", 0.4, coverSlot());   // adjusted 0.20
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(a, b), p, null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
    }

    @Test
    @DisplayName("回归14: adjustedScore 恰好达阈值 → 自动")
    void regression14_adjustedExactlyAtThreshold() {
        var p = new AssetDecisionEngine.AssetSelectionPolicy(0.45, 0.1,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("flaky", 0.5));
        var a = cand("a", "flaky", 0.9, coverSlot());   // adjusted 0.45 == threshold 0.45
        var b = cand("b", "flaky", 0.2, coverSlot());   // adjusted 0.10; margin 0.35 ≥ 0.1
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(a, b), p, null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals("a", d.selected().candidateId());
    }

    @Test
    @DisplayName("回归15: adjusted margin 恰好达边界 → 自动")
    void regression15_adjustedMarginExactBoundary() {
        var p = new AssetDecisionEngine.AssetSelectionPolicy(0.4, 0.15,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("flaky", 0.5));
        var a = cand("a", "flaky", 0.9, coverSlot());   // adjusted 0.45
        var b = cand("b", "t", 0.6, coverSlot());       // adjusted 0.60 > a?! — 需让 b 调整后低 0.15
        // 改为：b 不在 flaky 表 → adjusted 0.6 > 0.45 → b 是第一。margin=0.15 满足 → b 当选
        var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(a, b), p, null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        assertEquals("b", d.selected().candidateId());
        // margin 边界：a 调整后 0.45，第二候选改 0.30（差 0.15 恰好达边界）
        var b2 = cand("b2", "t", 0.30, coverSlot());
        var d2 = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(a, b2), p, null, "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d2.status());
        assertEquals("a", d2.selected().candidateId());
    }

    // ==================== 16-21. 多值状态精确区分 ====================

    private static MediaArtifactCandidate ill(String id, String hash, Integer order) {
        return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "epub-parser",
                null, MediaSourceReference.parse("sandbox://t1/" + id + ".jpg"), 0.9,
                List.of(), hash, id + ".jpg", order, Map.of(), false, null);
    }

    @Test
    @DisplayName("回归16: 30 张合法插图 → AUTO_ACCEPTED（非 WARN）")
    void regression16_thirtyIllustrationsAutoAccepted() {
        List<MediaArtifactCandidate> cands = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            cands.add(ill(String.format("img-%02d", i), String.format("%08x", i + 1), i));
        }
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(), cands, policy(0.6, 0.2), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_ACCEPTED, d.status());
        assertEquals(30, d.accepted().size());
        assertNull(d.manualRequest());
    }

    @Test
    @DisplayName("回归17: 30 张含重复 → 仍 AUTO_ACCEPTED")
    void regression17_duplicatesStillAutoAccepted() {
        List<MediaArtifactCandidate> cands = new ArrayList<>();
        for (int i = 0; i < 28; i++) {
            cands.add(ill(String.format("img-%02d", i), String.format("%08x", i + 1), i));
        }
        cands.add(ill("img-dup-0", "00000001", 100));
        cands.add(ill("img-dup-1", "00000002", 101));
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(), cands, policy(0.6, 0.2), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_ACCEPTED, d.status());
        assertEquals(28, d.accepted().size());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.AUTO_ACCEPTED_WITH_DEDUP, d.reasonCode());
    }

    @Test
    @DisplayName("回归18: 含非法项 + DISCARD → AUTO_ACCEPTED（静默丢弃）")
    void regression18_discardStaysAutoAccepted() {
        var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
        var good = ill("good", "aaaa1111", 0);
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                List.of(bad, good), policy(0.6, 0.2, AssetDecisionEngine.InvalidCandidatePolicy.DISCARD), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_ACCEPTED, d.status());
        assertEquals(1, d.accepted().size());
    }

    @Test
    @DisplayName("回归19: 含非法项 + DISCARD_WITH_WARN → WARN")
    void regression19_discardWithWarn() {
        var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
        var good = ill("good", "aaaa1111", 0);
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                List.of(bad, good),
                policy(0.6, 0.2, AssetDecisionEngine.InvalidCandidatePolicy.DISCARD_WITH_WARN), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        assertEquals(1, d.accepted().size());
        assertNotNull(d.detail());
        assertTrue(d.detail().contains("1"));
    }

    @Test
    @DisplayName("回归20: 含非法项 + FAIL → FAILED")
    void regression20_failPolicy() {
        var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
        var good = ill("good", "aaaa1111", 0);
        var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                List.of(bad, good),
                policy(0.6, 0.2, AssetDecisionEngine.InvalidCandidatePolicy.FAIL), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, d.status());
    }

    @Test
    @DisplayName("回归21: 必需 MANY 空集合 → FAILED")
    void regression21_requiredManyEmptyFails() {
        var requiredIll = new AssetDecisionEngine.AssetSlot("illustration",
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.NON_EMPTY_MANY, true);
        var d = AssetDecisionEngine.decideMultiValue(requiredIll, List.of(),
                policy(0.6, 0.2, AssetDecisionEngine.InvalidCandidatePolicy.DISCARD), "t");
        assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, d.status());
        assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.NO_VALID_CANDIDATE, d.reasonCode());
    }

    // ==================== 22. candidateId 重复规则 ====================

    @Test
    @DisplayName("回归22: candidateId 重复（内容相同/不同）→ 受控异常，不能靠排序掩盖")
    void regression22_duplicateCandidateIds() {
        // 内容不同、ID 相同 → AssetDecisionInputException
        var a1 = cand("same-id", "s", 0.9, coverSlot());
        var a2 = cand("same-id", "t", 0.4, coverSlot());
        assertThrows(AssetDecisionEngine.AssetDecisionInputException.class,
                () -> AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(a1, a2),
                        policy(0.6, 0.2), null, "t"));
        // 批量中 → 该 Task 单一 FAILED
        var task = new AssetDecisionEngine.TaskSlotRequest("t", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(), List.of(a1, a2),
                        policy(0.6, 0.2), null)));
        var batch = AssetDecisionEngine.decideBatch(List.of(task));
        assertEquals(1, batch.taskDecisions().get(0).slotDecisions().size());
        assertEquals(AssetDecisionEngine.DecisionStatus.FAILED,
                batch.taskDecisions().get(0).slotDecisions().get(0).status());
        assertEquals(1, batch.failedCount());
    }

    // ==================== 23/24. 输入不可变 + 确定性 ====================

    @Test
    @DisplayName("回归23: 输入集合与对象不被修改")
    void regression23_inputNotModified() {
        var candidates = new ArrayList<>(List.of(
                cand("a", "s", 0.9, coverSlot()), cand("b", "t", 0.4, coverSlot())));
        int sizeBefore = candidates.size();
        AssetDecisionEngine.decideSingleValue(coverSlot(), candidates, policy(0.6, 0.2), null, "t");
        assertEquals(sizeBefore, candidates.size());
        assertEquals("a", candidates.get(0).candidateId());
    }

    @Test
    @DisplayName("回归24: 相同输入产生完全相同输出")
    void regression24_deterministic() {
        var task = new AssetDecisionEngine.TaskSlotRequest("t", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(),
                        List.of(cand("a", "s", 0.9, coverSlot()),
                                cand("b", "t", 0.95, coverSlot()),
                                cand("c", "u", 0.95, coverSlot())),
                        policy(0.6, 0.2), null)));
        var r1 = AssetDecisionEngine.decideBatch(List.of(task));
        var r2 = AssetDecisionEngine.decideBatch(List.of(task));
        assertEquals(r1, r2);
    }

    // ==================== 2.2 反例：idExact 相等验证 ====================

    @Test
    @DisplayName("2.2: expected != actual 拒绝构造 ID_EXACT_MATCH")
    void idExactMismatchRejected() {
        assertThrows(IllegalArgumentException.class, () -> CandidateEvidence.idExact(
                CandidateEvidence.EvidenceValue.of("123"),
                CandidateEvidence.EvidenceValue.of("456"), 1.0));
        // 显式表达不匹配 → ID_MISMATCH，分数 0
        var mismatch = CandidateEvidence.idMismatch(
                CandidateEvidence.EvidenceValue.of("123"),
                CandidateEvidence.EvidenceValue.of("456"), 1.0);
        assertEquals(CandidateEvidence.ReasonCode.ID_MISMATCH, mismatch.reasonCode());
        assertEquals(0.0, mismatch.matchStrength());
    }

    @Test
    @DisplayName("2.2: 大小写/首尾空格规范化明确（trim + 小写）并测试")
    void idExactNormalizationExplicit() {
        // 规范化规则：String → trim + toLowerCase（唯一实现于 EvidenceValue.normalized）
        var e = CandidateEvidence.idExact(
                CandidateEvidence.EvidenceValue.of("  ABC123  "),
                CandidateEvidence.EvidenceValue.of("abc123"), 1.0);
        assertEquals(CandidateEvidence.ReasonCode.ID_EXACT_MATCH, e.reasonCode());
    }

    @Test
    @DisplayName("2.2: null/空白 ID 拒绝精确匹配")
    void blankIdRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CandidateEvidence.EvidenceValue.of("   "));
    }

    // ==================== 八：受控异常 vs 程序错误 ====================

    @Test
    @DisplayName("八: 受控输入错误只失败当前 Task；汇总计数精确")
    void controlledErrorIsolatedAndCounted() {
        var bad = new AssetDecisionEngine.TaskSlotRequest("t-bad", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(),
                        List.of(cand("dup", "s", 0.9, coverSlot()), cand("dup", "t", 0.4, coverSlot())),
                        policy(0.6, 0.2), null)));
        var ok = new AssetDecisionEngine.TaskSlotRequest("t-ok", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(),
                        List.of(cand("a", "s", 0.9, coverSlot())), policy(0.6, 0.2), null)));
        var batch = AssetDecisionEngine.decideBatch(List.of(bad, ok));
        assertEquals(1, batch.autoSelectedCount());
        assertEquals(1, batch.failedCount());
        assertEquals(0, batch.manualRequiredCount());
        assertEquals(2, batch.taskDecisions().size());
    }

    @Test
    @DisplayName("八: 重复 Task correlation key 在批量入口受控拒绝")
    void duplicateTaskCorrelationKeyRejected() {
        var request = new AssetDecisionEngine.TaskSlotRequest("same-task", List.of(
                new AssetDecisionEngine.SlotRequest(coverSlot(),
                        List.of(cand("a", "s", 0.9, coverSlot())), policy(0.6, 0.2), null)));
        assertThrows(AssetDecisionEngine.AssetDecisionInputException.class,
                () -> AssetDecisionEngine.decideBatch(List.of(request, request)));
    }

    // ==================== 七：结果模型不变量 ====================

    @Test
    @DisplayName("七: SlotDecision 不变量（AUTO_SELECTED 形态错误拒绝）")
    void slotDecisionInvariants() {
        var c = cand("a", "s", 0.9, coverSlot());
        // AUTO_SELECTED + null selected → 拒绝
        assertThrows(NullPointerException.class, () -> new AssetDecisionEngine.SlotDecision(
                AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, "cover",
                AssetRoleRef.standard(AssetRole.COVER), null, List.of(), null,
                AssetDecisionEngine.SlotDecision.ReasonCode.MANUAL_LOCK, null));
        // AUTO_SELECTED + manualRequest → 拒绝
        var summary = new AssetDecisionEngine.ManualDecisionRequest.CandidateSummary(
                "a", "s", null, MediaCategory.IMAGE, MediaFormat.JPG, "cover", "cover",
                null, 0.9, 0.9, REF.toDisplayString(), null, null);
        var req = new AssetDecisionEngine.ManualDecisionRequest(
                AssetDecisionEngine.stableDecisionId("t", "cover"), "t", "cover",
                AssetRoleRef.standard(AssetRole.COVER),
                AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT,
                List.of(summary), true, false, PortCardinality.ONE, "a", List.of());
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.SlotDecision(
                AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, "cover",
                AssetRoleRef.standard(AssetRole.COVER), c, List.of(c), req,
                AssetDecisionEngine.SlotDecision.ReasonCode.MANUAL_LOCK, null));
        // AUTO_ACCEPTED + 空 accepted → 拒绝
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.SlotDecision(
                AssetDecisionEngine.DecisionStatus.AUTO_ACCEPTED, "cover",
                AssetRoleRef.standard(AssetRole.COVER), null, List.of(), null,
                AssetDecisionEngine.SlotDecision.ReasonCode.AUTO_ACCEPTED, null));
        // SKIPPED 携带 selected → 拒绝
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.SlotDecision(
                AssetDecisionEngine.DecisionStatus.SKIPPED, "cover",
                AssetRoleRef.standard(AssetRole.COVER), c, List.of(), null,
                AssetDecisionEngine.SlotDecision.ReasonCode.NO_CANDIDATES, null));
        // BatchDecisionResult 伪造计数 → 拒绝
        var task = new AssetDecisionEngine.TaskDecision("t", List.of(
                AssetDecisionEngine.SlotDecision.autoSelected("cover",
                        AssetRoleRef.standard(AssetRole.COVER), c,
                        AssetDecisionEngine.SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE)));
        assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.BatchDecisionResult(
                List.of(task), 5, 0, 0, 0, 0, 0));
        // 正确工厂 → 通过
        var ok = AssetDecisionEngine.BatchDecisionResult.of(List.of(task));
        assertEquals(1, ok.autoSelectedCount());
        assertEquals(1, ok.totalAutoCompleted());

        var wrongSlot = cand("wrong", "s", 0.9,
                new AssetDecisionEngine.AssetSlot("backdrop",
                        AssetRoleRef.standard(AssetRole.COVER), PortCardinality.OPTIONAL_ONE, false));
        assertThrows(IllegalArgumentException.class,
                () -> AssetDecisionEngine.SlotDecision.autoSelected("cover",
                        AssetRoleRef.standard(AssetRole.COVER), wrongSlot,
                        AssetDecisionEngine.SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE));
        assertThrows(IllegalArgumentException.class,
                () -> new AssetDecisionEngine.SlotDecision(
                        AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, "cover",
                        AssetRoleRef.standard(AssetRole.COVER), c, List.of(c), null,
                        AssetDecisionEngine.SlotDecision.ReasonCode.NO_CANDIDATES, null));
    }
}
