package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * 标题智能匹配工具类。
 * <p>
 * 供刮削节点（JjwxcScraperNode、DoubanScraperNode 等）共用，
 * 避免重复实现 findBestMatch / titleSimilarity / normalizeForMatch 等方法。
 * <p>
 * 有作者线索时，先以作者精确一致和标题相关性消歧；作者不能仅作为加分，
 * 也不能因同名候选多而忽略明确证据。没有作者线索时要求唯一达标标题。
 * 唯一搜索结果也走相同判断；搜索数量不是作品身份依据。
 */
public final class TitleMatchUtil {

    /** 默认标题匹配阈值 */
    public static final double DEFAULT_SIMILARITY_THRESHOLD = 0.85;
    /** 无 ISBN 等强佐证时的核心书名匹配阈值（1.0 精确同名，0.95 去 GL/BL 等类型后缀后精确同名） */
    public static final double CORE_TITLE_SIMILARITY = 0.95;
    /** 保留调用方参数；候选数量不再作为人工介入门槛。 */
    public static final int DEFAULT_MAX_AUTO_SELECT_CANDIDATES = 10;

    // A whole-work query does not establish which published volume was supplied.
    private static final Pattern VOLUME_SUFFIX = Pattern.compile(
            "(?i).*\\(\\s*((?:第\\s*)?[一二三四五六七八九十百零〇0-9]+\\s*[卷册]|[卷册]\\s*[一二三四五六七八九十百零〇0-9]+|[上中下](?:[卷册])?|vol(?:ume)?\\.?\\s*[0-9]+)\\s*\\)\\s*$");

    private TitleMatchUtil() {}

    /**
     * 从候选列表中找出最佳匹配。
     *
     * @param queryTitle  查询标题
     * @param queryAuthor 查询作者（可为 null）
     * @param candidates  候选列表
     * @param logPrefix   日志前缀（如 "JjwxcScraperNode"），用于区分日志来源
     * @return 最佳匹配，或 null 表示无法自动选择
     */
    public static ScrapeCandidate findBestMatch(String queryTitle, String queryAuthor,
                                                 List<ScrapeCandidate> candidates,
                                                 String logPrefix) {
        return match(queryTitle, queryAuthor, candidates, DEFAULT_SIMILARITY_THRESHOLD).candidate();
    }

    /**
     * 从候选列表中找出最佳匹配（可自定义阈值）。
     * <p>
     * 阈值控制标题相关性；已知作者精确一致时保留原有最多 0.2 的标题容差。
     * maxAutoSelectCandidates 仅为旧签名参数，不限制充分证据下的自动判断。
     */
    public static ScrapeCandidate findBestMatch(String queryTitle, String queryAuthor,
                                                 List<ScrapeCandidate> candidates,
                                                 String logPrefix,
                                                 double similarityThreshold,
                                                 int maxAutoSelectCandidates) {
        return match(queryTitle, queryAuthor, candidates, similarityThreshold).candidate();
    }

    public enum MatchReason {
        TITLE_AND_AUTHOR("书名与作者明确匹配"),
        UNIQUE_TITLE("唯一明确的书名匹配"),
        NO_TITLE_MATCH("候选书名与已识别书名不匹配"),
        AUTHOR_CONFLICT("候选作者与已识别作者不一致"),
        AUTHOR_UNVERIFIED("候选缺少可核对的作者信息"),
        MULTIPLE_MATCHES("多个候选仍符合现有书名和作者线索"),
        PUBLICATION_UNVERIFIED("未找到可核对相同ISBN的出版资料"),
        MULTIPLE_PUBLICATIONS("多个来源条目具有相同ISBN，需要选择资料来源");

        private final String description;
        MatchReason(String description) { this.description = description; }
        public String description() { return description; }
    }

    /** 只供运行期选择；默认字符串表示不打印候选 URL 或正文。 */
    public record MatchResult(ScrapeCandidate candidate, MatchReason reason) {
        public MatchResult {
            java.util.Objects.requireNonNull(reason);
            boolean selected = reason == MatchReason.TITLE_AND_AUTHOR || reason == MatchReason.UNIQUE_TITLE;
            if (selected != (candidate != null)) throw new IllegalArgumentException("匹配结果不一致");
        }
        @Override public String toString() { return "MatchResult{reason=" + reason + "}"; }
    }

    public static MatchResult match(String title, String author, List<ScrapeCandidate> candidates) {
        return match(title, author, candidates, DEFAULT_SIMILARITY_THRESHOLD);
    }

