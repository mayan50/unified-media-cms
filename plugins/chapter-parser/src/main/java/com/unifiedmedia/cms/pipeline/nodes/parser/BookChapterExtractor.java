package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Chapter extraction used directly by the fixed information-extraction stage. */
public final class BookChapterExtractor {
    private static final int MAX_CUSTOM_PATTERN_LENGTH = 512;
    private static final Pattern NUMBERED_TITLE = Pattern.compile("(?U)^(\\d+)(?:[、｜|]\\s*\\S.*|[.．:：]\\s*[^\\d\\s].*|\\s+\\S.*|$)");
    private static final Pattern ENCLOSED_TITLE = Pattern.compile(
            "(?U)^(?:[（(\\[［〔【]([0-9零〇一二两三四五六七八九十百千万]+)[)）\\]］〕】](?:\\s*\\S.*)?|([一二两三四五六七八九十百千万]{1,6}))$");
    private static final Pattern NAMED_ENCLOSED_TITLE = Pattern.compile(
            "(?U)^(?:🔒\\s*)?([\\p{L}\\p{N}][^()（）\\r\\n]{0,59}?)[（(]([0-9零〇一二两三四五六七八九十百千万]+|完)[)）]$");
    private static final Pattern SUFFIX_NUMBERED_TITLE = Pattern.compile(
            "^(?:([\\p{IsHan}]{2,24})([0-9]{1,4}|[（(]完[）)])[／/])?([\\p{IsHan}]{2,24})([0-9]{1,4})$");
    private static final Pattern NARRATIVE_LINE = Pattern.compile("^[\\p{IsHan}“‘「『].*[。！？].*");
    private static final Pattern REPEATED_HEADING = Pattern.compile("(?U)^(.+?)\\s+\\1$");
    private static final Pattern DECORATED_TITLE = Pattern.compile("(?U)^[☆★✦✧][、:：]\\s*[\\p{L}\\p{N}].*");
    private static final Pattern PAGE_CHAPTER = Pattern.compile(
            "(?U)^(?:[PN]|[0-9]+)-(第[零〇一二两三四五六七八九十百千万0-9]+章)-[0-9]+$");
    /** 紧贴式短标题，以问句/感叹号收尾（如「第1章你是谁？」「第2章出发！」）。 */
    private static final Pattern PUNCTUATED_GLUED_TITLE = Pattern.compile(
            "(?U)^第\\s*[零〇一二两三四五六七八九十百千万0-9]+\\s*[章回]\\S[^。！？？!?；;]{0,15}[？！?!]$");
    /** 从紧贴式标题提取章序，用于章序连续性与同序号正文回声判定。 */
    private static final Pattern GLUED_ORDINAL = Pattern.compile(
            "(?U)^第\\s*([零〇一二两三四五六七八九十百千万0-9]+)\\s*[章回]");
    public ChapterCatalog extract(BookDocument document, ChapterCatalog nativeChapters, Object customPattern) {
        Objects.requireNonNull(document, "document");
        if (nativeChapters != null) {
            if (!nativeChapters.sourceDocumentHash().equals(document.contentHash()))
                throw new IllegalStateException("文件内目录与当前正文不匹配");
            if (nativeChapters.chapters().stream().anyMatch(chapter -> chapter.charOffset() > document.content().length() || chapter.lineNumber() > document.lineCount()))
                throw new IllegalStateException("文件内目录范围不合法");
            if (customPattern instanceof String pattern && !pattern.isBlank())
                throw new IllegalArgumentException("结构化EPUB使用原书目录，当前自定义正则仅适用于文本输入");
            return nativeChapters;
        }
        Pattern pattern = buildCustomPattern(customPattern);
        return ChapterCatalog.of(document.contentHash(), extractChapters(document.content(), pattern), pattern != null);
    }

