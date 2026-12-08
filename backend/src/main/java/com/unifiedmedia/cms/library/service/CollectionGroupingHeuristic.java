package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.library.model.LibraryEnums;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 发现分组启发式（REQ-COLLECTION-01 保守关联）。
 * 证据优先级：目录结构 &gt; 文件名编号 &gt; 载体族；只产出可解释候选，不做跨格式同版判定、
 * 不按名称强合并。换格式不会被猜成同一版本，也不会因扩展名不同就否证同内容——决策权留给宿主持久化与人工。
 */
@Component
public class CollectionGroupingHeuristic {

    private static final Set<String> SUPPORTED = Set.of("zip", "cbz", "pdf", "epub", "txt");
    private static final Pattern CHAPTER = Pattern.compile(
            "(?:第\\s*)?(\\d{1,4})\\s*(?:章|话|回|节)|(?:ch|chapter|c)\\s*0*(\\d{1,4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern VOLUME = Pattern.compile(
            "(?:第\\s*)?(\\d{1,4})\\s*卷|(?:vol|v)\\.?\\s*0*(\\d{1,4})", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_NUMBER = Pattern.compile("(\\d{1,4})");
    private static final Pattern UPPER_LOWER = Pattern.compile("(上|下)\\s*(册|卷|部)?");
    private static final Pattern CHAPTER_CN = Pattern.compile("第\\s*([一二三四五六七八九十百千]+)\\s*(?:章|话|回|节)");
    private static final Pattern VOLUME_CN = Pattern.compile("第\\s*([一二三四五六七八九十百千]+)\\s*卷");

    public boolean isSupported(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 && SUPPORTED.contains(fileName.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    public String carrierFamily(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String ext = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "zip", "cbz" -> "ZIP";
            case "pdf" -> "PDF";
            case "epub" -> "EPUB";
            case "txt" -> "TXT";
            default -> ext.toUpperCase(Locale.ROOT);
        };
    }

    /** 扫描发现的原始文件（已完成 hash 与定位登记前的输入）。 */
    public record DiscoveredFile(String relativePath, String absolutePath, String fileName,
                                 long size, String sha256, String storageNodeName) {}

    /** 分组候选：宿主据此幂等落库。identityBasis 说明作品身份来自内嵌资料还是目录线索。 */
    public record DiscoveredGroup(String workKey, String workDisplayName, String groupKey,
                                  String groupDisplayName, String mediaType, String organizationMode,
                                  String identityBasis, List<DiscoveredMember> members) {}

    /** 内嵌身份足以触发拆分的置信度（LOW 只作参考，不单独决定作品身份）。 */
    private static boolean identityStrongEnough(EmbeddedIdentityExtractor.ContentIdentity identity) {
        return identity != null && identity.workTitle() != null && !identity.workTitle().isBlank()
                && ("HIGH".equals(identity.confidence()) || "MEDIUM".equals(identity.confidence()));
    }

    public record DiscoveredMember(String entrySourceKey, String displayName, Integer ordinal,
                                   int position, Map<String, Object> coverage, Map<String, Object> traits,
                                   DiscoveredFile file) {}

    public List<DiscoveredGroup> group(List<DiscoveredFile> files) {
        return group(files, Map.of());
    }

    /**
     * 返工 R2＋二轮返工 A4：目录/后缀只作线索。文件自身带强内嵌题名（HIGH/MEDIUM）时，
     * 一律按内嵌题名认定作品，与本批还发现了几个其他题名无关——一次导入与分批增量因此得到同一归属；
     * 同题名的多个文件仍自然落入同一 workKey，章/卷/合订等合法多文件组保持不拆。
     * 无强内嵌证据时维持目录线索分组，不确定先分别保留，绝不无依据合并、也不臆造题名。
     */
    public List<DiscoveredGroup> group(List<DiscoveredFile> files,
                                       Map<String, EmbeddedIdentityExtractor.ContentIdentity> identities) {
        Map<String, EmbeddedIdentityExtractor.ContentIdentity> safeIdentities =
                identities == null ? Map.of() : identities;
        // 键：workKey + "|" + groupKey，保证同作品不同载体/目录天然分组、互不合并。
        Map<String, List<DiscoveredFile>> buckets = new LinkedHashMap<>();
        Map<String, String> workNames = new LinkedHashMap<>();
        Map<String, String> groupNames = new LinkedHashMap<>();
        Map<String, Boolean> contentBasis = new HashMap<>();
        // 先按第一层目录归池，统计该目录下的强内嵌题名集合，决定是否拆分多作品合集目录。
        Map<String, List<DiscoveredFile>> byFolder = new LinkedHashMap<>();
        Map<DiscoveredFile, List<String>> segmentsByFile = new HashMap<>();
        for (DiscoveredFile file : files) {
            List<String> segments = splitSegments(file.relativePath());
            segmentsByFile.put(file, segments);
            String workFolder = segments.size() > 1 ? segments.get(0) : baseWithoutNumber(file.fileName());
            byFolder.computeIfAbsent(workFolder, k -> new ArrayList<>()).add(file);
        }

        for (var folderEntry : byFolder.entrySet()) {
            String workFolder = folderEntry.getKey();
            for (DiscoveredFile file : folderEntry.getValue()) {
                List<String> segments = segmentsByFile.get(file);
                String groupFolder = segments.size() > 2 ? segments.get(1) : carrierFamily(file.fileName());
                EmbeddedIdentityExtractor.ContentIdentity identity = safeIdentities.get(file.relativePath());
                String effectiveWorkName = workFolder;
                boolean fromContent = false;
                // 二轮返工 A4：强内嵌身份是文件自身携带的证据，归属只取决于该文件而不取决于本批构成。
                // 旧口径要求同目录先凑齐两个不同强题名才启用身份，导致单文件增量被目录名吞并、
                // 同一批/分两批导入结果不一致。同题名多文件仍落到同一 workKey（章/卷/合订组不被拆散）；
                // 证据不足者继续走目录线索，并自然与强身份文件分桶待核对。
                if (identityStrongEnough(identity)) {
                    effectiveWorkName = EmbeddedIdentityExtractor.normalizeWorkTitle(identity.workTitle());
                    fromContent = true;
                }
                String workKey = LibraryKeys.slug(effectiveWorkName);
                String groupKey = workKey + "/" + LibraryKeys.slug(groupFolder);
                String bucketKey = workKey + "|" + groupKey;
                buckets.computeIfAbsent(bucketKey, k -> new ArrayList<>()).add(file);
                workNames.putIfAbsent(workKey, effectiveWorkName);
                groupNames.putIfAbsent(bucketKey, groupFolder);
                if (fromContent) contentBasis.put(bucketKey, true);
            }
        }

        // 作品级媒体类型：格式是文件属性、不证明内容；同作品各载体组共享同一判定，
        // 证据为路径漫画标记或任一组使用章回压缩包（CBZ/ZIP）惯例。
        Map<String, Boolean> workIsComic = new HashMap<>();
        for (var entry : buckets.entrySet()) {
            String workKey = entry.getKey().split("\\|", 2)[0];
            boolean comicHint = entry.getValue().stream().anyMatch(f -> {
                String family = carrierFamily(f.fileName());
                String path = f.relativePath().toLowerCase(Locale.ROOT);
                return "ZIP".equals(family) || path.contains("漫画") || path.contains("comic") || path.contains("manga");
            });
            workIsComic.merge(workKey, comicHint, (a, b) -> a || b);
        }

        List<DiscoveredGroup> result = new ArrayList<>();
        for (var entry : buckets.entrySet()) {
            String[] parts = entry.getKey().split("\\|", 2);
            String workKey = parts[0];
            String groupKey = parts[1];
            List<DiscoveredFile> members = entry.getValue().stream()
                    .sorted(Comparator.comparing(DiscoveredFile::relativePath)).toList();

            List<DiscoveredMember> ordered = orderMembers(members);
            String mode = decideMode(members, ordered);
            String mediaType = Boolean.TRUE.equals(workIsComic.get(workKey)) ? "COMIC" : "BOOK";

            String identityBasis = Boolean.TRUE.equals(contentBasis.get(entry.getKey()))
                    ? "CONTENT_EMBEDDED" : "DIRECTORY_CLUE";
            result.add(new DiscoveredGroup(workKey, workNames.get(workKey), groupKey,
                    groupNames.get(entry.getKey()), mediaType, mode, identityBasis, ordered));
        }
        return result;
    }

    private List<DiscoveredMember> orderMembers(List<DiscoveredFile> members) {
        record Numbered(DiscoveredFile file, Integer ordinal, Map<String, Object> traits,
                        Map<String, Object> coverage) {}
        List<Numbered> numbered = new ArrayList<>();
        List<DiscoveredFile> unnumbered = new ArrayList<>();
        for (DiscoveredFile f : members) {
            String stem = f.fileName().substring(0, f.fileName().lastIndexOf('.'));
            Integer chapter = firstNonNull(findNumber(CHAPTER, stem), findCnNumber(CHAPTER_CN, stem));
            Integer volume = firstNonNull(findNumber(VOLUME, stem), findCnNumber(VOLUME_CN, stem));
            Integer ordinal = chapter != null ? chapter : volume;
            // 差异证据同时取文件名与目录路径（如“不完整”目录、卷级水印标记）。
            Map<String, Object> traits = detectTraits(stem + " " + f.relativePath());
            Map<String, Object> coverage = new LinkedHashMap<>();
            if (chapter != null) coverage.put("chapter", chapter);
            if (volume != null) coverage.put("volume", volume);
            if (ordinal == null) {
                Matcher upperLower = UPPER_LOWER.matcher(stem);
                if (upperLower.find()) {
                    ordinal = "上".equals(upperLower.group(1)) ? 1 : 2;
                    coverage.put("fascicle", upperLower.group(1));
                }
            }
            if (ordinal == null) unnumbered.add(f);
            else numbered.add(new Numbered(f, ordinal, traits, coverage));
        }
        numbered.sort(Comparator.comparingInt(n -> n.ordinal));
        List<Numbered> all = new ArrayList<>(numbered);
        unnumbered.stream()
                .sorted(Comparator.comparing(DiscoveredFile::fileName))
                .forEach(f -> all.add(new Numbered(f, null, detectTraits(baseName(f) + " " + f.relativePath()), Map.of())));

        List<DiscoveredMember> out = new ArrayList<>();
        int position = 0;
        for (Numbered n : all) {
            out.add(new DiscoveredMember(n.file.relativePath(), baseName(n.file), n.ordinal,
                    position++, n.coverage, n.traits, n.file));
        }
        return out;
    }

    private String decideMode(List<DiscoveredFile> members, List<DiscoveredMember> ordered) {
        if (members.size() == 1) return LibraryEnums.Organization.SINGLE;
        boolean anyChapter = ordered.stream().anyMatch(m -> m.coverage().containsKey("chapter"));
        boolean anyVolume = ordered.stream().anyMatch(m -> m.coverage().containsKey("volume"));
        boolean anyFascicle = ordered.stream().anyMatch(m -> m.coverage().containsKey("fascicle"));
        if (anyChapter && !anyVolume) return LibraryEnums.Organization.CHAPTERS;
        if (anyFascicle && !anyChapter) return LibraryEnums.Organization.OMNIBUS;
        if (anyVolume) return LibraryEnums.Organization.VOLUMES;
        // 无可靠编号的多文件：作为合订集合保留顺序，不伪装成章/卷。
        return LibraryEnums.Organization.OMNIBUS;
    }

    private Map<String, Object> detectTraits(String stem) {
        Map<String, Object> traits = new LinkedHashMap<>();
        String lower = stem.toLowerCase(Locale.ROOT);
        if (stem.contains("水印") || lower.contains("watermark")) traits.put("watermark", true);
        if (stem.contains("缺") || stem.contains("不完整") || lower.contains("incomplete")) traits.put("incomplete", true);
        if (stem.contains("高清") || lower.contains("hd") || lower.contains("超清")) {
            traits.put("qualityClaim", stem.contains("超清") ? "超清" : "高清");
            // 标称高清但无内嵌证据：首包不做画质分析，明确记录为未证实声明。
            traits.put("qualityEvidence", false);
        }
        return traits;
    }

    private Integer findNumber(Pattern pattern, String stem) {
        Matcher m = pattern.matcher(stem);
        if (!m.find()) return null;
        for (int i = 1; i <= m.groupCount(); i++) {
            if (m.group(i) != null) return Integer.parseInt(m.group(i));
        }
        return null;
    }

    private static Integer firstNonNull(Integer a, Integer b) { return a != null ? a : b; }

    private Integer findCnNumber(Pattern pattern, String stem) {
        Matcher m = pattern.matcher(stem);
        if (!m.find()) return null;
        return parseChineseNumber(m.group(1));
    }

    /** 支持 1–99 的常见中文编号（十/二十/三十五）；超出范围不臆造，返回 null 走无编号保留。 */
    public static Integer parseChineseNumber(String value) {
        if (value == null || value.isBlank()) return null;
        Map<Character, Integer> digits = Map.of('一', 1, '二', 2, '三', 3, '四', 4, '五', 5,
                '六', 6, '七', 7, '八', 8, '九', 9);
        if (value.chars().anyMatch(c -> c == '百' || c == '千' || c == '万')) return null;
        if (value.equals("十")) return 10;
        if (value.startsWith("十")) {
            Integer tail = digits.get(value.charAt(1));
            return tail == null ? null : 10 + tail;
        }
        int tenIndex = value.indexOf('十');
        if (tenIndex > 0) {
            Integer tens = digits.get(value.charAt(0));
            if (tens == null) return null;
            if (tenIndex == value.length() - 1) return tens * 10;
            Integer ones = digits.get(value.charAt(tenIndex + 1));
            return ones == null ? null : tens * 10 + ones;
        }
        return value.length() == 1 ? digits.get(value.charAt(0)) : null;
    }

    private List<String> splitSegments(String relativePath) {
        List<String> out = new ArrayList<>();
        for (String s : relativePath.split("/")) {
            if (!s.isBlank()) out.add(s);
        }
        return out;
    }

    private String baseName(DiscoveredFile f) {
        String name = f.fileName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private String baseWithoutNumber(String fileName) {
        String stem = baseName(new DiscoveredFile("", "", fileName, 0, "", ""));
        Matcher m = TRAILING_NUMBER.matcher(stem);
        return m.find() ? stem.substring(0, m.start()).trim() : stem;
    }
}