    private static MatchResult match(String title, String author, List<ScrapeCandidate> candidates,
                                     double threshold) {
        if (!Double.isFinite(threshold) || threshold <= 0 || threshold > 1)
            throw new IllegalArgumentException("标题匹配阈值无效");
        String expectedAuthor = normalizeAuthor(author);
        var queryVolume = VOLUME_SUFFIX.matcher(Normalizer.normalize(title == null ? "" : title, Normalizer.Form.NFKC));
        String expectedVolume = queryVolume.matches() ? queryVolume.group(1).replaceAll("\\s+", "").toLowerCase(Locale.ROOT) : "";
        double effectiveThreshold = Math.max(threshold, CORE_TITLE_SIMILARITY);
        List<ScrapeCandidate> titleMatches = new ArrayList<>();
        List<ScrapeCandidate> authorMatches = new ArrayList<>();
        boolean authorMissing = false;
        if (candidates != null) for (ScrapeCandidate c : candidates) {
            if (c == null) continue;
            var candidateVolume = VOLUME_SUFFIX.matcher(Normalizer.normalize(c.title() == null ? "" : c.title(), Normalizer.Form.NFKC));
            String actualVolume = candidateVolume.matches() ? candidateVolume.group(1).replaceAll("\\s+", "").toLowerCase(Locale.ROOT) : "";
            if (!expectedVolume.equals(actualVolume)) continue;
            double similarity = titleSimilarity(title, c.title());
            boolean sameAuthor = !expectedAuthor.isEmpty() && c.authors() != null
                    && c.authors().stream().anyMatch(a -> expectedAuthor.equals(normalizeAuthor(a)));
            if (sameAuthor && similarity >= effectiveThreshold) authorMatches.add(c);
            if (similarity >= effectiveThreshold) {
                titleMatches.add(c);
                authorMissing |= c.authors() == null || c.authors().stream().allMatch(a -> normalizeAuthor(a).isEmpty());
            }
        }
        if (!expectedAuthor.isEmpty()) {
            if (authorMatches.size() == 1) return new MatchResult(authorMatches.get(0), MatchReason.TITLE_AND_AUTHOR);
            if (authorMatches.size() > 1) {
                List<ScrapeCandidate> exactAuthorMatches = exactTitleCandidates(title, authorMatches);
                if (exactAuthorMatches.size() == 1) {
                    return new MatchResult(exactAuthorMatches.get(0), MatchReason.TITLE_AND_AUTHOR);
                }
                return new MatchResult(null, MatchReason.MULTIPLE_MATCHES);
            }
            return new MatchResult(null, titleMatches.isEmpty() ? MatchReason.NO_TITLE_MATCH
                    : authorMissing ? MatchReason.AUTHOR_UNVERIFIED : MatchReason.AUTHOR_CONFLICT);
        }
        if (titleMatches.size() == 1) return new MatchResult(titleMatches.get(0), MatchReason.UNIQUE_TITLE);
        if (titleMatches.size() > 1) {
            List<ScrapeCandidate> exactTitleMatches = exactOrCoreTitleCandidates(title, titleMatches);
            if (exactTitleMatches.size() == 1) {
                return new MatchResult(exactTitleMatches.get(0), MatchReason.UNIQUE_TITLE);
            }
        }
        return new MatchResult(null, titleMatches.isEmpty() ? MatchReason.NO_TITLE_MATCH : MatchReason.MULTIPLE_MATCHES);
    }

    /**
     * 当多个候选均超过模糊阈值时：
     * - 若查询自身显式带有类型后缀（如真实题名含 GL），精确同名优先于去后缀候选；
     * - 否则精确同名优先于仅靠编辑距离命中的近似候选（如《师尊你离我远点》优先于《师尊你离我远点儿》），
     *   但保留同核心题名加类型后缀的候选（如《归魂》与《归魂(gl)》在无作者线索时仍交由裁决）。
     */
    private static List<ScrapeCandidate> exactOrCoreTitleCandidates(String queryTitle, List<ScrapeCandidate> matches) {
        String expectedExact = normalizeForMatch(queryTitle);
        if (expectedExact.isEmpty()) return List.of();
        boolean queryCarriesGenreSuffix = !removeGenreSuffix(expectedExact).equals(expectedExact);
        if (queryCarriesGenreSuffix) {
            return exactTitleCandidates(queryTitle, matches);
        }
        List<ScrapeCandidate> exact = exactTitleCandidates(queryTitle, matches);
        if (exact.isEmpty()) return List.of();
        List<ScrapeCandidate> coreMatches = new ArrayList<>();
        for (ScrapeCandidate candidate : matches) {
            if (titleSimilarity(queryTitle, candidate.title()) >= 0.95) {
                coreMatches.add(candidate);
            }
        }
        return coreMatches;
    }

    private static List<ScrapeCandidate> exactTitleCandidates(String queryTitle, List<ScrapeCandidate> matches) {
        String expectedExact = normalizeForMatch(queryTitle);
        if (expectedExact.isEmpty()) return List.of();
        List<ScrapeCandidate> exact = new ArrayList<>();
        for (ScrapeCandidate candidate : matches) {
            if (expectedExact.equals(normalizeForMatch(candidate.title()))) {
                exact.add(candidate);
            }
        }
        return exact;
    }