    // ---- 章节目录（拆成独立 pattern 列表，避免巨型正则转义问题） ----
    private static final Pattern[] CHAPTER_PATTERNS = {
            Pattern.compile("(?U)^[—–─━=-]{2,}\\s*第\\s*[零〇一二两三四五六七八九十百千万0-9]+\\s*[章回部卷集节](?:\\s+[^\\r\\n]*?|[—–─━=-]*)[—–─━=-]{2,}$"),
            // 常见导出站点给明确章节标记额外添加序号/装饰，不把正文编号清单当章节。
            Pattern.compile("(?U)^(?:\\d+[、.．]|[☆★✦✧][、:：]?)\\s*第\\s*[零〇一二两三四五六七八九十百千万\\d]+\\s*[章回部卷集节](?:\\s.*|[：:].*|$)"),
            Pattern.compile("(?U)^(?:\\d+[、.．]|[☆★✦✧][、:：]?)\\s*Chapter\\s*\\d+.*", Pattern.CASE_INSENSITIVE),
            // 第N章/回/部/卷/集/节（正文同行）
            Pattern.compile("(?U)^第\\s*\\d+\\s*[章回部卷集节][\\s：:].*"),
            Pattern.compile("(?U)^第\\s*[零一二三四五六七八九十百千万]+\\s*[章回部卷集节][\\s：:].*"),
            // 章节标记独占一行（正文在下一行）
            Pattern.compile("(?U)^第\\s*\\d+\\s*[章回部卷集节]\\s*$"),
            Pattern.compile("(?U)^第\\s*[零一二三四五六七八九十百千万]+\\s*[章回部卷集节]\\s*$"),
            // Compact exports keep the explicit chapter marker but omit its separating space
            // （如「第1章进组」）。含句读/句号的叙述句（「第二章的正文。」）由本条排除；
            // 问号/感叹号收尾的短标题由 PUNCTUATED_GLUED_TITLE 识别，再做章序/布局佐证。
            Pattern.compile("(?U)^第\\s*[零〇一二两三四五六七八九十百千万0-9]+\\s*[章回]\\S[^。！？？!?；;]*$"),
            PUNCTUATED_GLUED_TITLE,
            // Volume-prefixed abbreviated English chapter headings from exported text.
            Pattern.compile("(?U)^(?:【第[零〇一二两三四五六七八九十百千万0-9]+卷】.{0,65}\\s+)?chap\\.?\\s*[0-9]+(?:\\s.*|$)", Pattern.CASE_INSENSITIVE),
            // 英文
            Pattern.compile("(?U)^Chapter\\s*\\d+.*", Pattern.CASE_INSENSITIVE),
            // 特殊章节名
            Pattern.compile("(?U)^(序章|尾声|后记|前言|楔子|终章|番外|文案)$"),
            // 中文数字序号 一、xxx
            Pattern.compile("(?U)^[一二三四五六七八九十百千万]{1,4}[\\s、]\\S"),
            // 数字 + 分隔符 1. xxx / 1、xxx / 1｜xxx
            NUMBERED_TITLE,
            // 括号编号以及独占行中文编号，另校验序列与正文间隔。
            ENCLOSED_TITLE,
            NAMED_ENCLOSED_TITLE,
            SUFFIX_NUMBERED_TITLE,
            // ◎xxx◎
            Pattern.compile("(?U)◎[^◎]+◎"),
            // ===xxx===
            Pattern.compile("(?U)===[^=]+==="),
            // ☆xxx
            Pattern.compile("(?U)^[☆★✦✧]\\s*[\\p{L}\\p{N}].*"),
            DECORATED_TITLE,
            // 1 ◆ xxx
            Pattern.compile("(?U)^\\d+\\s+[☪☆★✦✧◆◇▲△▼▽■□●○]"),
            // 卷N / 第N卷
            Pattern.compile("(?U)^卷[一二三四五六七八九十百千萬\\d]+"),
            Pattern.compile("(?U)^第[一二三四五六七八九十百千萬\\d]+卷"),
            // 番N
            Pattern.compile("(?U)^番[一二三四五六七八九十百千萬\\d]+"),
    };

    // ==================== 正文切分与偏移（BookDocument 语义） ====================

