package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TitleMatchUtil 单元测试 — 标题智能匹配工具类。
 * <p>
 * 覆盖范围：
 * - findBestMatch: 完全匹配 / 近似匹配 / 作者消歧 / 多候选 / 无匹配
 * - titleSimilarity: 完全匹配 / 后缀差异 / 编辑距离
 * - normalizeForMatch / removeGenreSuffix / cleanSearchQuery
 * - editDistanceSimilarity / levenshteinDistance
 */
class TitleMatchUtilTest {

    // ═══════════════════════════════════════
    //  findBestMatch
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("findBestMatch — 候选列表最佳匹配")
    class FindBestMatch {

        private ScrapeCandidate cand(String title, String author) {
            return new ScrapeCandidate("test", "id1", title,
                    null, null,  // summary, coverUrl
                    author == null ? null : List.of(author),
                    null,  // tags
                    Map.of());  // extraData
        }

        @Test
        @DisplayName("完全匹配 → 直接选中")
        void exactMatch() {
            var candidates = List.of(cand("三体", "刘慈欣"), cand("三体II", "刘慈欣"));
            var result = TitleMatchUtil.findBestMatch("三体", "刘慈欣", candidates, "test");
            assertNotNull(result);
            assertEquals("三体", result.title());
        }

        @Test
        @DisplayName("标准化后完全匹配（书名号/空格差异）→ 选中")
        void normalizedExactMatch() {
            var candidates = List.of(cand("三体", null));
            var result = TitleMatchUtil.findBestMatch("《三体》", null, candidates, "test");
            assertNotNull(result);
            assertEquals("三体", result.title());
        }

        @Test
        @DisplayName("GL后缀差异 → 相似度0.95 → 选中")
        void genreSuffixDifference() {
            var candidates = List.of(cand("流水过客", null));
            var result = TitleMatchUtil.findBestMatch("流水过客GL", null, candidates, "test");
            assertNotNull(result);
            assertEquals("流水过客", result.title());
        }

        @Test
        @DisplayName("同作者近名不同作品（相似度 0.875 < 0.95，无 ISBN）不误判为命中")
        void nearTitleSameAuthorIsNotAutoSelected() {
            var otherWork = cand("长安十二时辰·后传", "马伯庸");
            assertTrue(TitleMatchUtil.titleSimilarity("长安十二时辰·前传", "长安十二时辰·后传") >= 0.85);
            assertTrue(TitleMatchUtil.titleSimilarity("长安十二时辰·前传", "长安十二时辰·后传") < 0.95);
            var matched = TitleMatchUtil.match("长安十二时辰·前传", "马伯庸", List.of(otherWork));
            assertNull(matched.candidate());
            assertEquals(TitleMatchUtil.MatchReason.NO_TITLE_MATCH, matched.reason());
        }

        @Test
        @DisplayName("标题差异太大 → 返回 null")
        void titleTooDifferent() {
            var candidates = List.of(cand("完全不同的书名", null));
            var result = TitleMatchUtil.findBestMatch("三体", null, candidates, "test");
            assertNull(result);
        }

        @Test
        @DisplayName("候选再多，唯一符合书名证据仍自动匹配")
        void tooManyCandidatesButPreFiltered() {
            // "书2-书6" 与查询 "书1" 相似度 < 0.6，预过滤后只剩 "书1"
            var candidates = List.of(
                    cand("书1", null), cand("书2", null), cand("书3", null),
                    cand("书4", null), cand("书5", null), cand("书6", null)
            );
            var result = TitleMatchUtil.findBestMatch("书1", null, candidates, "test",
                    TitleMatchUtil.DEFAULT_SIMILARITY_THRESHOLD, 5);
            assertNotNull(result);
            assertEquals("书1", result.title());
        }

        @Test
        @DisplayName("同名候选缺少查询作者，仍无法区分 → 返回 null")
        void tooManyCandidatesAfterPreFilter() {
            // 原因是同名但缺少查询作者，不是超过数量门槛。
            var candidates = List.of(
                    cand("三体", "作者1"), cand("三体", "作者2"), cand("三体", "作者3"),
                    cand("三体", "作者4"), cand("三体", "作者5"), cand("三体", "作者6")
            );
            var result = TitleMatchUtil.findBestMatch("三体", null, candidates, "test",
                    TitleMatchUtil.DEFAULT_SIMILARITY_THRESHOLD, 5);
            assertNull(result);
        }

