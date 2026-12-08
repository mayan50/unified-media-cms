package com.unifiedmedia.cms.library.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 内嵌身份线索提取（返工 R2）：目录/后缀只是线索，作品身份优先采信文件内嵌资料。
 * 首包 A 只做本地真实文件的轻量只读解析，不引入付费服务；拿不准一律返回空，交由目录线索保守保留。
 * <ul>
 *   <li>EPUB：container.xml → OPF 的 dc:title/dc:creator（HIGH）；</li>
 *   <li>TXT：首个非空行（MEDIUM，过长/不可信不采用）；</li>
 *   <li>PDF：原始字节中的可读文本片段（LOW，不单独作为拆分依据）；</li>
 *   <li>ZIP/CBZ：只看条目名编号，不臆造作品名。</li>
 * </ul>
 */
@Slf4j
@Component
public class EmbeddedIdentityExtractor {

    private static final String EPUB_TITLE_REVIEW = "epub-opf-title-review";

    public record ContentIdentity(String workTitle, String author, String confidence, String basis) {
        boolean requiresTitleConfirmation() { return EPUB_TITLE_REVIEW.equals(basis); }
    }

    private static final Pattern OPF_PATH = Pattern.compile("full-path\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern DC_TITLE = Pattern.compile("<dc:title[^>]*>([^<]+)</dc:title>");
    private static final Pattern DC_CREATOR = Pattern.compile("<dc:creator[^>]*>([^<]+)</dc:creator>");
    private static final Pattern CJK_RUN = Pattern.compile("[\\u4e00-\\u9fff][\\u4e00-\\u9fffA-Za-z0-9 ·：:，,]{3,40}");
    private static final Pattern TRAILING_EDITION = Pattern.compile(
            "(?i)[\\s·\\-—_]*(?:第?\\s*[0-9一二三四五六七八九十百千]+\\s*(?:章|话|回|节|卷|部|册)|vol\\.?\\s*\\d+|chapter\\s*\\d+|上\\s*册|下\\s*册|完结|全集|合集).*$");
    private static final Pattern DC_DESCRIPTION = Pattern.compile("<dc:description[^>]*>([^<]*)</dc:description>");
    private static final Pattern TRAILING_GENRE = Pattern.compile(
            "(?i)[\\t ]*(?:GL|BL|BG|GB|TL|百合|耽美|言情|纯爱|女尊|男尊|穿书|重生|快穿)$");
    private static final Pattern TRAILING_BRACKET_NOTE = Pattern.compile(
            "[\\t ]*[（(\\[【](?:GL|BL|BG|GB|TL|穿书|重生|快穿|校园|娱乐圈|完结|全本|精校|番外)[）)\\]】]$");

    public Optional<ContentIdentity> extract(Path localFile, String fileName) {
        if (localFile == null || !Files.isRegularFile(localFile)) return Optional.empty();
        String ext = extension(fileName);
        try {
            return switch (ext) {
                case "epub" -> fromEpub(localFile, fileName);
                case "txt" -> fromTxt(localFile);
                case "pdf" -> fromPdf(localFile);
                default -> Optional.empty();
            };
        } catch (Exception e) {
            log.debug("[LibraryIdentity] 内嵌身份提取失败，按目录线索保守处理: {} ({})", fileName, e.getMessage());
            return Optional.empty();
        }
    }

    /** 去掉卷/章/上下册等版本尾巴，使同作品不同载体归一到同一作品名。 */
    public static String normalizeWorkTitle(String raw) {
        if (raw == null) return null;
        String trimmed = raw.replaceAll("[\\r\\n]+", " ").trim();
        String previous;
        do {
            previous = trimmed;
            Matcher m = TRAILING_EDITION.matcher(trimmed);
            if (m.find()) trimmed = trimmed.substring(0, m.start()).trim();
        } while (!trimmed.equals(previous) && !trimmed.isBlank());
        return trimmed.isBlank() ? raw.trim() : trimmed;
    }

    private Optional<ContentIdentity> fromEpub(Path file, String fileName) throws Exception {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry container = zip.getEntry("META-INF/container.xml");
            if (container == null) return Optional.empty();
            String containerXml = readEntry(zip, container, 8192);
            Matcher pathMatcher = OPF_PATH.matcher(containerXml);
            if (!pathMatcher.find()) return Optional.empty();
            ZipEntry opfEntry = zip.getEntry(pathMatcher.group(1));
            if (opfEntry == null) return Optional.empty();
            String opf = readEntry(zip, opfEntry, 1 << 18);
            Matcher titleMatcher = DC_TITLE.matcher(opf);
            if (!titleMatcher.find()) return Optional.empty();
            String rawTitle=normalizeWorkTitle(titleMatcher.group(1).trim());
            Matcher description=DC_DESCRIPTION.matcher(opf);
            String stem=fileName.replaceFirst("(?i)\\.epub$","").strip();
            var titleEvidence=com.unifiedmedia.cms.pipeline.core.EmbeddedTitleEvidence.assess(rawTitle,
                    head->comparableTitle(head).equals(comparableTitle(stem)),
                    description.find()?description.group(1):null);
            String title=titleEvidence.corroboratedTitle()==null?rawTitle:titleEvidence.corroboratedTitle();
            Matcher creatorMatcher = DC_CREATOR.matcher(opf);
            String author = creatorMatcher.find() ? creatorMatcher.group(1).trim() : null;
            boolean ambiguous=titleEvidence.suspectedBlurb()&&titleEvidence.corroboratedTitle()==null;
            return Optional.of(new ContentIdentity(title,author,ambiguous?"LOW":"HIGH",ambiguous?EPUB_TITLE_REVIEW:"epub-opf"));
        }
    }

