package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-01B：MediaSourceReference / CandidateEvidence / MediaArtifactCandidate / AssetRoleRef 安全与不变量。
 */
class MediaArtifactCandidateTest {

    private static final MediaSourceReference HTTPS =
            MediaSourceReference.parse("https://img.example.com/cover/123.jpg");

    // ==================== 来源引用 ====================

    @Nested
    @DisplayName("MediaSourceReference")
    class SourceRef {
        @Test
        void parseValidSchemes() {
            assertEquals(MediaSourceReference.Scheme.HTTPS,
                    MediaSourceReference.parse("https://img.example.com/a.jpg").getScheme());
            assertEquals(MediaSourceReference.Scheme.HTTP,
                    MediaSourceReference.parse("http://img.example.com/a.jpg").getScheme());
            assertEquals(MediaSourceReference.Scheme.VFS,
                    MediaSourceReference.parse("vfs://local/12345678-aaaa-bbbb-cccc-dddddddddddd/books/a.txt").getScheme());
            assertEquals(MediaSourceReference.Scheme.SANDBOX,
                    MediaSourceReference.parse("sandbox://task-123/out/epub/a.epub").getScheme());
        }

        @Test
        void rejectUserInfoCredentials() {
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("https://user:pass@example.com/a.jpg"));
        }

        @Test
        void rejectUnsupportedSchemeAndMalformed() {
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("ftp://example.com/a.jpg"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("https:///no-host"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("vfs://local/not-a-uuid/path"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("vfs://local/--------/path"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("vfs://local/12345678-aaaa-bbbb-cccc-ddddddddddddx/path"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("sandbox://task with space/a"));
            assertThrows(IllegalArgumentException.class, () -> MediaSourceReference.parse(null));
            assertThrows(IllegalArgumentException.class, () -> MediaSourceReference.parse(""));
        }

        @Test
        void rejectControlCharsAndSpaces() {
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("https://example.com/a b.jpg"));
            assertThrows(IllegalArgumentException.class,
                    () -> MediaSourceReference.parse("https://example.com/a\n.jpg"));
        }

        @Test
        void toStringMasksPathAndQuery() {
            MediaSourceReference ref = MediaSourceReference.parse(
                    "https://img.example.com/private/path?token=SECRET123");
            String s = ref.toString();
            assertFalse(s.contains("SECRET123"), "toString 不得输出 query（可能含 token）: " + s);
            assertFalse(s.contains("private"), "toString 不得输出完整路径: " + s);
            assertTrue(s.contains("img.example.com"));
            assertEquals(s, ref.toDisplayString());
        }

        @Test
        void dedupNormalizationIsStable() {
            assertEquals(
                    MediaSourceReference.parse("https://example.com/a.jpg").normalizedForDedup(),
                    MediaSourceReference.parse("https://example.com/a.jpg").normalizedForDedup());
            assertNotEquals(
                    MediaSourceReference.parse("https://example.com/a.jpg"),
                    MediaSourceReference.parse("https://example.com/b.jpg"));
        }
    }

    // ==================== 证据 ====================

    @Nested
    @DisplayName("CandidateEvidence")
    class Evidence {
        @Test
        void scoreBoundsEnforced() {
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", Double.NaN, 1.0, CandidateEvidence.ReasonCode.OTHER));
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", Double.POSITIVE_INFINITY, 1.0, CandidateEvidence.ReasonCode.OTHER));
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", 1.5, 1.0, CandidateEvidence.ReasonCode.OTHER));
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", 0.5, -0.1, CandidateEvidence.ReasonCode.OTHER));
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", -0.0000000001, 1.0, CandidateEvidence.ReasonCode.OTHER));
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "T", "f", "e", "a", 0.5, 1.0000000001, CandidateEvidence.ReasonCode.OTHER));
        }

        @Test
        void longValuesTruncated() {
            // EvidenceValue 输入上限 256，超出拒绝；摘要仍受 64 截断保护
            String longValue = "x".repeat(255);
            CandidateEvidence e = CandidateEvidence.fieldMatch("title",
                    CandidateEvidence.EvidenceValue.of(longValue),
                    CandidateEvidence.EvidenceValue.of(longValue), 0.9);
            assertTrue(e.expectedSummary().length() <= CandidateEvidence.MAX_VALUE_SUMMARY_LENGTH);
            assertTrue(e.actualSummary().length() <= CandidateEvidence.MAX_VALUE_SUMMARY_LENGTH);
            // 超过 EvidenceValue 上限 → 构造拒绝
            assertThrows(IllegalArgumentException.class,
                    () -> CandidateEvidence.EvidenceValue.of("x".repeat(257)));
        }

        @Test
        void controlledReasonCodes() {
            assertEquals(CandidateEvidence.ReasonCode.ID_EXACT_MATCH,
                    CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("123"),
                            CandidateEvidence.EvidenceValue.of("123"), 1.0).reasonCode());
            assertThrows(IllegalArgumentException.class, () -> new CandidateEvidence(
                    "ignored", "externalId", "123", "456", 1.0, 1.0,
                    CandidateEvidence.ReasonCode.ID_EXACT_MATCH));
        }

