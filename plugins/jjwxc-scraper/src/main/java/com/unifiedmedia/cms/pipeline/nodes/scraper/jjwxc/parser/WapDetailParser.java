package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * wap 详情页（book2/NOVELID）解析器。
 * <p>
 * wap 页独有：一句话简介、主角/配角、签约状态。
 * 无封面图（封面由 PC 页提供）。
 * <p>
 * 页面使用 gb18030 编码，但 JjwxcHttpClient.fetchHtml 已处理解码，
 * 传入的 html 已是正确的 Unicode 字符串。
 */
public class WapDetailParser {

    private static final Pattern TITLE_PATTERN = Pattern.compile("《([^》]+)》");
    private static final Pattern META_AUTHOR_PATTERN = Pattern.compile("<meta name=\"author\" content=\"([^,\"]+)");
    private static final Pattern META_KEYWORDS_PATTERN = Pattern.compile("<meta name=\"keywords\" content=\"([^\"]+)\"");
    private static final Pattern STATUS_PATTERN = Pattern.compile("状态[：:]([^<]+)");
    private static final Pattern ONE_LINE_SUMMARY_PATTERN = Pattern.compile("一句话简介[：:]([^<]+)");
    private static final Pattern THEME_PATTERN = Pattern.compile("立意[：:]([^<]+)");
    private static final Pattern INTRO_PATTERN = Pattern.compile("<li id=\"novelintro\"[^>]*>(.*?)</li>", Pattern.DOTALL);
    private static final Pattern WORD_COUNT_PATTERN = Pattern.compile("(\\d+)字");
    /** 类型：原创-xxx 或 衍生-xxx（去掉末尾的视角部分如"-女主视角"） */
    private static final Pattern GENRE_PATTERN = Pattern.compile("(?:原创|衍生)-[^\\s<]+");
    private static final Pattern MAIN_CHAR_PATTERN = Pattern.compile("主角[：:]([^┃]+)");
    private static final Pattern SUPPORT_CHAR_PATTERN = Pattern.compile("配角[：:]([^┃]+)");

    /**
     * 解析 wap 详情页 HTML，将结果写入 MergedDetail。
     * 不覆盖 MergedDetail 中已有的值（PC 先解析则 PC 优先）。
     */
    public static void parse(String html, MergedDetail detail) {
        // 标题
        if (detail.getTitle() == null) {
            Matcher m = TITLE_PATTERN.matcher(html);
            if (m.find()) detail.setTitle(m.group(1).trim());
        }

        // 作者
        if (detail.getAuthors().isEmpty()) {
            Matcher m = META_AUTHOR_PATTERN.matcher(html);
            if (m.find()) detail.addAuthor(m.group(1).trim());
        }

        // 简介
        if (detail.getSummary() == null) {
            Matcher m = INTRO_PATTERN.matcher(html);
            if (m.find()) {
                String intro = stripHtml(m.group(1)).trim();
                intro = intro.replaceFirst("^简介[：:]\\s*", "");
                detail.setSummary(intro);
            }
        }

        // 一句话简介 — wap 独有，写入 MergedDetail 字段（由调用方写入 AssetDraft.tagline）
        Matcher m = ONE_LINE_SUMMARY_PATTERN.matcher(html);
        if (m.find()) {
            detail.setOneLineSummary(m.group(1).trim());
        }

        // 状态行 — 格式如 "已签约/完结/185107字"，wap 信息更详细
        m = STATUS_PATTERN.matcher(html);
        if (m.find()) {
            String statusText = m.group(1).trim();
            parseStatusLine(statusText, detail);
        }

        // 立意 — wap 独有
        m = THEME_PATTERN.matcher(html);
        if (m.find()) {
            detail.setTheme(m.group(1).trim());
        }

        // 字数（如果 PC 页没取到）
        if (detail.getWordCount() == null) {
            m = WORD_COUNT_PATTERN.matcher(html);
            if (m.find()) {
                detail.setWordCount(Long.parseLong(m.group(1)));
            }
        }

        // 类型（wap 更详细，如 "原创-言情-近代现代-爱情-女主视角"）
        // 视角必须单独提取，因为 PC 页 genre 不含视角，genre 可能已被 PC 填充
        m = GENRE_PATTERN.matcher(html);
        if (m.find()) {
            String genreRaw = m.group(0).trim();
            // 提取视角部分（如"女主视角"、"主受视角"），独立于 genre
            Matcher perspectiveMatcher = Pattern.compile("-([^-]*视角)$").matcher(genreRaw);
            if (perspectiveMatcher.find() && detail.getPerspective() == null) {
                detail.setPerspective(perspectiveMatcher.group(1).trim());
            }
            // genre（去掉视角部分）仅在 PC 没设时才设
            if (detail.getGenre() == null) {
                String genre = genreRaw.replaceAll("-[^-]*视角$", "");
                detail.setGenre(genre);
            }
        }

        // 标签 — 从 meta keywords 提取（格式：《标题》,作者,标签1 标签2,...）
        if (detail.getTags().isEmpty()) {
            m = META_KEYWORDS_PATTERN.matcher(html);
            if (m.find()) {
                parseTagsFromKeywords(m.group(1), detail);
            }
        }

        // 主角/配角 — 从 meta keywords 提取
        m = META_KEYWORDS_PATTERN.matcher(html);
        if (m.find()) {
            parseCharactersFromKeywords(m.group(1), detail);
        }
    }