    public static String normalizeAuthor(String author) {
        if (author == null) return "";
        String normalized = Normalizer.normalize(author, Normalizer.Form.NFKC).trim();
        normalized = normalized.replaceAll("^[\\[【(（][^\\]】)）]{1,8}[\\]】)）]\\s*", "");
        return normalized.replaceAll("[\\s\\p{Z}·•・.．]+", "").toLowerCase(Locale.ROOT);
    }

    private static final Pattern TRAILING_GENRE_OR_EDITION = Pattern.compile(
            "(?i)(?:[\\s_\\-·•]*(?:\\[[^\\]]*]|【[^】]*】|\\([^)]*\\)|（[^）]*）)|"
            + "[\\s_\\-·•]*(?:gl|bl|bg|gb|lb|glall|blall|百合|纯爱|耽美|完结|全本|全集|精校|番外|未删减))+$");

    /**
     * 生成通用检索变体：始终保留原始题名作为第一候选，再按通用规则补齐去除尾部类型/版本后缀的变体及文件名主干变体。
     * 不按具体书名写特例；真实题名带 GL/BL 的作品优先原样命中。
     */
    public static List<String> queryVariants(String title, String fileName) {
        var variants = new java.util.LinkedHashSet<String>();
        String primary = cleanSearchQuery(title);
        if (!primary.isEmpty()) {
            variants.add(primary);
            String stripped = stripTrailingMarkers(primary);
            if (stripped.length() >= 2 && !stripped.equalsIgnoreCase(primary)) {
                variants.add(stripped);
            }
        }
        if (fileName != null && !fileName.isBlank()) {
            String stem = fileName.replaceAll("\\.[^./\\\\]+$", "");
            String cleanedStem = cleanSearchQuery(stem);
            if (cleanedStem.length() >= 2) {
                String stemStripped = stripTrailingMarkers(cleanedStem);
                if (stemStripped.length() >= 2) {
                    variants.add(stemStripped);
                }
            }
        }
        return List.copyOf(variants);
    }

    private static String stripTrailingMarkers(String text) {
        if (text == null) return "";
        String trimmed = text.trim();
        String stripped = TRAILING_GENRE_OR_EDITION.matcher(trimmed).replaceAll("").trim();
        return stripped.replaceAll("[_\\-·•\\s]+$", "").trim();
    }

    /**
     * 标题相似度计算。
     * <p>
     * 特殊处理：
     * - GL/BL/BG 等后缀：去除后比较
     * - 括号内容（如 (GL)、（全））去除后比较
     * - 下划线/连字符/空格去除后比较
     * - 书名号去除后比较
     */
    public static double titleSimilarity(String a, String b) {
        if (a == null || b == null) return 0;

        String na = normalizeForMatch(a);
        String nb = normalizeForMatch(b);
        if (na.isEmpty() || nb.isEmpty()) return 0;
        if (na.equals(nb)) return 1.0;

        String naClean = removeGenreSuffix(na);
        String nbClean = removeGenreSuffix(nb);
        if (naClean.equals(nbClean)) return 0.95;

        return editDistanceSimilarity(na, nb);
    }

    /** 去除 GL/BL/BG 等后缀用于匹配 */
    public static String removeGenreSuffix(String s) {
        return s.replaceAll("(gl|bl|bg|gb|lb|glall|blall)$", "")
                .replaceAll("[_\\-]$", "");
    }

    /** 标准化字符串用于匹配比较 */
    public static String normalizeForMatch(String s) {
        if (s == null) return "";
        return s.replaceAll("[《》【】\\[\\]()（）\\s_\\-·•]", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    /** 基于编辑距离的相似度 */
    public static double editDistanceSimilarity(String a, String b) {
        if (a.isEmpty() && b.isEmpty()) return 1.0;
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int maxLen = Math.max(a.length(), b.length());
        int dist = levenshteinDistance(a, b);
        return 1.0 - (double) dist / maxLen;
    }

    /** 莱文斯坦距离（空间优化版） */
    public static int levenshteinDistance(String a, String b) {
        int m = a.length(), n = b.length();
        int[] prev = new int[n + 1];
        int[] curr = new int[n + 1];

        for (int j = 0; j <= n; j++) prev[j] = j;

        for (int i = 1; i <= m; i++) {
            curr[0] = i;
            for (int j = 1; j <= n; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(prev[j] + 1, curr[j - 1] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = curr; curr = tmp;
        }
        return prev[n];
    }

    /** 清理搜索查询（去除书名号、括号等） */
    public static String cleanSearchQuery(String query) {
        if (query == null) return "";
        return query.replaceAll("[《》\\[\\]()（）]", " ").replaceAll("\\s+", " ").trim();
    }
}
