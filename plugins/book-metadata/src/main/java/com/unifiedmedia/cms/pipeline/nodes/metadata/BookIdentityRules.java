package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.core.EmbeddedTitleEvidence;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared book identity rules, independent of the pipeline adapter and format dispatch.
 * Extracts from a logical filename and bounded front matter; emits fields plus evidence.
 *
 * <p>从 ChapterParserNode 迁入的确定性逻辑：书名_作者 / 书名(作者) / 书名｜作者 /
 * 书名-作者 / 《书名》正文标记 / 作者：正文标记 / GL/BL/BG 属性标签 / 无意义文件名
 * fallback。
 *
 * <p>职责边界：不读文件系统 / VfsFile / TargetFile；不读写 AssetDraft；不写
 * PipelineData；不实现 EntityDataOperator；不调 LLM、不访问网络。无可靠结果时
 * 输出显式空结果（不伪造 Unknown Title/Author）；不记录正文与绝对路径。
 * 推断值置信度 ≤ MEDIUM，绝不伪装成锁定值。
 */
final class BookIdentityRules {

    // ---- 作者（正文标记） ----
    private static final Pattern AUTHOR_PATTERN = Pattern.compile(
            "^[\\t \\p{Zs}\\uFEFF]*(?:本书)?(?:作者(?:名称)?|Author|著者|著)(?:[\\t \\p{Zs}]*[:：][\\t \\p{Zs}]*|[\\t \\p{Zs}]+)([^\\r\\n]{1,80})$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern AUTHOR_ALT_PATTERN = Pattern.compile(
            "^(.{2,8})\\s*著\\s*$", Pattern.MULTILINE);
    private static final Pattern PLAIN_BYLINE = Pattern.compile(
            "^[\\t 　]*([\\p{IsHan}][\\p{IsHan}A-Za-z0-9·？?！!：:]{0,99})[\\t 　]*(?:[bB][yY]|[Ｂｂ][Ｙｙ])[\\t 　]*([^\\r\\n]{1,80})$", Pattern.MULTILINE);
    private static final Pattern PLAIN_AUTHOR_BYLINE = Pattern.compile(
            "^[\\t 　]*[^\\r\\n]{1,100}?[\\t 　]+作者(?:[\\t 　]*[:：][\\t 　]*|(?=[A-Za-z]))([^\\r\\n]{1,80})$", Pattern.MULTILINE);
    private static final Pattern EDITION_BRACKETS = Pattern.compile("（[^）]*）|\\([^)]*\\)|\\[[^\\]]*\\]|【[^】]*】");
    private static final Pattern EDITION_NOTE = Pattern.compile(
            "(?i)(?:整理|未校对|未精校|精校版?|校对版?|改造版|修订版[0-9０-９]+(?:[—–~～至-][0-9０-９]+)?|全本|全集|完结|已完结|完本|全文完|正文完|完|补肉版|肉全|补全版|含车|无删减版|[0-9０-９]+番外|番外(?:完|全)?|含番外|附带番外|台版|实体书版|隐含的片段|小番外|特典|无删减|未删减|无广告|TXT|EPUB|[+＋、,，\\s])+");
    private static final Pattern CHARACTER_NOTE = Pattern.compile(
            "主角|男主|女主|男配|女配|人设|主攻|主受|[攻受](?:[+＋×Xx]|[Vv][Ss]).*[攻受]|[\\p{IsHan}]{2,}[\\t ]*(?:[Vv][Ss]|[×Xx])[\\t ]*[\\p{IsHan}]{2,}");
    private static final Pattern GENRE_NOTE = Pattern.compile("(?i)(?:古代|现代|都市|灵异|温馨|青春|校园|爆笑|HE|BE|[\\t +＋、,，/])+");
    private static final Pattern FIRST_CHAPTER = Pattern.compile(
            "(?i)^(?:[—–─━=-]{2,}[\\t ]*)?(?:第[0-9零〇一二三四五六七八九十百千万两]+[章节回卷部]|Chapter[\\t ]+[0-9]+|序章(?:[\\t :：]|$)|正文(?:[\\t :：]|$)|[☆★✦✧][、:：][\\t ]*\\S).*");


    /** Extraction keeps source spelling; BookTaxonomy owns synonym normalization. */
    private static final Map<String, String> GENRE_HINT_MAP = Map.ofEntries(
            Map.entry("GL", "GL"), Map.entry("BL", "BL"),
            Map.entry("BG", "BG"), Map.entry("GB", "GB"),
            Map.entry("TL", "TL"),
            Map.entry("百合", "百合"), Map.entry("耽美", "耽美"),
            Map.entry("言情", "言情"), Map.entry("纯爱", "纯爱"),
            Map.entry("女尊", "女尊"), Map.entry("男尊", "男尊")
    );