    // ────────────────── 内部解析 ──────────────────

    /**
     * 解析状态行，如 "已签约/完结/185107字" 或 "已签约/连载中/12345字"。
     */
    private static void parseStatusLine(String statusText, MergedDetail detail) {
        String[] parts = statusText.split("/");

        for (String part : parts) {
            String p = part.trim();
            // 签约状态
            if (p.contains("签约") && detail.getSigningStatus() == null) {
                detail.setSigningStatus(p);
            }
            if (p.contains("完结") && detail.getCompletionStatus() == null) {
                detail.setCompletionStatus("completed");
            }
            if (p.contains("连载") && detail.getCompletionStatus() == null) {
                detail.setCompletionStatus("ongoing");
            }
            Matcher m = WORD_COUNT_PATTERN.matcher(p);
            if (m.find() && detail.getWordCount() == null) {
                detail.setWordCount(Long.parseLong(m.group(1)));
            }
        }
    }

    /**
     * 从 meta keywords 提取标签。
     * keywords 格式：《标题》,作者,标签1 标签2 主角：XXX ┃ 配角：YYY ┃ 其它：...
     * 标签在第3个逗号段中，位于"主角："之前。
     */
    private static void parseTagsFromKeywords(String keywords, MergedDetail detail) {
        String[] parts = keywords.split(",");
        if (parts.length < 3) return;

        String tagSegment = parts[2].trim();
        // 去掉"主角：XXX"及之后的内容（它们可能和标签在同一逗号段）
        int mainCharIdx = tagSegment.indexOf("主角");
        if (mainCharIdx > 0) {
            tagSegment = tagSegment.substring(0, mainCharIdx).trim();
        }

        String[] tagTokens = tagSegment.split("\\s+");
        for (String tag : tagTokens) {
            if (!tag.startsWith("主角") && !tag.startsWith("配角")) {
                detail.addTag(tag);
            }
        }
    }

    /**
     * 从 meta keywords 解析主角和配角，拆分为独立角色名列表。
     * 晋江格式："主角：桑稚，段嘉许 ┃ 配角：许子期易尘..."
     */
    private static void parseCharactersFromKeywords(String keywords, MergedDetail detail) {
        Matcher m = MAIN_CHAR_PATTERN.matcher(keywords);
        if (m.find()) {
            String raw = m.group(1).trim();
            int commaIdx = raw.indexOf(',');
            if (commaIdx > 0) raw = raw.substring(0, commaIdx).trim();
            if (!raw.isEmpty()) {
                // 顿号或逗号分隔
                detail.setMainCharacters(raw);
            }
        }

        m = SUPPORT_CHAR_PATTERN.matcher(keywords);
        if (m.find()) {
            String raw = m.group(1).trim();
            int commaIdx = raw.indexOf(',');
            if (commaIdx > 0) raw = raw.substring(0, commaIdx).trim();
            if (!raw.isEmpty()) {
                detail.setSupportingCharacters(raw);
            }
        }
    }

    /** 简易 HTML 标签剥离 */
    private static String stripHtml(String text) {
        return text.replaceAll("<[^>]+>", "");
    }
}
