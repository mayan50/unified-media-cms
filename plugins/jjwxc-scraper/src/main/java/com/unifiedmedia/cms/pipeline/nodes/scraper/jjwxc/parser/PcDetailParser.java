package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PC 详情页（onebook.php）解析器。
 * <p>
 * PC 页独有：封面图、连载开始日期。
 * 其余字段也解析，但可被 wap 页补充。
 */
public class PcDetailParser {

    private static final Pattern WORD_COUNT_PATTERN = Pattern.compile("(\\d+)字");
    /** 章节首发时间，取第一个即为连载开始日期 */
    private static final Pattern CHAPTER_FIRST_DATE_PATTERN = Pattern.compile(
            "章节首发时间[：:]\\s*(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2})");
    /** 纯日期格式，作为 fallback */
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})\\s+\\d{2}:\\d{2}:\\d{2}");

    /**
     * 解析 PC 详情页 HTML，将结果写入 MergedDetail。
     */
    public static void parse(String html, MergedDetail detail) {
        Document doc = Jsoup.parse(html);

        // 标题
        Element el = doc.selectFirst("[itemprop=articleSection]");
        if (el != null) detail.setTitle(el.text().trim());

        // 作者
        el = doc.selectFirst("[itemprop=author]");
        if (el != null) {
            detail.addAuthor(el.text().trim());
            var authorLinks=el.select("a[href]");
            var enclosingLink=el.closest("a[href]");
            if(enclosingLink!=null)authorLinks.add(enclosingLink);
            for(var link:authorLinks)try {
                var uri=java.net.URI.create("https://www.jjwxc.net/").resolve(link.attr("href"));
                if(!"www.jjwxc.net".equals(uri.getHost())||!"/oneauthor.php".equals(uri.getPath())||uri.getUserInfo()!=null)continue;
                var id=Pattern.compile("(?:^|&)authorid=([0-9]{1,20})(?:&|$)").matcher(java.util.Objects.toString(uri.getQuery(),""));
                if(id.find())detail.putExtra("authorId",id.group(1));
            }catch(IllegalArgumentException ignored){}
        }

        // 简介
        el = doc.selectFirst("#novelintro");
        if (el != null) detail.setSummary(el.text().trim());

        // 封面 — PC 页独有，_src 是真实封面（懒加载），src 是占位图
        el = doc.selectFirst("img[itemprop=image]");
        if (el != null) {
            String coverUrl = el.attr("_src");
            if (coverUrl == null || coverUrl.isBlank()) {
                coverUrl = el.attr("src");
            }
            if (coverUrl != null && !coverUrl.isBlank()) {
                detail.setCoverUrl(coverUrl);
            }
        }

        // 标签 — "内容标签：" 后的链接
        Element tagsSpan = doc.selectFirst("span:contains(内容标签：)");
        if (tagsSpan != null && tagsSpan.parent() != null) {
            Elements tagLinks = tagsSpan.parent().select("a[href*=bookbase.php?bq=]");
            for (Element link : tagLinks) {
                detail.addTag(link.text().trim());
            }
        }

        // 完结状态
        el = doc.selectFirst("[itemprop=updataStatus]");
        if (el != null) {
            String text = el.text().trim();
            if (text.contains("连载")) detail.setCompletionStatus("ongoing");
            else if (text.contains("完结")) detail.setCompletionStatus("completed");
        }

        // 字数
        el = doc.selectFirst("[itemprop=wordCount]");
        if (el != null) {
            Matcher m = WORD_COUNT_PATTERN.matcher(el.text());
            if (m.find()) {
                detail.setWordCount(Long.parseLong(m.group(1)));
            }
        }

        // 类型
        el = doc.selectFirst("[itemprop=genre]");
        if (el != null) {
            String genre = el.text().trim();
            if (!genre.isBlank()) detail.setGenre(genre);
        }

        // 连载开始日期 — 取第一个"章节首发时间"
        // 章节列表中每个章节都有首发时间，第一个就是连载开始日期
        Matcher dateMatcher = CHAPTER_FIRST_DATE_PATTERN.matcher(html);
        if (dateMatcher.find()) {
            detail.setPublishDate(dateMatcher.group(1).trim());
        }

        // 所属系列 — PC 页独有，过滤"无所属系列"等无效值
        el = doc.selectFirst("[itemprop=series]");
        if (el != null) {
            String seriesName = el.text().trim();
            if (!seriesName.isBlank() && !seriesName.startsWith("无所属")) {
                detail.setSeriesName(seriesName);
            }
        }
    }
}