    /**
     * 按行切分正文，行号/偏移与 {@link BookDocument} 行统计语义一致：
     * 分隔符为 CRLF、CR、LF、NEL（U+0085）、LS（U+2028）、PS（U+2029）。
     * 返回的行内容<b>不含</b>行分隔符；行 N（1 起）对应列表第 N-1 项。
     */
    static List<String> splitLinesPreservingOffsets(String content) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < content.length()) {
            char c = content.charAt(i);
            int sepLen = 0;
            if (c == '\r') {
                sepLen = (i + 1 < content.length() && content.charAt(i + 1) == '\n') ? 2 : 1;
            } else if (c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                sepLen = 1;
            }
            if (sepLen > 0) {
                lines.add(content.substring(start, i));
                i += sepLen;
                start = i;
            } else {
                i++;
            }
        }
        lines.add(content.substring(start));
        return lines;
    }

    /** 行首字符在正文中的偏移（行号 1 起）。 */
    static int lineStartOffset(String content, List<Integer> lineStarts, int oneBasedLine) {
        return lineStarts.get(oneBasedLine - 1);
    }

    /** 预计算每行起始偏移（与 {@link #splitLinesPreservingOffsets} 同一切分规则）。 */
    static List<Integer> computeLineStartOffsets(String content) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        int i = 0;
        while (i < content.length()) {
            char c = content.charAt(i);
            int sepLen = 0;
            if (c == '\r') {
                sepLen = (i + 1 < content.length() && content.charAt(i + 1) == '\n') ? 2 : 1;
            } else if (c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                sepLen = 1;
            }
            if (sepLen > 0) {
                i += sepLen;
                starts.add(i);
            } else {
                i++;
            }
        }
        return starts;
    }

    // ==================== 章节目录提取（含真实 charOffset） ====================

    /**
     * 从正文中提取章节：lineNumber 为 1 起行号，charOffset 为该行首字符在
     * {@code content} 中的真实偏移。目录按 lineNumber 严格递增（ChapterCatalog 不变量）。
     */
    List<ChapterInfo> extractChapters(String content, Pattern customPattern) {
        List<Integer> lineStarts = computeLineStartOffsets(content);
        List<String> lines = splitLinesPreservingOffsets(content);

        List<ChapterInfo> chapters = new ArrayList<>();
        String previousPageChapter = "";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty()) continue;
            if (line.length() > 120) continue; // 过长非标题
            if(customPattern==null)line=line.replaceFirst("(?U)^(?:章节目录|正文)[\\s:：]*(?=第\\s*[零〇一二两三四五六七八九十百千万\\d]+\\s*[章回部卷集节]|(?:\\d+[、.．]\\s*)?(?i:chapter)\\s*\\d+)","");

            String format = matchChapter(line, customPattern);
            if (customPattern == null) {
                var pageHeading = PAGE_CHAPTER.matcher(line);
                if (pageHeading.matches()) {
                    line = pageHeading.group(1);
                    String ordinal = line.substring(1, line.length() - 1);
                    String key = ordinalValue(ordinal).toString();
                    if (key.equals(previousPageChapter)) continue;
                    previousPageChapter = key;
                    format = "chapter";
                }
            }
            if ("numbered".equals(format) || "enclosed".equals(format)) {
                // Some exports print the heading twice. Keep the first source offset.
                var repeated = REPEATED_HEADING.matcher(line);
                if (repeated.matches()) line = repeated.group(1);
                if (!chapters.isEmpty()) {
                    var previous = chapters.get(chapters.size() - 1);
                    if (previous.title().equals(line) && previous.lineNumber() == i) continue;
                }
            }
            if (format != null) {
                int oneBasedLine = i + 1;
                if (customPattern == null && !chapters.isEmpty()) {
                    var previous = chapters.get(chapters.size() - 1);
                    if (DECORATED_TITLE.matcher(previous.title()).matches()
                            && oneBasedLine - previous.lineNumber() <= 3
                            && lines.subList(previous.lineNumber(), i).stream().allMatch(String::isBlank)) {
                        String namedTitle = previous.title().replaceFirst("(?U)^[☆★✦✧][、:：]\\s*", "").replaceAll("(?U)\\s+", "");
                        if (namedTitle.equals(line.replaceAll("(?U)\\s+", ""))
                                || line.matches("[0-9]+")) continue;
                    }
                }
                chapters.add(new ChapterInfo(
                        line.replaceAll("\\s+", " ").trim(),
                        oneBasedLine,
                        lineStartOffset(content, lineStarts, oneBasedLine),
                        format
                ));
            }
        }

        // Named star headings need repeated, spaced sections. An isolated decorative
        // line or a dense instruction list is not a catalog.
        var decorated = chapters.stream().filter(c -> c.format().equals("decorated")).toList();
        var supportedDecorated = new HashSet<Integer>();
        for (int i = 1; i < decorated.size(); i++) {
            var previous = decorated.get(i - 1);
            var current = decorated.get(i);
            if (current.lineNumber() - previous.lineNumber() >= 5) {
                supportedDecorated.add(previous.lineNumber());
                supportedDecorated.add(current.lineNumber());
            }
        }
        chapters.removeIf(c -> c.format().equals("decorated") && !supportedDecorated.contains(c.lineNumber()));

        // A repeated title with a trailing ordinal is a catalog only when an actual
        // body-separated series establishes it. Keep source gaps, locks and finales.
        var namedEnclosed=chapters.stream().filter(c -> c.format().equals("named_enclosed")).toList();
        if(!namedEnclosed.isEmpty()) {
            boolean explicitParents=chapters.stream().anyMatch(c -> List.of("chapter","hui","bu","volume","ji","jie","english").contains(c.format()));
            var groups=new LinkedHashMap<String,List<ChapterInfo>>();
            for(var chapter:namedEnclosed) {
                var marker=NAMED_ENCLOSED_TITLE.matcher(chapter.title());marker.matches();
                groups.computeIfAbsent(marker.group(1),key -> new ArrayList<>()).add(chapter);
            }
            var supportedNames=new HashSet<String>();
            for(var group:groups.entrySet()) {
                boolean sequentialPair=false,bodySeparated=true;var series=group.getValue();
                for(int i=1;i<series.size();i++) {
                    var previous=series.get(i-1);var current=series.get(i);
                    if(current.lineNumber()-previous.lineNumber()<5
                            ||lines.subList(previous.lineNumber(),current.lineNumber()-1).stream().allMatch(String::isBlank)) {
                        bodySeparated=false;break;
                    }
                    var before=NAMED_ENCLOSED_TITLE.matcher(previous.title());before.matches();
                    var after=NAMED_ENCLOSED_TITLE.matcher(current.title());after.matches();
                    if(!before.group(2).equals("完")&&!after.group(2).equals("完")
                            &&ordinalValue(after.group(2)).subtract(ordinalValue(before.group(2))).equals(BigInteger.ONE))sequentialPair=true;
                }
                if(sequentialPair&&bodySeparated)supportedNames.add(group.getKey());
            }
            chapters.removeIf(c -> {
                if(!c.format().equals("named_enclosed"))return false;
                var marker=NAMED_ENCLOSED_TITLE.matcher(c.title());marker.matches();
                return explicitParents||!supportedNames.contains(marker.group(1));
            });
        }

        // Plain trailing numbers are only a fallback for a repeated heading series
        // visually separated from indented narrative, never a dense list or code block.
        var suffixNumbered=chapters.stream().filter(c -> c.format().equals("named_suffix")).toList();
        if(!suffixNumbered.isEmpty()) {
            boolean explicitParents=chapters.stream().anyMatch(c -> List.of("chapter","hui","bu","volume","ji","jie","english").contains(c.format()));
            var supportedLines=new HashSet<Integer>();
            if(!explicitParents) {
                record SuffixHeading(ChapterInfo chapter,BigInteger number,BigInteger leftNumber,boolean finale) {}
                var groups=new LinkedHashMap<String,List<SuffixHeading>>();
                for(int i=0;i<suffixNumbered.size();i++) {
                    var chapter=suffixNumbered.get(i);
                    if(!lines.get(chapter.lineNumber()-1).stripTrailing().equals(chapter.title()))continue;
                    int end=i+1<suffixNumbered.size()?suffixNumbered.get(i+1).lineNumber()-1:lines.size();
                    if(end-chapter.lineNumber()<7)continue;
                    int paragraphs=0,indented=0,sentences=0;
                    for(String raw:lines.subList(chapter.lineNumber(),end)) {
                        String body=raw.strip();if(body.isEmpty())continue;paragraphs++;
                        if(raw.startsWith("　　")||raw.startsWith("  ")||raw.startsWith("\t")) {
                            indented++;if(NARRATIVE_LINE.matcher(body).matches())sentences++;
                        }
                    }
                    if(sentences<3||indented*4<paragraphs*3)continue;
                    var marker=SUFFIX_NUMBERED_TITLE.matcher(chapter.title());marker.matches();
                    boolean finale=marker.group(2)!=null&&marker.group(2).contains("完");
                    BigInteger left=marker.group(2)==null||finale?null:ordinalValue(marker.group(2));
                    String series=marker.group(1)==null?marker.group(3):marker.group(1)+"/"+marker.group(3);
                    groups.computeIfAbsent(series,key -> new ArrayList<>()).add(new SuffixHeading(chapter,ordinalValue(marker.group(4)),left,finale));
                }
                for(var group:groups.entrySet()) {
                    var series=group.getValue();int sequentialPairs=0,leftPairs=0;boolean leftValid=true;
                    for(int i=1;i<series.size();i++) {
                        var before=series.get(i-1);var after=series.get(i);
                        if(after.number().subtract(before.number()).equals(BigInteger.ONE))sequentialPairs++;
                        if(before.finale()||after.finale()&&i!=series.size()-1)leftValid=false;
                        if(before.leftNumber()!=null&&after.leftNumber()!=null
                                &&after.leftNumber().subtract(before.leftNumber()).equals(BigInteger.ONE))leftPairs++;
                    }
                    if(series.size()>=3&&sequentialPairs>=2&&leftValid&&(!group.getKey().contains("/")||leftPairs>=1))
                        series.forEach(heading -> supportedLines.add(heading.chapter().lineNumber()));
                }
            }
            chapters.removeIf(c -> c.format().equals("named_suffix")&&!supportedLines.contains(c.lineNumber()));
        }

        // A bracketed run restarting at one under an explicit chapter is a subsection,
        // not another peer chapter. Preserve mixed styles that continue the chapter numbers.
        boolean underNamedChapter = false, seenBracketRun = false;
        var nestedBracketStyles = new HashSet<Character>();
        for (var iterator = chapters.iterator(); iterator.hasNext();) {
            var chapter = iterator.next();
            if (List.of("chapter", "hui", "bu", "volume", "ji", "jie", "english").contains(chapter.format())) {
                underNamedChapter = true;
                seenBracketRun = false;
            } else if (chapter.format().equals("enclosed")) {
                var marker = ENCLOSED_TITLE.matcher(chapter.title());
                marker.matches();
                if (marker.group(1) != null) {
                    char style = chapter.title().charAt(0);
                    if (!seenBracketRun && underNamedChapter && ordinalValue(marker.group(1)).equals(BigInteger.ONE))
                        nestedBracketStyles.add(style);
                    seenBracketRun = true;
                    if (underNamedChapter && nestedBracketStyles.contains(style)) iterator.remove();
                }
            }
        }

        // 紧贴式问号/感叹号短标题：句末标点本身不构成标题证据，还需章序连续与正文布局佐证；
        // 与上一标题同章序的行视为正文回声，不生成第二个目录项。
        var punctuated=chapters.stream().filter(c->c.format().equals("chapter_punct")).toList();
        if(!punctuated.isEmpty()) {
            var explicit=Set.of("chapter","chapter_punct","hui","bu","volume","ji","jie","english");
            var unsupported=new HashSet<Integer>();
            for(var candidate:punctuated) {
                var ordinal=gluedOrdinal(candidate.title());
                if(ordinal.isEmpty()){unsupported.add(candidate.lineNumber());continue;}
                int pos=0;
                while(pos<chapters.size()&&chapters.get(pos).lineNumber()!=candidate.lineNumber())pos++;
                ChapterInfo previous=null,next=null;
                for(int i=pos-1;i>=0;i--) if(explicit.contains(chapters.get(i).format())){previous=chapters.get(i);break;}
                for(int i=pos+1;i<chapters.size();i++) if(explicit.contains(chapters.get(i).format())){next=chapters.get(i);break;}
                int bodyEnd=next==null?lines.size():next.lineNumber()-1;
                long bodyAfter=lines.subList(candidate.lineNumber(),bodyEnd).stream().filter(l->!l.isBlank()).count();
                if(previous!=null) {
                    var previousOrdinal=gluedOrdinal(previous.title());
                    if(previousOrdinal.isPresent()&&previousOrdinal.get().equals(ordinal.get())){
                        // 同序号回声：上一标题就是同一章，本行是正文复述
                        unsupported.add(candidate.lineNumber());continue;
                    }
                }
                long bodyBefore=previous==null
                        ?lines.subList(0,candidate.lineNumber()-1).stream().filter(l->!l.isBlank()).count()
                        :lines.subList(previous.lineNumber(),candidate.lineNumber()-1).stream().filter(l->!l.isBlank()).count();
                boolean continuous=previous!=null&&gluedOrdinal(previous.title())
                        .map(value->value.add(BigInteger.ONE).equals(ordinal.get())).orElse(false)&&bodyBefore>=1
                        ||next!=null&&gluedOrdinal(next.title())
                        .map(value->ordinal.get().add(BigInteger.ONE).equals(value)).orElse(false)&&bodyAfter>=1
                        ||ordinal.get().equals(BigInteger.ONE)&&previous==null&&bodyBefore<=6;
                if(bodyAfter<1||!continuous)unsupported.add(candidate.lineNumber());
            }
            chapters.removeIf(c->c.format().equals("chapter_punct")&&unsupported.contains(c.lineNumber()));
        }

        // Bare enumeration needs a chapter-like sequence and space for actual body text.
        // A single numbered narrative line, or a dense numbered list, is not a catalog.
        var numbered = chapters.stream().filter(c -> c.format().equals("numbered") || c.format().equals("enclosed")).toList();
        if (!numbered.isEmpty()) {
            var supported = new HashSet<Integer>();
            for (int i = 1; i < numbered.size(); i++) {
                var previous = numbered.get(i - 1);
                var current = numbered.get(i);
                var before = (previous.format().equals("numbered") ? NUMBERED_TITLE : ENCLOSED_TITLE).matcher(previous.title());
                var after = (current.format().equals("numbered") ? NUMBERED_TITLE : ENCLOSED_TITLE).matcher(current.title());
                before.matches();
                after.matches();
                String previousNumber = before.group(1) != null ? before.group(1) : before.group(2);
                String currentNumber = after.group(1) != null ? after.group(1) : after.group(2);
                if (ordinalValue(currentNumber).subtract(ordinalValue(previousNumber)).equals(BigInteger.ONE)
                        && current.lineNumber() - previous.lineNumber() >= 5) {
                    supported.add(previous.lineNumber());
                    supported.add(current.lineNumber());
                }
            }
            var enclosed = numbered.stream().filter(c -> c.format().equals("enclosed")).toList();
            // Once a spaced, enclosed catalog is established, preserve source jumps/resets.
            // A dense checklist or isolated bracketed number still cannot establish a catalog.
            boolean keepEnclosedGaps = enclosed.stream().anyMatch(c -> supported.contains(c.lineNumber()))
                    && java.util.stream.IntStream.range(1,enclosed.size()).allMatch(i -> enclosed.get(i).lineNumber() - enclosed.get(i-1).lineNumber() >= 5);
            chapters.removeIf(c -> !supported.contains(c.lineNumber()) && (c.format().equals("numbered")
                    || c.format().equals("enclosed") && !keepEnclosedGaps));
        }
        // 智能过滤：如果匹配密度过大（中位间隔 < 5 行），自动提高门限
        if (chapters.size() > 3) {
            chapters = filterSparseChapters(chapters, lines.size());
        }

        return chapters;
    }

    /** 显式章节标题（含中文/英文紧贴式）中的章序；无法判定时为空。 */
    private static Optional<BigInteger> gluedOrdinal(String title) {
        Matcher marker=GLUED_ORDINAL.matcher(title);
        if(marker.find())return Optional.of(ordinalValue(marker.group(1)));
        Matcher english=Pattern.compile("(?i)^chap(?:ter)?\\s*([0-9]+)").matcher(title);
        if(english.find())return Optional.of(new BigInteger(english.group(1)));
        return Optional.empty();
    }

    /** Shared by explicit page headers and enumerated headings; syntax is matched by their patterns. */
    private static BigInteger ordinalValue(String ordinal) {
        if (ordinal.matches("[0-9]+")) return new BigInteger(ordinal);
        int total = 0, section = 0, digit = 0;
        for (char number : ordinal.toCharArray()) {
            int value = "零一二三四五六七八九".indexOf(number);
            if (number == '〇') value = 0;
            if (number == '两') value = 2;
            if (value >= 0) digit = value;
            else if (number == '万') { total += (section + digit) * 10000; section = 0; digit = 0; }
            else {
                int unit = number == '十' ? 10 : number == '百' ? 100 : 1000;
                section += (digit == 0 ? 1 : digit) * unit;
                digit = 0;
            }
        }
        return BigInteger.valueOf(total + section + digit);
    }

    private Pattern buildCustomPattern(Object configured) {
        if (configured == null || configured instanceof String value && value.isBlank()) {
            return null;
        }
        if (!(configured instanceof String patternStr)) {
            throw new IllegalStateException("customPattern 配置必须是字符串");
        }
        String normalized = patternStr.trim();
        if (normalized.length() > MAX_CUSTOM_PATTERN_LENGTH) {
            throw new IllegalStateException("customPattern 配置过长（最多 512 个字符）");
        }
        try {
            return Pattern.compile(normalized, Pattern.MULTILINE);
        } catch (PatternSyntaxException e) {
            // 配置错误必须显式失败，不能静默退回内置规则；消息不回显用户正则。
            throw new IllegalStateException("customPattern 不是合法的正则表达式");
        }
    }

    private String matchChapter(String line, Pattern customPattern) {
        if (customPattern != null && customPattern.matcher(line).matches()) return "custom";
        for (Pattern p : CHAPTER_PATTERNS) {
            if (p.matcher(line).matches()) {
                if (p == PUNCTUATED_GLUED_TITLE) return "chapter_punct";
                if (p == NUMBERED_TITLE) return "numbered";
                if (p == ENCLOSED_TITLE) return "enclosed";
                if (p == NAMED_ENCLOSED_TITLE) return "named_enclosed";
                if (p == SUFFIX_NUMBERED_TITLE) return "named_suffix";
                if (p == DECORATED_TITLE) return "decorated";
                if (line.contains("章")) return "chapter";
                if (line.contains("回")) return "hui";
                if (line.contains("部")) return "bu";
                if (line.contains("卷")) return "volume";
                if (line.contains("集")) return "ji";
                if (line.contains("节")) return "jie";
                if (line.toLowerCase().contains("chapter")) return "english";
                return "special";
            }
        }
        return null;
    }

    /**
     * 过滤过于密集的匹配（正文中的数字行被误识别）
     */
    private List<ChapterInfo> filterSparseChapters(List<ChapterInfo> raw, int totalLines) {
        if (raw.size() <= 1) return raw;

        // 计算中位行间隔
        List<Integer> gaps = new ArrayList<>();
        for (int i = 1; i < raw.size(); i++) {
            gaps.add(raw.get(i).lineNumber() - raw.get(i - 1).lineNumber());
        }
        List<Integer> sorted = new ArrayList<>(gaps);
        sorted.sort(Integer::compareTo);
        int medianGap = sorted.get(sorted.size() / 2);

        // 中位间隔 < 5 行 → 大概率是正文数字被误识别，自动提高门限
        int minGap = 5;
        if (medianGap < minGap) {
            int threshold = Math.max(medianGap * 3, minGap);
            List<ChapterInfo> filtered = new ArrayList<>();
            filtered.add(raw.get(0));
            for (int i = 1; i < raw.size(); i++) {
                if (raw.get(i).lineNumber() - filtered.get(filtered.size() - 1).lineNumber() >= threshold) {
                    filtered.add(raw.get(i));
                }
            }
            return filtered;
        }
        return raw;
    }

}