        @Test
        void controlCharsRejectedInValues() {
            // 控制字符在 EvidenceValue 构造期拒绝（不再静默剔除）
            assertThrows(IllegalArgumentException.class,
                    () -> CandidateEvidence.EvidenceValue.of("a\nb"));
            // 合法长值仍正常构造，摘要受 64 截断
            String longValue = "a" + "x".repeat(250);
            CandidateEvidence e = CandidateEvidence.fieldMatch("t",
                    CandidateEvidence.EvidenceValue.of(longValue),
                    CandidateEvidence.EvidenceValue.of("c"), 1.0);
            assertTrue(e.expectedSummary().length() <= CandidateEvidence.MAX_VALUE_SUMMARY_LENGTH);
        }
    }

    // ==================== AssetRoleRef ====================

    @Nested
    @DisplayName("AssetRoleRef")
    class RoleRef {
        @Test
        void standardRolesMapToPersistedEnum() {
            var cover = AssetRoleRef.standard(AssetRole.COVER);
            assertEquals(AssetRoleRef.Kind.STANDARD, cover.getKind());
            assertTrue(cover.toPersistedRole().isPresent());
            assertEquals(AssetRole.COVER, cover.toPersistedRole().get());
            assertEquals("cover", cover.getName());
        }

        @Test
        void customRolesSupportedWithoutBackendChanges() {
            var custom = AssetRoleRef.custom("audiobook-cover");
            assertEquals(AssetRoleRef.Kind.CUSTOM, custom.getKind());
            assertEquals("audiobook-cover", custom.getName());
            // 自定义角色没有持久化映射 — 映射边界明确（PLUGIN-01C/01D 落盘责任）
            assertTrue(custom.toPersistedRole().isEmpty());
        }

        @Test
        void customRoleNameValidated() {
            // 大写会被转小写，不抛异常；真正非法的是非法字符
            assertEquals("upper", AssetRoleRef.custom("UPPER").getName());
            assertThrows(IllegalArgumentException.class, () -> AssetRoleRef.custom("a_b"));
            assertThrows(IllegalArgumentException.class, () -> AssetRoleRef.custom("1abc"));
            assertThrows(IllegalArgumentException.class, () -> AssetRoleRef.custom(null));
        }

        @Test
        void newStandardRolesExist() {
            assertEquals("ILLUSTRATION", AssetRole.ILLUSTRATION.name());
            assertEquals("CONVERTED_DOCUMENT", AssetRole.CONVERTED_DOCUMENT.name());
        }

        @Test
        void equalityAcrossKinds() {
            assertEquals(AssetRoleRef.standard(AssetRole.COVER), AssetRoleRef.standard(AssetRole.COVER));
            assertNotEquals(AssetRoleRef.standard(AssetRole.COVER), AssetRoleRef.custom("cover"));
        }
    }

    // ==================== 候选模型 ====================

    @Nested
    @DisplayName("MediaArtifactCandidate")
    class Candidate {
        private MediaArtifactCandidate candidate(double score) {
            return new MediaArtifactCandidate("c1", MediaCategory.IMAGE, MediaFormat.JPG,
                    AssetRoleRef.standard(AssetRole.COVER), "cover", "jjwxc", "123456",
                    HTTPS, score, List.of(), null, "cover.jpg", 1,
                    Map.of("width", 600, "tags", List.of("a", "b")), false, null);
        }

        @Test
        void validCandidateBasics() {
            MediaArtifactCandidate c = candidate(0.8);
            assertEquals("c1", c.candidateId());
            assertEquals(MediaFormat.JPG, c.mediaFormat());
            assertTrue(c.formatKnown());
            assertTrue(c.evidence().isEmpty());
            assertEquals(Map.of("width", 600, "tags", List.of("a", "b")), c.attributes());
        }

        @Test
        void unknownFormatMustBeExplicit() {
            MediaArtifactCandidate c = new MediaArtifactCandidate("c2", MediaCategory.IMAGE,
                    MediaFormat.UNKNOWN, AssetRoleRef.standard(AssetRole.COVER), "cover", "jjwxc",
                    null, HTTPS, 0.5, List.of(), null, null, null, Map.of(), false, null);
            assertFalse(c.formatKnown());
            // null 格式拒绝（必须显式 UNKNOWN）
            assertThrows(NullPointerException.class, () -> new MediaArtifactCandidate(
                    "c3", MediaCategory.IMAGE, null, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null, Map.of(), false, null));
        }

        @Test
        void scoreBoundsEnforced() {
            assertThrows(IllegalArgumentException.class, () -> candidate(Double.NaN));
            assertThrows(IllegalArgumentException.class, () -> candidate(Double.NEGATIVE_INFINITY));
            assertThrows(IllegalArgumentException.class, () -> candidate(1.5));
            assertThrows(IllegalArgumentException.class, () -> candidate(-0.01));
        }

        @Test
        void invalidCandidateRequiresReason() {
            MediaArtifactCandidate bad = MediaArtifactCandidate.invalid("bad", "download-failed",
                    "jjwxc", HTTPS);
            assertTrue(bad.invalid());
            assertEquals("download-failed", bad.invalidReason());
            // invalid=true 无原因 → 拒绝
            assertThrows(IllegalArgumentException.class, () -> new MediaArtifactCandidate(
                    "c4", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null, Map.of(), true, null));
            // invalid=false 带原因 → 拒绝
            assertThrows(IllegalArgumentException.class, () -> new MediaArtifactCandidate(
                    "c5", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null, Map.of(), false, "why"));
        }

        @Test
        void attributesWhitelist() {
            // 非法类型拒绝
            assertThrows(IllegalArgumentException.class, () -> new MediaArtifactCandidate(
                    "c6", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null,
                    Map.of("obj", new Object()), false, null));
            // 嵌套 Map/List 合法（恰好达到深度上限 4：顶层值=1）
            MediaArtifactCandidate ok = new MediaArtifactCandidate(
                    "c7", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null,
                    Map.of("l1", Map.of("l2", Map.of("l3", List.of("leaf")))),
                    false, null);
            assertFalse(ok.attributes().isEmpty());
            // 超过深度上限 4 → 拒绝
            assertThrows(IllegalArgumentException.class, () -> new MediaArtifactCandidate(
                    "c7b", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null,
                    Map.of("l1", Map.of("l2", Map.of("l3", Map.of("l4", Map.of("l5", 1))))),
                    false, null));
        }

        @Test
        void attributesDefensivelyCopied() {
            Map<String, Object> mutable = new java.util.HashMap<>();
            mutable.put("k", "v");
            MediaArtifactCandidate c = new MediaArtifactCandidate(
                    "c8", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), null, null, null, mutable, false, null);
            mutable.put("k", "changed");
            assertEquals("v", c.attributes().get("k"));
            assertThrows(UnsupportedOperationException.class, () -> c.attributes().put("x", 1));
        }

        @Test
        void evidenceListImmutable() {
            MediaArtifactCandidate c = new MediaArtifactCandidate(
                    "c9", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5,
                    List.of(CandidateEvidence.titleSimilarity(0.9, 0.8)), null, null, null,
                    Map.of(), false, null);
            assertThrows(UnsupportedOperationException.class, () -> c.evidence().add(null));
        }

        @Test
        void hashFormatValidated() {
            assertThrows(IllegalArgumentException.class, () -> new MediaArtifactCandidate(
                    "c10", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.5, List.of(), "not-a-hash!!", null, null,
                    Map.of(), false, null));
        }

        @Test
        void effectiveScoreFromEvidence() {
            MediaArtifactCandidate withEvidence = new MediaArtifactCandidate(
                    "c11", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, HTTPS, 0.2,
                    List.of(CandidateEvidence.idExact(CandidateEvidence.EvidenceValue.of("123"), CandidateEvidence.EvidenceValue.of("123"), 0.95)),
                    null, null, null, Map.of(), false, null);
            assertTrue(withEvidence.effectiveScore() >= 0.9);
        }

        @Test
        void deterministicScoreComparison() {
            MediaArtifactCandidate a = candidate(0.8);
            MediaArtifactCandidate b = candidate(0.9);
            assertTrue(a.compareScoreTo(b) < 0);
            assertEquals(0, a.compareScoreTo(candidate(0.8)) == 0 ? 0 : a.compareScoreTo(candidate(0.8)));
            // 完全相同分数 → candidateId 字典序（无随机）
            MediaArtifactCandidate a1 = candidate(0.8);
            assertEquals(0, a.compareScoreTo(a1));
        }

        @Test
        void toStringMasksReference() {
            MediaSourceReference secretRef = MediaSourceReference.parse(
                    "https://img.example.com/private?token=TOPSECRET");
            MediaArtifactCandidate c = new MediaArtifactCandidate(
                    "c12", MediaCategory.IMAGE, MediaFormat.JPG, AssetRoleRef.standard(AssetRole.COVER),
                    "cover", "s", null, secretRef, 0.5, List.of(), null, null, null, Map.of(), false, null);
            assertFalse(c.toString().contains("TOPSECRET"),
                    "toString 不得泄露 sourceReference: " + c);
            assertFalse(c.toString().contains("private"));
        }
    }
}