        @Test
        @DisplayName("空候选列表 → 返回 null")
        void emptyCandidates() {
            var result = TitleMatchUtil.findBestMatch("三体", null, List.of(), "test");
            assertNull(result);
        }

        @Test
        @DisplayName("候选 title 为 null → 跳过该候选")
        void nullTitleCandidate() {
            var candidates = List.of(cand(null, null), cand("三体", "刘慈欣"));
            var result = TitleMatchUtil.findBestMatch("三体", "刘慈欣", candidates, "test");
            assertNotNull(result);
            assertEquals("三体", result.title());
        }

        // ═══════ 仲裁逻辑测试 ═══════

        @Test
        @DisplayName("多个达标候选 → 仲裁(null)，不自动选")
        void multipleQualifiedTriggersArbitration() {
            // 归魂场景：归魂(gl) score=0.95, 归魂 score=1.0, 两个都 >= 0.85
            var c1 = cand("归魂(gl)", "绝歌");
            var c2 = cand("归魂", "另一个人");
            var result = TitleMatchUtil.findBestMatch("归魂", null, List.of(c1, c2), "test");
            assertNull(result, "多个候选达标时应返回 null 进入仲裁");
        }

        @Test
        @DisplayName("多个同名候选只有一个作者匹配 → 自动选中")
        void multipleQualifiedWithAuthorBonus() {
            // 书名均相近，已知作者足以明确区分。
            var c1 = cand("归魂(gl)", "绝歌");
            var c2 = cand("归魂", "另一个人");
            var result = TitleMatchUtil.findBestMatch("归魂", "绝歌", List.of(c1, c2), "test");
            assertSame(c1, result, "明确作者证据消解同名歧义");
        }

        @Test
        @DisplayName("唯一达标候选 → 自动选中")
        void singleQualifiedAutoSelect() {
            // 三体 score=1.2 达标, 三体II score≈0.67 不达标 → 自动选三体
            var c1 = cand("三体", "刘慈欣");
            var c2 = cand("三体II", "刘慈欣");
            var result = TitleMatchUtil.findBestMatch("三体", "刘慈欣", List.of(c1, c2), "test");
            assertNotNull(result);
            assertEquals("三体", result.title());
        }

        @Test
        @DisplayName("多个同名不同作者 → 仲裁(null)")
        void sameTitleDifferentAuthors() {
            // 两本"归魂"，不同作者，score 都是 1.0+ → 仲裁
            var c1 = cand("归魂", "张三");
            var c2 = cand("归魂", "李四");
            var result = TitleMatchUtil.findBestMatch("归魂", null, List.of(c1, c2), "test");
            assertNull(result, "同名不同作者应仲裁");
        }

        @Test
        @DisplayName("精确同名优先于仅编辑距离近似的近名候选（如《师尊你离我远点》vs《师尊你离我远点儿》）")
        void exactTitleBeatsFuzzyNearMatch() {
            var exact = cand("师尊你离我远点", "作者A");
            var fuzzy1 = cand("师尊你离我远点儿", "作者B");
            var fuzzy2 = cand("师尊你离我远点吧", "作者C");
            var result = TitleMatchUtil.findBestMatch("师尊你离我远点", null, List.of(fuzzy1, exact, fuzzy2), "test");
            assertSame(exact, result);
        }

        @Test
        @DisplayName("真实题名带 GL 时精确命中原题名")
        void realGlTitleMatchesVerbatimOverStripped() {
            var verbatim = cand("恋上女老师GL", "作者A");
            var stripped = cand("恋上女老师", "作者B");
            var result = TitleMatchUtil.findBestMatch("恋上女老师GL", null, List.of(stripped, verbatim), "test");
            assertSame(verbatim, result);
        }

        @Test
        @DisplayName("通用检索变体保留原题名并补去后缀变体")
        void queryVariantsPreserveOriginalAndAddStrippedVariant() {
            var variants = TitleMatchUtil.queryVariants("余生为期GL", "余生为期GL.txt");
            assertEquals(List.of("余生为期GL", "余生为期"), variants);
            assertEquals(List.of("荆棘之城"), TitleMatchUtil.queryVariants("荆棘之城", null));
        }