    static boolean relationshipNote(String text) {
        return text.length()>=8&&Pattern.compile("[\\p{IsHan}].*(?:[Vv][Ss]|[×Xx]).*[\\p{IsHan}]").matcher(text).find();
    }
    static void separateRelationshipNotes(Map<String,FieldValue> fields) {
        var notes=new LinkedHashSet<String>();
        for(String role:List.of("categories","tags")) {
            var value=fields.get(role);
            if(value==null||value.locked())continue;
            var retained=new ArrayList<String>();
            for(String term:(List<String>)value.value()) {
                if(relationshipNote(term))notes.add(term);else retained.add(term);
            }
            if(retained.isEmpty())fields.remove(role);
            else fields.put(role,new FieldValue(List.copyOf(retained),value.confidence(),value.sourceUrl(),false));
        }
        if(!notes.isEmpty())fields.putIfAbsent("tagline",FieldValue.of(String.join("；",notes),Confidence.MEDIUM));
    }

    BasicMetadataExtractor.Result extract(BasicMetadataExtractor.Input input) {
        String logicalName = input.logicalName();
        String content = input.frontMatter();

        // 正文开头（简介区）：第一章前的内容（有界，防超大正文截取浪费）
        String intro = introOf(content);

        var parsed = parseFilename(logicalName);
        String title = parsed.title();
        String author = parsed.author();
        List<String> genreHints = parsed.genreHints();

        if (title != null && title.matches("新建[\\t 　]*(?:文本|文本文档|文档)(?:[\\t 　]*[（(][0-9０-９]+[）)])?")) title = null;
        String rawHeaderTitle = extractTitleFromIntro(intro, title);
        String headerAuthor = extractAuthorFromIntro(intro);
        // Explicit headers outrank unlabelled filename guesses.
        boolean sameSignedAuthor = author != null && author.equals(headerAuthor);
        String filenameTitle = title == null ? null : normalizeTitle(title);
        String headerTitle=sameSignedAuthor&&filenameTitle!=null&&explicitFilenameIdentity("title",logicalName)
                &&(filenameTitle+"。").equals(rawHeaderTitle)?filenameTitle:rawHeaderTitle;
        // An explicitly named file already chooses one of a jointly signed pair of names.
        // Body order supplies aliases, not a reason to replace that chosen primary.
        boolean signedFilenameMember=sameSignedAuthor&&filenameTitle!=null&&headerTitle!=null
                &&explicitFilenameIdentity("title",logicalName)
                &&java.util.Arrays.stream(headerTitle.split("[/／]")).map(BookIdentityRules::normalizeTitle).anyMatch(filenameTitle::equals);
        boolean headerVariant = filenameTitle != null && headerTitle != null
                && headerTitle.matches(Pattern.quote(filenameTitle) + "[\\[（(][^\\]）)]+[\\]）)]");
        if (isMeaninglessFilename(title) || !headerVariant && !signedFilenameMember && (!explicitFilenameIdentity("title", logicalName)
                || sameSignedAuthor)) {
            String introTitle = headerTitle;
            if (introTitle != null) {
                title = introTitle;
            }
        }

        if (headerAuthor != null && (author == null || !explicitFilenameIdentity("author", logicalName))) {
            author = headerAuthor;
        }

        // ── 组装 EnrichmentResult（推断值 ≤ MEDIUM；不锁定） ──
        Map<String, FieldValue> fields = new LinkedHashMap<>();
        boolean blurbSplit=false;
        var embedded=input.embeddedMetadata();
        if(!embedded.isEmpty()) {
            fields.putAll(embedded);
            // Conversion tools often copy the entire filename into dc:title. Only split
            // when the filename independently supplies the same explicit title/author pair.
            var embeddedTitle=fields.get("title");
            if(embeddedTitle!=null&&embeddedTitle.value() instanceof String value) {
                var embeddedName=parseFilename(value);
                if(!embeddedTitle.locked()&&parsed.author()!=null&&embeddedName.author()!=null
                        &&normalizeTitle(parsed.title()).equals(normalizeTitle(embeddedName.title()))
                        &&parsed.author().equals(embeddedName.author())) {
                    fields.remove("title");
                } else if(!embeddedTitle.locked()) {
                    // Conversion tools also append the book's blurb/announcement/first body
                    // line to the clean title inside dc:title (2026-11-23 pollution round).
                    // Adopt the clean title only when the filename or a marked front-matter
                    // title independently supplies the same clean head; the source value is
                    // never rewritten and stays on record as embedded-metadata evidence.
                    var summary=embedded.get("summary");
                    var assessed=EmbeddedTitleEvidence.assess(value,head->{
                        var headName=parseFilename(head);
                        return headName.title()!=null&&(normalizeTitle(headName.title()).equals(filenameTitle)
                                || headerTitle!=null&&normalizeTitle(headName.title()).equals(normalizeTitle(headerTitle)));
                    },intro,summary!=null&&summary.value() instanceof String description?description:null);
                    var embeddedBlurbHead=assessed.corroboratedTitle()==null?null:parseFilename(assessed.corroboratedTitle());
                    if(embeddedBlurbHead!=null) {
                        title=normalizeTitle(embeddedBlurbHead.title());
                        if(!embeddedBlurbHead.genreHints().isEmpty()) {
                            var merged=new ArrayList<>(genreHints);
                            for(var hint:embeddedBlurbHead.genreHints())if(!merged.contains(hint))merged.add(hint);
                            genreHints=List.copyOf(merged);
                        }
                        fields.remove("title");
                        blurbSplit=true;
                    } else title=value;
                } else title=value;
            }
            var embeddedAuthor=fields.get("author");
            if(embeddedAuthor!=null&&embeddedAuthor.value() instanceof String value) {
                if(!embeddedAuthor.locked()&&com.unifiedmedia.cms.pipeline.core.BookAuthorNames.isPlaceholder(value))fields.remove("author");
                else author=value;
            }
            for(String key:List.of("authors","creators")) {
                var field=fields.get(key);
                if(field!=null&&!field.locked()&&field.value() instanceof List<?> names) {
                    var cleaned=names.stream().filter(item->key.equals("authors")
                            ? !com.unifiedmedia.cms.pipeline.core.BookAuthorNames.isPlaceholder((String)item)
                            : !(item instanceof Map<?,?> creator&&"AUTHOR".equals(creator.get("role"))
                                &&com.unifiedmedia.cms.pipeline.core.BookAuthorNames.isPlaceholder((String)creator.get("name")))).toList();
                    if(cleaned.isEmpty())fields.remove(key);
                    else if(!cleaned.equals(names))fields.put(key,new FieldValue(cleaned,field.confidence(),field.sourceUrl(),field.locked()));
                }
            }
        }
        if (title != null && !title.isBlank()) {
            // 文件名/正文《标记》书名是强信号，但仍是推断 → MEDIUM
            fields.putIfAbsent("title", FieldValue.of(normalizeTitle(title), Confidence.MEDIUM));
        }
        // A jointly signed header supports alternate titles; a random slash in a filename does not.
        if(headerTitle!=null&&headerAuthor!=null&&title!=null&&!embedded.containsKey("title")&&!embedded.containsKey("aliases")
                && !headerTitle.matches(".*(?:合集|合订|短篇集|作品集).*")) {
            var names=java.util.Arrays.stream(normalizeTitle(headerTitle).split("[/／]"))
                    .map(String::strip).filter(name->!name.isBlank()).distinct().toList();
            String current=normalizeTitle(title);
            if(names.size()>1&&names.size()<=8&&(current.equals(normalizeTitle(headerTitle))||names.contains(current))) {
                String primary=names.contains(current)?current:names.get(0);
                fields.put("title",FieldValue.of(primary,Confidence.MEDIUM));
                fields.put("aliases",FieldValue.of(names.stream().filter(name->!name.equals(primary)).toList(),Confidence.MEDIUM));
            }
        }
        if (sameSignedAuthor && headerVariant && !embedded.containsKey("title") && !embedded.containsKey("aliases")) {
            fields.put("aliases", FieldValue.of(List.of(headerTitle), Confidence.MEDIUM));
        }
        if (author != null && !author.isBlank()) {
            fields.putIfAbsent("author", FieldValue.of(author.trim(), Confidence.MEDIUM));
        }
        if (!genreHints.isEmpty()) {
            // Orientation/genre is a type, not a content theme. It must not occupy
            // the missing tags field and prevent actual body themes from being analyzed.
            fields.putIfAbsent("categories", FieldValue.of(List.copyOf(genreHints), Confidence.MEDIUM));
            // 供 Analyzer 交叉验证参考的提示字段（显式端口消费，非 PipelineData）
            fields.putIfAbsent("genreHints", FieldValue.of(String.join(",", genreHints), Confidence.MEDIUM));
        }

        var evidence = new LinkedHashMap<String, List<BasicMetadataExtractor.Evidence>>();
        // Extract labelled metadata only from the bounded introduction. Words in a
        // title, recommendation or story are not automatically subjects of this work.
        for (String key : List.of("categories", "tags")) {
            if (embedded.containsKey(key)) continue;
            var names = new java.util.LinkedHashSet<String>();
            var origins = new ArrayList<BasicMetadataExtractor.Evidence>();
            if (key.equals("categories")) names.addAll(genreHints);
            else names.addAll(parsed.tags());
            if (!names.isEmpty()) origins.add(new BasicMetadataExtractor.Evidence(
                    BasicMetadataExtractor.EvidenceSource.FILE_NAME, 0, logicalName.length()));
            String label = key.equals("categories")
                    ? "(?:本书|作品|文章)?(?:分类|类型|体裁)" : "(?:内容|作品|本书)?标签";
            Matcher labelled = Pattern.compile("(?m)^[\\t 　]*" + label + "[\\t 　]*[:：][\\t 　]*([^\\r\\n]+)").matcher(intro);
            while (labelled.find()) {
                String list = labelled.group(1).replaceFirst("[\\t 　|｜]+(?:作者|简介|主角|配角|标签|类型|状态)[\\t 　]*[:：].*$", "").strip();
                // Exported Chinese label lists use spaces; English multi-word names
                // retain spaces. No translation or semantic synonym merging here.
                String separators = key.equals("categories") ? "[,，、;；|｜/／—–-]+" : "[,，、;；|｜]+|[\\t 　 ]+[—–-][\\t 　 ]+";
                var parts = java.util.Arrays.stream(list.split(separators)).map(String::strip)
                        .flatMap(part -> part.matches("[\\p{IsHan}\\t 　 ]+")
                                ? java.util.Arrays.stream(part.split("[\\t 　 ]+")) : java.util.stream.Stream.of(part))
                        .filter(part -> !part.isBlank() && part.length() <= 50 && !part.matches(".*[:：].*")).toList();
                if (!parts.isEmpty()) {
                    names.addAll(parts);
                    int offset = input.frontMatter().indexOf(labelled.group());
                    origins.add(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,
                            Math.max(0, offset), Math.max(0, offset) + labelled.group().length()));
                }
            }
            if (!names.isEmpty()) {
                fields.put(key, FieldValue.of(List.copyOf(names), Confidence.MEDIUM));
                evidence.put(key, List.copyOf(origins));
            }
        }
        fields.forEach((key, value) -> {
            if (evidence.containsKey(key)) return;
            if (embedded.containsKey(key) && value.equals(embedded.get(key))) {
                evidence.put(key,List.of(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA,0,0)));
            } else {
                // Rules may normalize punctuation or map an abbreviation. This is the
                // relevant source region, not a fabricated exact substring match.
                boolean header = key.equals("aliases") || key.equals("author") && value.value().equals(headerAuthor)
                        || key.equals("title") && headerTitle != null && headerTitle.contains(value.value().toString());
                int start=header&&value.value() instanceof String text?input.frontMatter().indexOf(text):-1;
                int end=start>=0?start+value.value().toString().length():header?input.frontMatter().length():logicalName.length();
                evidence.put(key,List.of(new BasicMetadataExtractor.Evidence(header
                        ? BasicMetadataExtractor.EvidenceSource.FRONT_MATTER : BasicMetadataExtractor.EvidenceSource.FILE_NAME,
                        Math.max(0,start),end)));
            }
        });
        // 「题名 - 文案」拆分采用干净题名后，来源 dc:title 仍作为文件内资料证据保留，
        // 审阅方可以在不改写来源的前提下追溯原值。
        if(blurbSplit&&evidence.containsKey("title")) {
            var origins=new ArrayList<>(evidence.get("title"));
            origins.add(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA,0,0));
            evidence.put("title",List.copyOf(origins));
        }
        return new BasicMetadataExtractor.Result(new EnrichmentResult("book_identity", fields),evidence);
    }

    static boolean explicitFilenameIdentity(String key, String name) {
        if (key.equals("title")) return name.matches(".*《[^》]+》.*");
        return Pattern.compile("(?i)(?:作者|著者|Author)[\\t ]*[:：]|(?:[_＿\\t ]|》)by[\\t ]*").matcher(name).find();
    }

    /** Outer title delimiters are filename notation, not part of the work's name. */
    static String normalizeTitle(String title) {
        String value=title.strip();
        while(value.length()>2 && value.startsWith("《") && value.endsWith("》")
                && value.indexOf('》')==value.length()-1) value=value.substring(1,value.length()-1).strip();
        return value;
    }

    // ==================== 简介区（正文开头，有界截取） ====================

    /** 第一章前的内容；行切分与 BookDocument 行统计语义一致。有界：最多取前 200 行。 */
    static String introOf(String content) {
        // Bound both allocations and evidence: a mention inside the story is not a title/author header.
        List<String> lines = splitLines(content.substring(0, Math.min(content.length(), 65536)));
        int end = Math.min(lines.size(), 200);
        for (int i = 0; i < end; i++) {
            if (!FIRST_CHAPTER.matcher(lines.get(i).trim()).matches()) continue;
            // Exported chapter pages can put a byline immediately below the heading.
            // Stop at the first prose line; never search the chapter body for an author.
            if (AUTHOR_PATTERN.matcher(String.join("\n", lines.subList(0, i))).find()) { end = i; break; }
            int headerEnd = i + 1;
            while (headerEnd < Math.min(end, i + 5)) {
                String line = lines.get(headerEnd).strip();
                if (!line.isEmpty() && !AUTHOR_PATTERN.matcher(line).matches()) break;
                headerEnd++;
            }
            end = headerEnd;
            break;
        }
        return String.join("\n", lines.subList(0, end)).trim();
    }

    /** 行切分：CRLF/CR/LF/NEL/LS/PS（与 BookDocument 行统计一致）。 */
    static List<String> splitLines(String content) {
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

    // ==================== 文件名解析（输入为 BookDocument 逻辑名，无路径） ====================

    private record ParsedFilename(String title, String author, List<String> genreHints, List<String> tags) {
        ParsedFilename(String title, String author, List<String> genreHints) {
            this(title, author, genreHints, List.of());
        }
        ParsedFilename(String title, String author) {
            this(title, author, List.of());
        }
    }

    /** 从文件名末尾扫描 genre hints（如 "流水过客GL" 末尾的 GL）。 */
    private List<String> extractGenreHintsFromName(String name) {
        List<String> hints = new ArrayList<>();
        if (name == null) return hints;
        for (var entry : GENRE_HINT_MAP.entrySet()) {
            if (name.endsWith(entry.getKey())) {
                hints.add(entry.getValue());
            }
        }
        return hints;
    }

    /** 书名-作者 / 书名(作者) / 书名｜作者 / 书名_作者_XXX 等。 */
    private ParsedFilename parseFilename(String fileName) {
        String base = fileName.replaceFirst("(?i)\\.(?:txt|epub|pdf|docx|mobi|azw3)$", "").trim();
        if (base.isBlank()) return new ParsedFilename(null, null);
        // A numeric list index outside explicit title marks is not part of the title.
        // Keep numbers inside the marks, and unmarked numeric titles, intact.
        base = base.replaceFirst("^[0-9０-９]+[\\t .．、)）_-]*(?=《[^》]+》)", "");

        // Known collection labels before an explicit title are packaging, not part of that title.
        base = base.replaceFirst("(?i)^(?:(?:【(?:(?:整理|热文|推文|独家|付费)+|推荐[+＋]*|短故事|(?:豆瓣|起点|晋江|番茄|长佩)(?:老文|新文|热文|[0-9]+(?:[.．][0-9]+)?[w万千]?收藏)|[0-9]+(?:[.．][0-9]+)?[w万千]?收藏)】|\\[短故事\\])[\\t ]*)+(?!(?:作者|著者|Author)[\\t ]*[:：])(?=\\S)", "");
        base = base.replaceFirst("[（(]公众号[）)]$", "").trim();
        var prefixHints = new ArrayList<String>();
        // A known bracketed genre before explicit title marks is a collection label.
        // Leave bracketed words inside the title, and unknown prefixes, untouched.
        while (true) {
            Matcher genrePrefix = Pattern.compile("(?i)^(GL|BL|BG|GB)[\\t ]*(?=《|[\\p{IsHan}【［\\[])").matcher(base);
            if (genrePrefix.find()) {
                String hint = GENRE_HINT_MAP.get(genrePrefix.group(1).toUpperCase(Locale.ROOT));
                if (!prefixHints.contains(hint)) prefixHints.add(hint);
                base = base.substring(genrePrefix.end());
                continue;
            }
            Matcher bracketGenre = Pattern.compile("^[【［\\[]([^】］\\]]+)[】］\\]][\\t ]*(?=\\S)").matcher(base);
            if (!bracketGenre.find()) break;
            String label = bracketGenre.group(1);
            String hint = GENRE_HINT_MAP.get(label.toUpperCase(Locale.ROOT));
            if (hint == null && List.of("校园", "娱乐圈", "快穿", "重生", "都市").contains(label)) hint = label;
            if (hint == null) break;
            if (!prefixHints.contains(hint)) prefixHints.add(hint);
            base = base.substring(bracketGenre.end());
        }

        // Explicit filename labels outrank separators; edition notes must be removed as complete groups.
        Matcher namedAuthor=Pattern.compile("(?i)^(.+?)(?:(?:作者|著者|Author)[\\t ]*[:：][\\t ]*|[_＿\\t ]+by[\\t ]*|(?<=》)by[\\t ]*)(.+)$").matcher(base);
        if(namedAuthor.matches()) {
            String title=removeEditionNotes(namedAuthor.group(1)).replaceFirst("[_＿\\s]+$", "").trim();
            Matcher primary = Pattern.compile("^《([^》]+)》(.*)$").matcher(title);
            if (primary.matches()) {
                String suffix = primary.group(2).strip();
                if (suffix.isEmpty() || suffix.matches("^(?:又名|别名|原名).*")
                        || suffix.matches("^[\\p{IsHan}]{1,8}(?:、[\\p{IsHan}]{1,8})+$"))
                    title = "《" + primary.group(1).strip() + "》";
            }
            var orientation=Pattern.compile("(?i)(GL|BL|BG|GB)(?=》?$)").matcher(title);
            if(orientation.find()) {
                String term=orientation.group(1).toUpperCase(Locale.ROOT);
                if(!prefixHints.contains(term))prefixHints.add(term);
            }
            String rawAuthor=removeEditionNotes(namedAuthor.group(2));
            var tags=new ArrayList<String>();
            // Only a delimited suffix fully composed of known descriptors can be
            // separated from a byline. Preserve underscores inside pen names.
            Matcher themes=Pattern.compile("[_＿]((?:青春校园|青春|校园|爆笑|情有独钟|青梅竹马|日久生情|甜文|爽文|重生|穿越|快穿|娱乐圈|温馨|轻松|HE|BE|[_＿、,， 　])+)$").matcher(rawAuthor);
            if(themes.find()) {
                Matcher words=Pattern.compile("青春校园|青春|校园|爆笑|情有独钟|青梅竹马|日久生情|甜文|爽文|重生|穿越|快穿|娱乐圈|温馨|轻松|HE|BE").matcher(themes.group(1));
                while(words.find()) if(!tags.contains(words.group()))tags.add(words.group());
                if(tags.size()>1)rawAuthor=rawAuthor.substring(0,themes.start());
                else tags.clear(); // A single word may still be part of an underscored pen name.
            }
            String author=cleanAuthor(rawAuthor);
            if(!title.isBlank()&&!author.isBlank())return new ParsedFilename(title,author,prefixHints,List.copyOf(tags));
        }
        base=removeEditionNotes(base).trim();
        Matcher titleOnly=Pattern.compile("^《([^》]+)》[\\t ]*$").matcher(base);
        if(titleOnly.matches())return new ParsedFilename("《"+titleOnly.group(1).trim()+"》",null,prefixHints);

        // A closing book-title mark is an explicit boundary; underscores may belong to
        // the author's name rather than separating title and author.
        Matcher marked = Pattern.compile("^《([^》]+)》\\s*[_＿]?\\s*(.+)$").matcher(base);
        if (marked.matches()) {
            String author = marked.group(2).replaceFirst("^(?:作者|著)\\s*[:：]?\\s*", "").trim();
            // Multiple unlabelled Chinese names may be the cast; do not invent one composite author.
            if (author.matches("^[\\p{IsHan}]{2,8}(?:[\\t \\p{Zs}、，,]+[\\p{IsHan}]{2,8})+$"))
                return new ParsedFilename("《" + marked.group(1).trim() + "》", null, prefixHints);
            if (!author.isBlank() && !author.matches("[0-9]+[万字]*")
                    && !author.matches("^[（(\\[【|｜—–-].*")
                    && !GENRE_HINT_MAP.containsKey(author.toUpperCase(Locale.ROOT)))
                return new ParsedFilename("《" + marked.group(1).trim() + "》", author,prefixHints);
        }

        // Legacy malformed endings are tolerated, but never delete these words from inside a title.
        base = base.replaceFirst("(?:完结|全本|精校)[)）]?(?=[（(](?:GL|BL|BG|GB)[)）]$)", "");
        // Removing a trailing status from malformed '(完结)' labels must not leave
        // an unmatched closing delimiter in the title (e.g. '书名完结)(GL)').
        if (base.indexOf('(') < 0) base = base.replaceAll("\\)", "");
        if (base.indexOf('（') < 0) base = base.replaceAll("）", "");
        base = base.replaceAll("\\s+", " ").trim();
        if (base.isBlank()) return new ParsedFilename(null, null);

        // 1. 书名_作者（下划线分隔判断）
        if (base.contains("_")) {
            String[] parts = base.split("_");
            if (parts.length >= 2) {
                String t = parts[0].trim();
                String a = parts[1].trim();
                boolean orientationByline=parts.length==2&&!prefixHints.isEmpty()
                        &&a.matches("[\\p{IsHan}]{2,12}")&&!CHARACTER_NOTE.matcher(a).find()
                        &&!List.of("青春校园","校园","爆笑","甜文","爽文","重生","穿越","快穿","娱乐圈").contains(a);
                boolean isLikelySeparator = orientationByline || t.endsWith("》") || t.endsWith("」") || t.endsWith("』")
                        || t.endsWith(")") || t.endsWith("）") || t.endsWith("]")
                        || t.endsWith("】") || t.endsWith("}")
                        || a.startsWith("作者") || a.startsWith("著");
                if (isLikelySeparator) {
                    if (a.matches("\\d+万?") || a.matches("\\d+[千百万]?")) {
                        // 第二部分是字数，不是作者
                    } else if (!a.isBlank() && !a.matches("\\d+")) {
                        return new ParsedFilename(unifyQuiet(t), a, prefixHints);
                    }
                    return new ParsedFilename(unifyQuiet(t), null, prefixHints);
                }
            }
        }

        // 2. 书名｜作者 或 书名|作者
        Matcher mPipe = Pattern.compile("^(.+?)\\s*[|｜]\\s*(.+)$").matcher(base);
        if (mPipe.matches()) {
            return new ParsedFilename(unifyQuiet(mPipe.group(1)), mPipe.group(2).trim(), prefixHints);
        }

        // 3. 书名(作者) 或 书名（作者）
        Matcher mParen = Pattern.compile("^(.+?)\\s*[（(]([^)）]+)[)）]$").matcher(base);
        if (mParen.matches()) {
            String content = mParen.group(2).trim();
            if (content.matches("[0-9０-９]+") || CHARACTER_NOTE.matcher(content).find()) return new ParsedFilename(unifyQuiet(mParen.group(1)), null, prefixHints);
            if (content.matches("(?i)完结|全本|精校|上|中|下|全一册|全\\d+册")) {
                return new ParsedFilename(unifyQuiet(mParen.group(1)), null, prefixHints);
            }
            if (GENRE_HINT_MAP.containsKey(content.toUpperCase(Locale.ROOT)) || GENRE_HINT_MAP.containsKey(content)) {
                String hintText = GENRE_HINT_MAP.getOrDefault(content,
                        GENRE_HINT_MAP.getOrDefault(content.toUpperCase(Locale.ROOT), content));
                if (!prefixHints.contains(hintText)) prefixHints.add(hintText);
                return new ParsedFilename(unifyQuiet(mParen.group(1)), null, prefixHints);
            }
            // Retain the legacy short-name convention, but not trope, copy-number or long-copy guesses.
            if(content.matches("[\\p{IsHan}A-Za-z_·]{2,8}")
                    && !content.matches("第?[零〇一二三四五六七八九十百千万两]+卷")
                    && !List.of("重生","快穿","穿越","校园","青春","爆笑","现代","古代","非变身","变身","双性","禁止倒卖","禁止转载","仅供学习","非卖品").contains(content))
                return new ParsedFilename(unifyQuiet(mParen.group(1)),content,prefixHints);
            return new ParsedFilename(base, null, prefixHints);
        }

        // 4. 书名 - 作者 / 书名—作者 / 书名–作者
        Matcher mDash = Pattern.compile("^(.+?)\\s*[-—–]+\\s*([^-—–]+)$").matcher(base);
        if (mDash.matches()) {
            String a = mDash.group(2).trim();
            if (!a.matches("(?i)[0-9０-９]+|番外|续集|外传|前传|第一季|第二季|上|下|完结|全本|精校|主题代码|TXT|txt") && a.length() <= 10) {
                return new ParsedFilename(unifyQuiet(mDash.group(1)), a, prefixHints);
            }
        }

        // 5. 中文文件名：末尾 genre hint 剥离
        if (base.matches(".*[\\u4e00-\\u9fff].*")) {
            List<String> trailingHints = extractGenreHintsFromName(base);
            if (!trailingHints.isEmpty()) {
                String strippedBase = base;
                for (var entry : GENRE_HINT_MAP.entrySet()) {
                    if (strippedBase.endsWith(entry.getKey())) {
                        strippedBase = strippedBase.substring(0, strippedBase.length() - entry.getKey().length()).trim();
                    }
                }
                for (String hint : trailingHints) if (!prefixHints.contains(hint)) prefixHints.add(hint);
                return new ParsedFilename(strippedBase, null, prefixHints);
            }
            return new ParsedFilename(base.trim(), null, prefixHints);
        }

        // 兜底：纯英文文件名带 genre hint
        List<String> fallbackHints = extractGenreHintsFromName(base);
        if (!fallbackHints.isEmpty()) {
            String strippedBase = base;
            for (var entry : GENRE_HINT_MAP.entrySet()) {
                if (strippedBase.endsWith(entry.getKey())) {
                    strippedBase = strippedBase.substring(0, strippedBase.length() - entry.getKey().length()).trim();
                }
            }
            for (String hint : fallbackHints) if (!prefixHints.contains(hint)) prefixHints.add(hint);
            return new ParsedFilename(strippedBase.isBlank() ? null : strippedBase, null, prefixHints);
        }

        return new ParsedFilename(null, null);
    }

    private String removeEditionNotes(String value) {
        Matcher matcher=EDITION_BRACKETS.matcher(value);
        StringBuilder out=new StringBuilder();
        while(matcher.find()) {
            String group=matcher.group();
            matcher.appendReplacement(out,Matcher.quoteReplacement((EDITION_NOTE.matcher(group.substring(1,group.length()-1).trim()).matches()
                    || group.substring(1,group.length()-1).trim().matches("[0-9０-９]+(?:[—–~～至-][0-9０-９]+)?卷(?:[\\t ]*[0-9０-９]+)?"))?"":group));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private String unifyQuiet(String cleaned) {
        String c = cleaned.trim();
        if (!c.contains("(")) c = c.replaceFirst("\\)+$", "");
        if (!c.contains("（")) c = c.replaceFirst("）+$", "");
        return c.isBlank() ? null : c;
    }

    /** 判断文件名是否无意义。 */
    private boolean isMeaninglessFilename(String title) {
        if (title == null || title.isBlank()) return true;
        if (title.matches("新建[\\t 　]*(?:文本|文本文档|文档)(?:[\\t 　]*[（(][0-9０-９]+[）)])?")) return true;
        if (title.matches("^[a-zA-Z0-9_\\-.]+$") && title.length() <= 10) return true;
        if (title.matches("^[a-f0-9]{8,}$")) return true;
        return false;
    }

    /** Only a standalone title mark or an explicit title-labelled header, never a story mention. */
    private String extractTitleFromIntro(String introText, String filenameTitle) {
        if (introText == null || introText.isBlank()) return null;
        // The filename and a title immediately above an explicit byline corroborate
        // each other. A marked recommendation later in the synopsis does not outrank them.
        Matcher bylineHeader = AUTHOR_PATTERN.matcher(introText);
        while (filenameTitle != null && bylineHeader.find()) {
            String preceding = introText.substring(0, bylineHeader.start()).stripTrailing();
            String signedTitle = preceding.substring(preceding.lastIndexOf('\n') + 1).strip();
            if (normalizeTitle(signedTitle).equals(normalizeTitle(filenameTitle))) return normalizeTitle(signedTitle);
        }
        Matcher m = Pattern.compile("(?m)^[\\t \\uFEFF]*(?:(?:书名|作品名|Title)[\\t ]*[:：][\\t ]*)?[《「『]([^》」』\\r\\n]+)[》」』][\\t ]*$").matcher(introText);
        var titles=new java.util.LinkedHashSet<String>();
        while(m.find()) {
            String candidate=m.group(1).trim(),line=m.group().stripLeading();
            // Corner quotes commonly delimit dialogue, not book titles. Require a label
            // or corroborating filename before promoting such a line to work identity.
            if((line.startsWith("「")||line.startsWith("『"))
                    &&(filenameTitle==null||!normalizeTitle(candidate).equals(normalizeTitle(filenameTitle))))continue;
            titles.add(candidate);
        }
        Matcher inline=Pattern.compile("(?im)^[\\t 　]*(?:(?:书名|作品名|Title)[\\t ]*[:：][\\t ]*)?《([^》\\r\\n]+)》[\\t 　]*(?:(?:作者|著者|Author)[\\t ]*[:：]|by[\\t ]*)[^\\r\\n]+$").matcher(introText);
        while(inline.find())titles.add(inline.group(1).trim());
        Matcher labelled=Pattern.compile("(?im)^[\\t \\p{Zs}\\uFEFF]*(?:书名|作品名|作品名称|本书名称|本书书名|Title)[\\t \\p{Zs}]*[:：][\\t \\p{Zs}]*([^\\r\\n]{1,250})$").matcher(introText);
        while(labelled.find()){
            String title=labelled.group(1).trim();
            if((title.startsWith("「")&&title.endsWith("」"))||(title.startsWith("『")&&title.endsWith("』")))
                title=title.substring(1,title.length()-1).trim();
            Matcher signed=Pattern.compile("^《([^》]+)》[\\t 　]*(?:(?:作者|著者|Author)[\\t ]*[:：]|(?i:by)[\\t ]*).+$").matcher(title);
            if(signed.matches()) title=signed.group(1).trim();
            else title=normalizeTitle(title);
            if(!title.isBlank()&&!title.codePoints().anyMatch(Character::isISOControl))titles.add(title);
        }
        Matcher byline = PLAIN_BYLINE.matcher(introText);
        while (byline.find()) titles.add(byline.group(1).trim());
        // Contradictory headers are not sufficient evidence to replace even a fallback filename.
        return titles.size()==1?titles.iterator().next():null;
    }

    // ==================== 作者提取（从简介文本中） ====================

    private String extractAuthorFromIntro(String introText) {
        if (introText == null || introText.isBlank()) return null;
        Matcher m1 = AUTHOR_PATTERN.matcher(introText);
        var authors=new java.util.LinkedHashSet<String>();
        while(m1.find())authors.add(cleanAuthor(m1.group(1)));
        Matcher inline=Pattern.compile("(?im)^[\\t 　]*(?:[═━─—=-]{2,}[\\t 　]*)?(?:(?:书名|作品名|Title)[\\t ]*[:：][\\t ]*)?《[^》\\r\\n]+》[\\t 　]*(?:(?:作者|著者|Author)[\\t ]*[:：][\\t ]*|by[\\t ]*)([^\\r\\n]{1,80})$").matcher(introText);
        while(inline.find())authors.add(cleanAuthor(inline.group(1)));
        Matcher plain = PLAIN_AUTHOR_BYLINE.matcher(introText);
        while (plain.find()) authors.add(cleanAuthor(plain.group(1)));
        Matcher byline = PLAIN_BYLINE.matcher(introText);
        while (byline.find()) authors.add(cleanAuthor(byline.group(2)));
        if(!authors.isEmpty())return authors.size()==1?authors.iterator().next():null;
        Matcher m2 = AUTHOR_ALT_PATTERN.matcher(introText);
        if (m2.find()) return cleanAuthor(m2.group(1));
        return null;
    }

    private String cleanAuthor(String raw) {
        String author = removeEditionNotes(raw).replaceFirst("[（(](?:完结|已完结|完本|全文完)$", "").replaceFirst("[\\t \\p{Zs}|｜/／]+(?:字数|简介|类型|状态|标签|译者|翻译)[\\t ]*[:：].*$", "").trim();
        Matcher note = Pattern.compile("^(.*)[（(]([^()（）]*)[）)]$").matcher(author);
        return note.matches() && (CHARACTER_NOTE.matcher(note.group(2)).find()||GENRE_NOTE.matcher(note.group(2)).matches()) ? note.group(1).trim() : author;
    }
}
