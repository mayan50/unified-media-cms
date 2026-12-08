package com.unifiedmedia.cms.library.service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-23 目录名污染轮：库扫描入口的最小反例。转换工具把
 * 「文件名主干 - 文案/公告/正文首行」整段写进 dc:title；文件名独立给出
 * 同一干净主干时采用头段，证据不足沿用现有保守行为。
 */
class EmbeddedIdentityExtractorPollutionTest {
    private final EmbeddedIdentityExtractor extractor=new EmbeddedIdentityExtractor();

    private Path epub(@TempDir Path dir,String fileName,String dcTitle,String dcDescription) throws Exception {
        var file=dir.resolve(fileName);
        try(var zip=new ZipOutputStream(Files.newOutputStream(file))){
            zip.putNextEntry(new ZipEntry("META-INF/container.xml"));
            zip.write(("<?xml version=\"1.0\"?><container><rootfiles><rootfile full-path=\"OEBPS/content.opf\" "
                    +"media-type=\"application/oebps-package+xml\"/></rootfiles></container>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("OEBPS/content.opf"));
            zip.write(("<?xml version=\"1.0\"?><package xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                    +"<metadata><dc:title>"+dcTitle+"</dc:title>"
                    +"<dc:creator>闵然</dc:creator>"
                    +"<dc:description>"+dcDescription+"</dc:description>"
                    +"</metadata></package>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }

    @Test void punctuationInLegitimateSubtitleIsNotBlurbEvidence(@TempDir Path dir) throws Exception {
        String title = "大明 - 朱元璋，朱棣与帝国的形成";
        String name = "大明.epub";
        var file = epub(dir,name,title,"独立简介");
        assertEquals(title,extractor.extract(file,name).orElseThrow().workTitle());
    }

    @Test void independentlyNamedHyphenatedTitleKeepsItsFullStem(@TempDir Path dir) throws Exception {
        String title = "大明 - 朱元璋与帝国的历史起点";
        String name = title + ".epub";
        var file = epub(dir,name,title + " - 公告：欢迎收藏。","独立简介");
        assertEquals(title,extractor.extract(file,name).orElseThrow().workTitle());
    }

    @Test void pollutedTitleIsReplacedByCleanFilenameStem(@TempDir Path dir) throws Exception {
        var file=epub(dir,"余生为期.epub",
                "余生为期 - 接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。 已完结旧文：孤掷温柔",
                "一个独立的简介文案，与题名无关。");
        var identity=extractor.extract(file,"余生为期.epub").orElseThrow();
        assertEquals("余生为期",identity.workTitle());
        assertEquals("闵然",identity.author());
    }

    @Test void genreSuffixDifferenceStillMatchesCleanStem(@TempDir Path dir) throws Exception {
        var file=epub(dir,"纯属意外.epub",
                "纯属意外 GL - 我是个驸马，专职小白脸。 公告：本文于十一月一日开VIP",
                "简介。");
        assertEquals("纯属意外 GL",extractor.extract(file,"纯属意外.epub").orElseThrow().workTitle());
    }

    @Test void cleanTitleStaysVerbatim(@TempDir Path dir) throws Exception {
        var file=epub(dir,"余生为期.epub","余生为期（典藏版）","简介。");
        assertEquals("余生为期（典藏版）",extractor.extract(file,"余生为期.epub").orElseThrow().workTitle());
    }

    @Test void shortSubtitleIsNotTreatedAsBlurb(@TempDir Path dir) throws Exception {
        // 既有行为：normalizeWorkTitle 先剥「上册」尾巴得到「余生为期 -」，再剥残留连接符；
        // 本轮修复的文案门控不参与（尾段过短），不得改变该结果。
        var file=epub(dir,"余生为期.epub","余生为期 - 上册","简介。");
        assertEquals("余生为期",extractor.extract(file,"余生为期.epub").orElseThrow().workTitle());
    }

    @Test void mismatchedStemKeepsEmbeddedTitleForConservativeReview(@TempDir Path dir) throws Exception {
        var file=epub(dir,"别的书.epub",
                "余生为期 - 接档文：余情可待 重生 ，欢迎小可爱点进专栏收藏。","简介。");
        var identity = extractor.extract(file,"别的书.epub").orElseThrow();
        assertEquals("LOW", identity.confidence());
        assertTrue(identity.workTitle().startsWith("余生为期 - "));
    }
}