        @Test
        @DisplayName("作者标准化兼容国籍前缀与间隔点")
        void normalizeAuthorHandlesNationalityAndMiddleDot() {
            assertEquals(
                    TitleMatchUtil.normalizeAuthor("[英]萨拉·沃特斯"),
                    TitleMatchUtil.normalizeAuthor("萨拉•沃特斯"));
        }

        @Test
        @DisplayName("一个精确+一个近似 → 两个都达标 → 仲裁(null)")
        void exactAndApproxBothQualified() {
            // 精确匹配 score=1.0, 近似匹配(GL) score=0.95 → 两个都 >= 0.85 → 仲裁
            var c1 = cand("流水过客", null);
            var c2 = cand("流水过客GL", null);
            var result = TitleMatchUtil.findBestMatch("流水过客", null, List.of(c1, c2), "test");
            assertNull(result, "精确和近似都达标时应仲裁");
        }
    }

    @Nested
    class EvidenceMatching {
        private ScrapeCandidate candidate(String id, String title, String... authors) {
            return new ScrapeCandidate("fixture", id, title, null, null, List.of(authors), null, Map.of());
        }

        @Test void publishedVolumeCannotReplaceWholeWorkOrAnotherVolume() {
            var first = candidate("1", "仙道第一小白臉（卷一）", "一十四洲");
            assertNull(TitleMatchUtil.match("仙道第一小白脸", "一十四洲", List.of(first)).candidate());
            assertNull(TitleMatchUtil.match("仙道第一小白臉（卷二）", "一十四洲", List.of(first)).candidate());
            assertSame(first, TitleMatchUtil.match("仙道第一小白臉（卷一）", "一十四洲", List.of(first)).candidate());
            var whole = candidate("2", "仙道第一小白脸", "一十四洲");
            assertSame(whole, TitleMatchUtil.match("仙道第一小白脸", "一十四洲", List.of(first, whole)).candidate());
            var bracketedTitle = candidate("3", "作品（修订版）", "作者");
            assertSame(bracketedTitle, TitleMatchUtil.match("作品（修订版）", "作者", List.of(bracketedTitle)).candidate());
        }

        @Test void sameTitleUniqueAuthorWinsInEitherOrder() {
            var wrong = candidate("1", "归魂", "另一作者");
            var correct = candidate("2", "归魂", "绝歌");
            assertSame(correct, TitleMatchUtil.match("归魂", "绝歌", List.of(wrong, correct)).candidate());
            assertSame(correct, TitleMatchUtil.match("归魂", "绝歌", List.of(correct, wrong)).candidate());
        }

        @Test void evidenceStillWinsWithManyCandidates() {
            var candidates = new java.util.ArrayList<ScrapeCandidate>();
            for (int i = 0; i < 30; i++) candidates.add(candidate("id" + i, "归魂", "其他作者" + i));
            var correct = candidate("correct", "归魂", "绝歌");
            candidates.add(correct);
            assertSame(correct, TitleMatchUtil.findBestMatch("归魂", "绝歌", candidates, "test", .85, 5));
        }

        @Test void secondNamedAuthorAndFullWidthSpacingAreRecognized() {
            var correct = candidate("1", "归魂", "其他作者", "ＡＢＣ　作者");
            assertSame(correct, TitleMatchUtil.match("归魂", "ABC 作者", List.of(correct)).candidate());
        }

        @Test void knownWrongAuthorIsNotAcceptedEvenAsSingleResult() {
            var result = TitleMatchUtil.match("归魂", "绝歌", List.of(candidate("1", "归魂", "其他作者")));
            assertNull(result.candidate());
            assertEquals(TitleMatchUtil.MatchReason.AUTHOR_CONFLICT, result.reason());
        }

        @Test void authorSubstringIsNotExactIdentityEvidence() {
            var result = TitleMatchUtil.match("归魂", "千山", List.of(candidate("1", "归魂", "冷千山")));
            assertNull(result.candidate());
            assertEquals(TitleMatchUtil.MatchReason.AUTHOR_CONFLICT, result.reason());
        }

        @Test void twoSameTitleAndAuthorIdentitiesRemainAmbiguous() {
            var result = TitleMatchUtil.match("归魂", "绝歌", List.of(
                    candidate("1", "归魂", "绝歌"), candidate("2", "归魂", "绝歌")));
            assertNull(result.candidate());
            assertEquals(TitleMatchUtil.MatchReason.MULTIPLE_MATCHES, result.reason());
        }

