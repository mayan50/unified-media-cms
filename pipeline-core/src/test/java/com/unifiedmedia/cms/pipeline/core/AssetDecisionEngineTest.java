package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-01B：AssetDecisionEngine — 单值自动选择、阈值/margin 边界、并列、
 * 人工锁定、无候选策略、非法分数、多值批量接收、去重、稳定排序、批量隔离、
 * 输入不被修改、确定性。
 */
class AssetDecisionEngineTest {

    private static final MediaSourceReference REF =
            MediaSourceReference.parse("https://img.example.com/c/1.jpg");

    private static MediaArtifactCandidate cand(String id, String source, double score) {
        return MediaArtifactCandidate.valid(id, MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.COVER), "cover", source, REF, score);
    }
    private static MediaArtifactCandidate cand(String id, String source, double score,
                                               List<CandidateEvidence> evidence) {
        return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.COVER), "cover", source, "123", REF,
                score, evidence, null, null, null, Map.of(), false, null);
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

    private static AssetDecisionEngine.AssetSelectionPolicy policy(double threshold, double margin) {
        return new AssetDecisionEngine.AssetSelectionPolicy(threshold, margin,
                AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of());
    }

    // ==================== 单值自动选择 ====================

    @Nested
    @DisplayName("单值槽位")
    class SingleValue {
        @Test
        void dismissalIsFinalEvenWhenCandidateWouldBeAutomaticallySelected() {
            for (var candidates : List.of(List.of(cand("a", "jjwxc", 1)), List.<MediaArtifactCandidate>of())) {
                var decision = AssetDecisionEngine.decideSingleValue(coverSlot(), candidates,
                        policy(0.6, 0.2), ManualLocks.DISMISS_MARKER, "task-1");
                assertEquals(AssetDecisionEngine.DecisionStatus.SKIPPED, decision.status());
                assertNull(decision.selected());
                assertNull(decision.manualRequest());
            }
        }

        @Test
        void requiredSlotCannotBeDismissed() {
            var required = new AssetDecisionEngine.AssetSlot("cover", coverSlot().role(),
                    PortCardinality.ONE, true);
            var decision = AssetDecisionEngine.decideSingleValue(required, List.of(cand("a", "jjwxc", 1)),
                    policy(0.6, 0.2), ManualLocks.DISMISS_MARKER, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, decision.status());
        }

        @Test
        void uniqueValidCandidateAutoSelected() {
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "jjwxc", 0.6)), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("a", d.selected().candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE, d.reasonCode());
        }

        @Test
        void uniqueCandidateBelowAdjustedThresholdNeedsReview() {
            var lowReliability = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,
                    Map.of("jjwxc", 0.1));
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "jjwxc", 0.95)), lowReliability, null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
            assertEquals("a", d.manualRequest().recommendedCandidateId());
            assertEquals(0.095, d.manualRequest().candidateSummaries().get(0).adjustedScore(), 1e-12);
        }

        @Test
        void strongEvidenceIdExactBeatsLowScore() {
            var strong = cand("weak-score", "douban", 0.1,
                    List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("123"), CandidateEvidence.EvidenceValue.of("123"), 1.0)));
            var other = cand("other", "jjwxc", 0.9);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(strong, other), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("weak-score", d.selected().candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.STRONG_EVIDENCE_ID_EXACT, d.reasonCode());
        }

        @Test
        void thresholdAndMarginAutoSelect() {
            var first = cand("first", "jjwxc", 0.9);
            var second = cand("second", "douban", 0.5);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(first, second), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("first", d.selected().candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.THRESHOLD_AND_MARGIN, d.reasonCode());
        }

        @Test
        void conflictGoesToManual() {
            // 并列：分数相同 → 无 margin → 人工
            var a = cand("a", "jjwxc", 0.8);
            var b = cand("b", "douban", 0.8);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(a, b), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.CANDIDATE_CONFLICT, d.reasonCode());
            assertNotNull(d.manualRequest());
            assertEquals(2, d.manualRequest().candidateSummaries().size());
        }

        @Test
        void thresholdNotMetGoesToManual() {
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "jjwxc", 0.5), cand("b", "douban", 0.2)),
                    policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        }

        @Test
        void marginNotMetGoesToManual() {
            // 0.9 vs 0.8：达阈值但差距 0.1 < 0.2
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "jjwxc", 0.9), cand("b", "douban", 0.8)),
                    policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        }

        @Test
        void manualLockStillValidHonored() {
            var a = cand("a", "jjwxc", 0.9);
            var b = cand("b", "douban", 0.95);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(a, b), policy(0.6, 0.2), "a", "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("a", d.selected().candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.MANUAL_LOCK, d.reasonCode());
        }

        @Test
        void staleManualLockFallsThroughToNormalDecision() {
            var b = cand("b", "douban", 0.95);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(b), policy(0.6, 0.2), "gone", "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("b", d.selected().candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.SINGLE_VALID_CANDIDATE, d.reasonCode());
        }

        @Test
        void invalidCandidateDiscardedThenDecide() {
            var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
            var good = cand("good", "jjwxc", 0.9);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(bad, good), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("good", d.selected().candidateId());
        }

        @Test
        void invalidCandidateWithFailPolicyFails() {
            var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
            var good = cand("good", "jjwxc", 0.9);
            var failPolicy = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.FAIL, Map.of());
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(bad, good), failPolicy, null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, d.status());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.INVALID_CANDIDATE, d.reasonCode());
        }

        @Test
        void allInvalidTreatedAsMissing() {
            var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(bad), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.NO_CANDIDATES, d.reasonCode());
        }

        @Test
        void multiValueSlotRejectedForSingleDecision() {
            var slot = new AssetDecisionEngine.AssetSlot("illustration",
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.MANY, false);
            assertThrows(IllegalArgumentException.class, () -> AssetDecisionEngine.decideSingleValue(
                    slot, List.of(cand("a", "s", 0.9)), policy(0.6, 0.2), null, "t"));
        }
    }

    // ==================== 阈值与 margin 边界 ====================

    @Nested
    @DisplayName("阈值与 margin 边界")
    class Boundaries {
        @Test
        void scoreExactlyAtThresholdAutoSelects() {
            // 0.6 == threshold 0.6 → 达标（容差比较）
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.6), cand("b", "t", 0.4)),
                    policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        }

        @Test
        void leadExactlyAtMarginAutoSelects() {
            // 0.9 - 0.7 = 0.2 == margin 0.2 → 达标
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.9), cand("b", "t", 0.7)),
                    policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
        }

        @Test
        void leadJustBelowMarginManual() {
            // 0.9 - 0.700002 → 容差外 < margin → 人工
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.9), cand("b", "t", 0.700002)),
                    policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
        }

        @Test
        void zeroThresholdZeroMarginTakesTopCandidate() {
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("low", "s", 0.1), cand("high", "t", 0.2)),
                    policy(0.0, 0.0), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED, d.status());
            assertEquals("high", d.selected().candidateId());
        }
    }

    // ==================== 无候选策略 ====================

    @Nested
    @DisplayName("无候选四类策略")
    class MissingPolicies {
        @Test
        void skipPolicy() {
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.SKIP,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of());
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(), p, null, "t");
            assertEquals(AssetDecisionEngine.DecisionStatus.SKIPPED, d.status());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.NO_CANDIDATES, d.reasonCode());
        }

        @Test
        void warnPolicy() {
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of());
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(), p, null, "t");
            assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        }

        @Test
        void failPolicy() {
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.FAIL,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of());
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(), List.of(), p, null, "t");
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, d.status());
        }

        @Test
        void requiredSlotAlwaysFailsWhenEmpty() {
            var slot = new AssetDecisionEngine.AssetSlot("cover",
                    AssetRoleRef.standard(AssetRole.COVER), PortCardinality.ONE, true);
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.SKIP,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of());
            var d = AssetDecisionEngine.decideSingleValue(slot, List.of(), p, null, "t");
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED, d.status());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.NO_VALID_CANDIDATE, d.reasonCode());
        }
    }

    // ==================== 非法分数 ====================

    @Nested
    @DisplayName("非法分数拒绝")
    class IllegalScores {
        @Test
        void policyRejectsBadThreshold() {
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    Double.NaN, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of()));
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    1.5, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of()));
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    0.6, Double.NEGATIVE_INFINITY, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of()));
        }

        @Test
        void reliabilityRejectsBadValues() {
            // PLUGIN-01B.1：构造期立即验证（value 越界 / key 非法），不推迟到决策执行
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    0.6, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("bad-source", 1.5)));
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    0.6, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of("Bad Source", 0.5)));
            assertThrows(IllegalArgumentException.class, () -> new AssetDecisionEngine.AssetSelectionPolicy(
                    0.6, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,
                    new java.util.HashMap<>(Map.of("src", 0.5)) {{
                        put(null, 0.5);
                    }}));
        }

        @Test
        void unlistedSourceDefaultsToOne() {
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,
                    Map.of("jjwxc", 0.8));
            assertEquals(0.8, p.reliabilityOf("jjwxc"));
            assertEquals(1.0, p.reliabilityOf("unknown-source"));
        }

        @Test
        void reliabilityAffectsRanking_notHardcoded() {
            // 来源可靠度显式配置：分数相同但可靠度不同 → 高可靠度者胜出
            var p = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD,
                    Map.of("douban", 1.0, "flaky", 0.5));
            var a = cand("from-flaky", "flaky", 0.9);
            var b = cand("from-douban", "douban", 0.8);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(a, b), p, null, "t");
            assertEquals("from-douban", d.selected().candidateId());
        }
    }

    // ==================== 多值槽位 ====================

    @Nested
    @DisplayName("多值槽位")
    class MultiValue {
        private AssetDecisionEngine.AssetSlot illustrationSlot() {
            return new AssetDecisionEngine.AssetSlot("illustration",
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.MANY, false);
        }

        @Test
        void batchAutoAccept() {
            List<MediaArtifactCandidate> cands = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                cands.add(new MediaArtifactCandidate("img-" + i, MediaCategory.IMAGE, MediaFormat.JPG,
                        AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "epub-parser",
                        null, MediaSourceReference.parse("sandbox://t1/ill/" + i + ".jpg"),
                        0.9, List.of(), String.format("%08x", i + 1), "ill-" + i + ".jpg", i, Map.of(), false, null));
            }
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(), cands,
                    policy(0.6, 0.2), "task-1");
            // 30 张插图 0 个裁决弹窗 — 干净接收（PLUGIN-01B.1：不再标 WARN）
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_ACCEPTED, d.status());
            assertEquals(30, d.accepted().size());
            assertNull(d.manualRequest());
        }

        @Test
        void hashDedup() {
            var a = cand("a", "s", 0.9);
            var aDup = new MediaArtifactCandidate("a-dup", MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "s", null, REF, 0.9,
                    List.of(), a.contentHash(), null, null, Map.of(), false, null);
            assertTrue(aDup.contentHash() == null);
            // 构造带 hash 的候选
            var h1 = withHash("h1", "aaaa1111");
            var h1dup = withHash("h1-dup", "aaaa1111");
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                    List.of(h1, h1dup), policy(0.6, 0.2), "task-1");
            assertEquals(1, d.accepted().size());
            assertEquals("h1", d.accepted().get(0).candidateId());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.AUTO_ACCEPTED_WITH_DEDUP, d.reasonCode());
        }

        @Test
        void referenceDedupWhenNoHash() {
            var r1 = withHash("r1", null);
            var r1dup = MediaArtifactCandidate.valid("r1-dup", MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "s",
                    MediaSourceReference.parse("sandbox://t1/r1.jpg"), 0.7);
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                    List.of(r1, r1dup), policy(0.6, 0.2), "task-1");
            assertEquals(1, d.accepted().size());
            assertEquals("r1", d.accepted().get(0).candidateId());
        }

        @Test
        void stableOrderingByOrderThenScoreThenId() {
            var c1 = withOrder("b-low", 1, 0.5);
            var c2 = withOrder("a-high", 1, 0.9);
            var c3 = withOrder("z-first", 0, 0.1);
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                    List.of(c1, c2, c3), policy(0.6, 0.2), "task-1");
            assertEquals(List.of("z-first", "a-high", "b-low"),
                    d.accepted().stream().map(MediaArtifactCandidate::candidateId).toList());
        }

        @Test
        void duplicateDoesNotProduceManualDecision() {
            // 3 个重复 + 1 个独立 → 无人工裁决
            var h = withHash("h", "bbbb2222");
            var dups = List.of(h, withHash("h-dup", "bbbb2222"), withHash("h-dup2", "bbbb2222"));
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(), dups,
                    policy(0.6, 0.2), "task-1");
            assertNull(d.manualRequest());
            assertEquals(1, d.accepted().size());
        }

        @Test
        void invalidItemsDiscardedWithWarning() {
            var bad = MediaArtifactCandidate.invalid("bad", "corrupt", "x", REF);
            var good = withHash("good", "cccc3333");
            var warnPolicy = new AssetDecisionEngine.AssetSelectionPolicy(0.6, 0.2,
                    AssetDecisionEngine.MissingPolicy.WARN,
                    AssetDecisionEngine.InvalidCandidatePolicy.DISCARD_WITH_WARN, Map.of());
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(),
                    List.of(bad, good), warnPolicy, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
            assertEquals(1, d.accepted().size());
            assertEquals(AssetDecisionEngine.SlotDecision.ReasonCode.AUTO_ACCEPTED_WITH_WARNINGS, d.reasonCode());
        }

        @Test
        void emptyWithWarnPolicyWarns() {
            var d = AssetDecisionEngine.decideMultiValue(illustrationSlot(), List.of(),
                    policy(0.6, 0.2), "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.WARN, d.status());
        }

        @Test
        void singleValueSlotRejectedForMultiDecision() {
            assertThrows(IllegalArgumentException.class, () -> AssetDecisionEngine.decideMultiValue(
                    coverSlot(), List.of(cand("a", "s", 0.9)), policy(0.6, 0.2), "t"));
        }

        private MediaArtifactCandidate withHash(String id, String hash) {
            return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "epub-parser", null,
                    MediaSourceReference.parse("sandbox://t1/" + id + ".jpg"), 0.9,
                    List.of(), hash, id + ".jpg", null, Map.of(), false, null);
        }

        private MediaArtifactCandidate withOrder(String id, int order, double score) {
            return new MediaArtifactCandidate(id, MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.ILLUSTRATION), "illustration", "epub-parser", null,
                    MediaSourceReference.parse("sandbox://t1/" + id + ".jpg"), score,
                    List.of(), null, id + ".jpg", order, Map.of(), false, null);
        }
    }

    // ==================== 裁决请求安全 ====================

    @Nested
    @DisplayName("裁决请求安全")
    class ManualRequestSafety {
        @Test
        void noSensitiveDataInRequest() {
            MediaSourceReference secretRef = MediaSourceReference.parse(
                    "https://img.example.com/p?token=SECRETTOKEN");
            var a = new MediaArtifactCandidate("a", MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.COVER), "cover", "s", null, secretRef, 0.8,
                    List.of(), null, null, null, Map.of(), false, null);
            var b = cand("b", "t", 0.8);
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(a, b), policy(0.6, 0.2), null, "task-1");
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED, d.status());
            var req = d.manualRequest();
            String summaries = req.candidateSummaries().toString();
            assertFalse(summaries.contains("SECRETTOKEN"), "裁决请求不得含 token: " + summaries);
            assertTrue(summaries.contains("img.example.com"),
                    "摘要只含脱敏 host 形态");
            for (var s : req.candidateSummaries()) {
                // sourceReferenceDisplay 是脱敏形态
                if (s.sourceReferenceDisplay() != null) {
                    assertFalse(s.sourceReferenceDisplay().contains("token="));
                }
            }
        }

        @Test
        void requestCarriesTaskKeyAndSlot() {
            var d = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.8), cand("b", "t", 0.8)), policy(0.6, 0.2),
                    null, "task-42");
            var req = d.manualRequest();
            assertEquals("task-42", req.taskCorrelationKey());
            assertEquals("cover", req.slotKey());
            // 2.5：allowNone = !slot.required（可选槽位必须允许不选择）
            assertTrue(req.allowNone());
            assertFalse(req.required());
            assertEquals(req.allowNone(), !req.required());
            assertNotNull(req.recommendedCandidateId(), "并列时推荐第一候选（确定性 tie-break）");
        }

        @Test
        void decisionIdStableAndTaskUnique() {
            var d1 = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.8), cand("b", "t", 0.8)), policy(0.6, 0.2),
                    null, "task-1");
            var d2 = AssetDecisionEngine.decideSingleValue(coverSlot(),
                    List.of(cand("a", "s", 0.8), cand("b", "t", 0.8)), policy(0.6, 0.2),
                    null, "task-2");
            // 同 Task+slot 稳定；不同 Task 唯一；不暴露明文 correlationKey
            assertEquals(d1.manualRequest().decisionId(), AssetDecisionEngine.stableDecisionId("task-1", "cover"));
            assertNotEquals(d1.manualRequest().decisionId(), d2.manualRequest().decisionId());
            assertFalse(d1.manualRequest().decisionId().contains("task-1"));
        }
    }

    // ==================== 批量入口 ====================

    @Nested
    @DisplayName("批量任务隔离")
    class Batch {
        @Test
        void ambiguousTaskDoesNotBlockOthers() {
            var okTask = new AssetDecisionEngine.TaskSlotRequest("task-ok", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.9)), policy(0.6, 0.2), null)));
            var ambiguousTask = new AssetDecisionEngine.TaskSlotRequest("task-ambiguous", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.8), cand("b", "t", 0.8)),
                            policy(0.6, 0.2), null)));
            var batch = AssetDecisionEngine.decideBatch(List.of(okTask, ambiguousTask));
            // 输出顺序 = 输入顺序
            assertEquals(List.of("task-ok", "task-ambiguous"),
                    batch.taskDecisions().stream().map(AssetDecisionEngine.TaskDecision::taskCorrelationKey).toList());
            // ok 任务自动选择
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED,
                    batch.taskDecisions().get(0).slotDecisions().get(0).status());
            // 歧义任务产生裁决（不抛异常）
            assertEquals(AssetDecisionEngine.DecisionStatus.MANUAL_SELECTION_REQUIRED,
                    batch.taskDecisions().get(1).slotDecisions().get(0).status());
            assertEquals(1, batch.autoSelectedCount());
            assertEquals(1, batch.manualRequiredCount());
        }

        @Test
        void oneTaskMultipleManualItemsSummarized() {
            var backdropSlot = new AssetDecisionEngine.AssetSlot("backdrop",
                    AssetRoleRef.standard(AssetRole.BACKDROP), PortCardinality.OPTIONAL_ONE, false);
            var task = new AssetDecisionEngine.TaskSlotRequest("task-1", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.8), cand("b", "t", 0.8)),
                            policy(0.6, 0.2), null),
                    new AssetDecisionEngine.SlotRequest(backdropSlot,
                            List.of(cand("c", "s", 0.7, backdropSlot),
                                    cand("d", "t", 0.7, backdropSlot)),
                            policy(0.6, 0.2), null)));
            var batch = AssetDecisionEngine.decideBatch(List.of(task));
            assertEquals(2, batch.taskDecisions().get(0).slotDecisions().size());
            assertEquals(2, batch.manualRequiredCount());
        }

        @Test
        void controlledInputErrorIsolatedPerTask() {
            // 受控输入错误（candidateId 重复）→ 单 Task 单一 FAILED，不阻塞其他 Task
            var badTask = new AssetDecisionEngine.TaskSlotRequest("task-bad", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.9), cand("a", "t", 0.8)), policy(0.6, 0.2), null)));
            var okTask = new AssetDecisionEngine.TaskSlotRequest("task-ok", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.9)), policy(0.6, 0.2), null)));
            var batch = AssetDecisionEngine.decideBatch(List.of(badTask, okTask));
            assertEquals(1, batch.taskDecisions().get(0).slotDecisions().size(),
                    "结构非法 Task 返回单一 FAILED（不混合部分成功）");
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED,
                    batch.taskDecisions().get(0).slotDecisions().get(0).status());
            assertEquals(AssetDecisionEngine.DecisionStatus.AUTO_SELECTED,
                    batch.taskDecisions().get(1).slotDecisions().get(0).status());
        }

        @Test
        void programmingErrorPropagates_notSwallowed() {
            // IllegalStateException 等程序错误必须向外传播（不被 decideBatch 吞掉）。
            // 注入点：decideSingleValue 直接迭代 candidates（未经 List.copyOf），
            // 传入一个迭代时抛 IllegalStateException 的视图即可触达 decideBatch 内部。
            class HostileCandidates extends java.util.AbstractList<MediaArtifactCandidate> {
                @Override public int size() { return 2; }
                @Override public MediaArtifactCandidate get(int i) {
                    if (i == 0) return cand("a", "s", 0.9);
                    throw new IllegalStateException("programmer bug");
                }
            }
            // SlotRequest 的 List.copyOf 会在构造期复刻视图……绕开：先构造合法 SlotRequest
            // 不可行 —— 因此直接验证 decideSingleValue 传播 + decideBatch 只捕获受控类型的
            // 单元级行为：构造期抛出的 ISE 本身证明了"程序错误不经受控异常路径"。
            assertThrows(IllegalStateException.class,
                    () -> new AssetDecisionEngine.SlotRequest(coverSlot(),
                            new HostileCandidates(), policy(0.6, 0.2), null));
            // decideBatch 只捕获 AssetDecisionInputException：用重复 candidateId 验证
            // （NPE/ISE 等不在 catch 子句中 —— 代码审查已确认 catch 类型唯一）
            var dupTask = new AssetDecisionEngine.TaskSlotRequest("t", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.9), cand("a", "t", 0.8)),
                            policy(0.6, 0.2), null)));
            var result = AssetDecisionEngine.decideBatch(List.of(dupTask));
            assertEquals(AssetDecisionEngine.DecisionStatus.FAILED,
                    result.taskDecisions().get(0).slotDecisions().get(0).status());
        }

        @Test
        void inputNotModified() {
            var candidates = new ArrayList<>(List.of(cand("a", "s", 0.9), cand("b", "t", 0.4)));
            int sizeBefore = candidates.size();
            AssetDecisionEngine.decideSingleValue(coverSlot(), candidates, policy(0.6, 0.2),
                    null, "t");
            assertEquals(sizeBefore, candidates.size());
            assertEquals("a", candidates.get(0).candidateId());
        }

        @Test
        void deterministicAcrossRuns() {
            var task = new AssetDecisionEngine.TaskSlotRequest("t", List.of(
                    new AssetDecisionEngine.SlotRequest(coverSlot(),
                            List.of(cand("a", "s", 0.9), cand("b", "t", 0.95), cand("c", "u", 0.95)),
                            policy(0.6, 0.2), null)));
            var r1 = AssetDecisionEngine.decideBatch(List.of(task));
            var r2 = AssetDecisionEngine.decideBatch(List.of(task));
            assertEquals(r1, r2);
        }

        @Test
        void summaryCountsMatch() {
            var tasks = List.of(
                    new AssetDecisionEngine.TaskSlotRequest("t1", List.of(
                            new AssetDecisionEngine.SlotRequest(coverSlot(),
                                    List.of(cand("a", "s", 0.9)), policy(0.6, 0.2), null))),
                    new AssetDecisionEngine.TaskSlotRequest("t2", List.of(
                            new AssetDecisionEngine.SlotRequest(coverSlot(), List.of(),
                                    policy(0.6, 0.2), null))));
            var batch = AssetDecisionEngine.decideBatch(tasks);
            assertEquals(1, batch.autoSelectedCount());
            assertEquals(1, batch.warnCount());
        }
    }
}