    /** 比较用主干：剥去末尾题材标记、括注与卷册/完结尾巴。 */
    private static String comparableTitle(String value) {
        String out = value.strip();
        String previous;
        do {
            previous = out;
            Matcher genre = TRAILING_GENRE.matcher(out);
            if (genre.find()) out = out.substring(0, genre.start()).strip();
            Matcher bracket = TRAILING_BRACKET_NOTE.matcher(out);
            if (bracket.find()) out = out.substring(0, bracket.start()).strip();
            out = normalizeWorkTitle(out);
        } while (!out.equals(previous));
        return out;
    }

    private Optional<ContentIdentity> fromTxt(Path file) throws Exception {
        try (var lines = Files.lines(file, StandardCharsets.UTF_8)) {
            String first = lines.map(String::trim).filter(s -> !s.isBlank()).findFirst().orElse(null);
            if (first == null) return Optional.empty();
            // 过长首行更像正文而非题名，不采纳。
            if (first.length() > 80) return Optional.empty();
            return Optional.of(new ContentIdentity(normalizeWorkTitle(first), null, "MEDIUM", "txt-heading"));
        }
    }

    private Optional<ContentIdentity> fromPdf(Path file) throws Exception {
        byte[] head = Files.readAllBytes(file);
        if (head.length > 8192) {
            byte[] truncated = new byte[8192];
            System.arraycopy(head, 0, truncated, 0, 8192);
            head = truncated;
        }
        String raw = new String(head, StandardCharsets.UTF_8);
        Matcher m = CJK_RUN.matcher(raw);
        String best = null;
        while (m.find()) {
            String candidate = m.group().trim();
            if (best == null || candidate.length() > best.length()) best = candidate;
        }
        if (best == null) return Optional.empty();
        return Optional.of(new ContentIdentity(normalizeWorkTitle(best), null, "LOW", "pdf-text-scan"));
    }

    private static String readEntry(ZipFile zip, ZipEntry entry, int maxBytes) throws Exception {
        try (var in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) >= 0 && out.size() < maxBytes) {
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