        @Test void missingAuthorDoesNotPretendToVerifyAKnownAuthor() {
            var result = TitleMatchUtil.match("归魂", "绝歌", List.of(candidate("1", "归魂", " ")));
            assertNull(result.candidate());
            assertEquals(TitleMatchUtil.MatchReason.AUTHOR_UNVERIFIED, result.reason());
        }

        @Test void unrelatedTitleCannotWinOnAuthorEvidence() {
            var result = TitleMatchUtil.match("归魂", "绝歌", List.of(candidate("1", "另一本完全不同的书", "绝歌")));
            assertNull(result.candidate());
            assertEquals(TitleMatchUtil.MatchReason.NO_TITLE_MATCH, result.reason());
        }

        @Test void blankTitlesAndNullEntriesDoNotBecomeExactMatches() {
            assertNull(TitleMatchUtil.match("《》", null, List.of(candidate("1", "()"))).candidate());
            var result = TitleMatchUtil.match("归魂", null, java.util.Arrays.asList(null, candidate("1", "归魂")));
            assertNotNull(result.candidate());
        }

        @Test void resultStringAndArbitrationReasonDoNotContainCandidateCredentials() {
            var c = new ScrapeCandidate("fixture", "id", "归魂", "private-body", "https://example.com/?token=private",
                    List.of("绝歌"), null, Map.of());
            var match = TitleMatchUtil.match("归魂", "绝歌", List.of(c));
            assertFalse(match.toString().contains("private"));
            var request = new SourceArbitrationRequest("fixture", "归魂", "绝歌", 2,
                    List.of("归魂"), TitleMatchUtil.MatchReason.MULTIPLE_MATCHES);
            assertTrue(request.safeSummary().contains("多个候选仍符合"));
            assertFalse(request.safeSummary().contains("private"));
            assertThrows(IllegalArgumentException.class, () -> new SourceArbitrationRequest(
                    "fixture", "归魂", "绝歌", 1, List.of("归魂"), TitleMatchUtil.MatchReason.TITLE_AND_AUTHOR));
        }
    }

    // ═══════════════════════════════════════
    //  titleSimilarity
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("titleSimilarity — 标题相似度")
    class TitleSimilarity {

        @Test
        @DisplayName("完全相同 → 1.0")
        void identical() {
            assertEquals(1.0, TitleMatchUtil.titleSimilarity("三体", "三体"), 0.01);
        }

        @Test
        @DisplayName("null → 0")
        void nullInput() {
            assertEquals(0, TitleMatchUtil.titleSimilarity(null, "三体"), 0.01);
            assertEquals(0, TitleMatchUtil.titleSimilarity("三体", null), 0.01);
        }

        @Test
        @DisplayName("标准化后相同 → 1.0")
        void normalizedIdentical() {
            assertEquals(1.0, TitleMatchUtil.titleSimilarity("《三体》", "三体"), 0.01);
        }

        @Test
        @DisplayName("GL后缀差异 → 0.95")
        void genreSuffix() {
            assertEquals(0.95, TitleMatchUtil.titleSimilarity("流水过客GL", "流水过客"), 0.01);
        }

        @Test
        @DisplayName("BL后缀差异 → 0.95")
        void blSuffix() {
            assertEquals(0.95, TitleMatchUtil.titleSimilarity("某书BL", "某书"), 0.01);
        }

        @Test
        @DisplayName("编辑距离相似度 — 差2字")
        void editDistanceTwoChars() {
            double sim = TitleMatchUtil.titleSimilarity("三体", "三体II");
            assertTrue(sim >= 0.5, "相似度应 >= 0.5, 实际=" + sim);
        }
    }

    // ═══════════════════════════════════════
    //  normalizeForMatch
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("normalizeForMatch — 标准化")
    class NormalizeForMatch {

        @Test
        @DisplayName("null → 空字符串")
        void nullInput() {
            assertEquals("", TitleMatchUtil.normalizeForMatch(null));
        }

        @Test
        @DisplayName("去除书名号、括号、空格、下划线")
        void removeSpecialChars() {
            assertEquals("三体", TitleMatchUtil.normalizeForMatch("《三体》"));
            assertEquals("三体", TitleMatchUtil.normalizeForMatch("三 体"));
            assertEquals("三体", TitleMatchUtil.normalizeForMatch("三_体"));
            assertEquals("三体", TitleMatchUtil.normalizeForMatch("三-体"));
        }

        @Test
        @DisplayName("转小写")
        void toLowerCase() {
            assertEquals("abc", TitleMatchUtil.normalizeForMatch("ABC"));
        }

        @Test
        @DisplayName("去除中点号")
        void removeMiddleDot() {
            assertEquals("蓝汐", TitleMatchUtil.normalizeForMatch("蓝·汐"));
        }
    }

    // ═══════════════════════════════════════
    //  removeGenreSuffix
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("removeGenreSuffix — 去除 GL/BL/BG 后缀")
    class RemoveGenreSuffix {

        @Test
        @DisplayName("GL 后缀去除")
        void glSuffix() {
            assertEquals("流水过客", TitleMatchUtil.removeGenreSuffix("流水过客gl"));
        }

        @Test
        @DisplayName("BL 后缀去除")
        void blSuffix() {
            assertEquals("某书", TitleMatchUtil.removeGenreSuffix("某书bl"));
        }

        @Test
        @DisplayName("无后缀 → 不变")
        void noSuffix() {
            assertEquals("三体", TitleMatchUtil.removeGenreSuffix("三体"));
        }

        @Test
        @DisplayName("中间出现 GL → 不去除（只去末尾）")
        void glInMiddle() {
            assertEquals("gloryroad", TitleMatchUtil.removeGenreSuffix("gloryroad"));
        }
    }

    // ═══════════════════════════════════════
    //  cleanSearchQuery
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("cleanSearchQuery — 搜索查询清理")
    class CleanSearchQuery {

        @Test
        @DisplayName("null → 空字符串")
        void nullInput() {
            assertEquals("", TitleMatchUtil.cleanSearchQuery(null));
        }

        @Test
        @DisplayName("去除书名号和括号")
        void removeBrackets() {
            assertEquals("三体", TitleMatchUtil.cleanSearchQuery("《三体》"));
            assertEquals("三体", TitleMatchUtil.cleanSearchQuery("(三体)"));
        }

        @Test
        @DisplayName("多空格合并为单空格")
        void collapseSpaces() {
            assertEquals("三 体", TitleMatchUtil.cleanSearchQuery("三  体"));
        }

        @Test
        @DisplayName("trim")
        void trim() {
            assertEquals("三体", TitleMatchUtil.cleanSearchQuery(" 三体 "));
        }
    }

    // ═══════════════════════════════════════
    //  levenshteinDistance / editDistanceSimilarity
    // ═══════════════════════════════════════

    @Nested
    @DisplayName("levenshteinDistance — 编辑距离")
    class LevenshteinDistance {

        @Test
        @DisplayName("相同字符串 → 0")
        void identical() {
            assertEquals(0, TitleMatchUtil.levenshteinDistance("abc", "abc"));
        }

        @Test
        @DisplayName("空字符串 → 长度")
        void emptyString() {
            assertEquals(3, TitleMatchUtil.levenshteinDistance("", "abc"));
            assertEquals(3, TitleMatchUtil.levenshteinDistance("abc", ""));
        }

        @Test
        @DisplayName("单字差异 → 1")
        void oneCharDiff() {
            assertEquals(1, TitleMatchUtil.levenshteinDistance("abc", "abd"));
        }

        @Test
        @DisplayName("插入 → 1")
        void insertion() {
            assertEquals(1, TitleMatchUtil.levenshteinDistance("ab", "abc"));
        }
    }

    @Nested
    @DisplayName("editDistanceSimilarity — 编辑距离相似度")
    class EditDistanceSimilarity {

        @Test
        @DisplayName("两个空字符串 → 1.0")
        void bothEmpty() {
            assertEquals(1.0, TitleMatchUtil.editDistanceSimilarity("", ""), 0.01);
        }

        @Test
        @DisplayName("一个空字符串 → 0.0")
        void oneEmpty() {
            assertEquals(0.0, TitleMatchUtil.editDistanceSimilarity("abc", ""), 0.01);
        }

        @Test
        @DisplayName("完全相同 → 1.0")
        void identical() {
            assertEquals(1.0, TitleMatchUtil.editDistanceSimilarity("三体", "三体"), 0.01);
        }

        @Test
        @DisplayName("差1/3 → 约0.67")
        void oneThirdDiff() {
            double sim = TitleMatchUtil.editDistanceSimilarity("abc", "abd");
            assertTrue(sim > 0.6 && sim < 0.7, "相似度应约0.67, 实际=" + sim);
        }
    }
}
