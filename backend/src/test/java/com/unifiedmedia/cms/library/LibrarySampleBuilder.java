package com.unifiedmedia.cms.library;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 自建合法样本：真实落盘的 ZIP/EPUB/PDF/TXT，字节互不相同（hash 身份真实）。
 * 内容为占位文本，不依赖任何付费来源或用户原件；全部落在调用方给定的临时目录。
 */
public final class LibrarySampleBuilder {

    private LibrarySampleBuilder() {}

    public record ComicLayout(Path sourceRoot, String workFolder, String zipGroup,
                              String pdfGroup, String epubGroup) {}

    /** 同一漫画三种收藏：50 章 ZIP、10 卷 PDF（一卷含水印、一章标称高清）、上下册 EPUB。 */
    public static ComicLayout createThreeWayComic(Path base) {
        try {
            Path root = Files.createDirectories(base.resolve("星海游侠"));
            Path zipDir = Files.createDirectories(root.resolve("50章ZIP"));
            Path pdfDir = Files.createDirectories(root.resolve("10卷PDF"));
            Path epubDir = Files.createDirectories(root.resolve("上下册EPUB"));

            for (int i = 1; i <= 50; i++) {
                String name = i == 3 ? "第03章 高清.zip" : "第%02d章.zip".formatted(i);
                writeZip(zipDir.resolve(name), "chapter-%02d.txt".formatted(i),
                        ("星海游侠 第%02d 章占位正文。".formatted(i)).getBytes(StandardCharsets.UTF_8));
            }
            for (int i = 1; i <= 10; i++) {
                String name = i == 7 ? "第7卷 水印.pdf" : "第%d卷.pdf".formatted(i);
                writeSimplePdf(pdfDir.resolve(name), "星海游侠 第%d卷 占位PDF内容".formatted(i));
            }
            writeMinimalEpub(epubDir.resolve("上册.epub"), "星海游侠 上册", "上册占位内容");
            writeMinimalEpub(epubDir.resolve("下册.epub"), "星海游侠 下册", "下册占位内容");
            return new ComicLayout(base, "星海游侠", "50章ZIP", "10卷PDF", "上下册EPUB");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 缺卷样本：9/10 卷且目录名标注不完整，期望组状态 PARTIAL。 */
    public static Path createIncompleteComic(Path base) {
        try {
            Path dir = Files.createDirectories(base.resolve("荒野遗章 不完整").resolve("卷PDF"));
            for (int i = 1; i <= 9; i++) {
                writeSimplePdf(dir.resolve("第%d卷.pdf".formatted(i)), "荒野遗章 第%d卷".formatted(i));
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 单文件小说（SINGLE）与系列小说三卷（VOLUMES）。 */
    public static void createNovels(Path base) {
        try {
            Path single = Files.createDirectories(base.resolve("孤城落日"));
            Files.writeString(single.resolve("孤城落日.txt"), "孤城落日 占位正文。\n");
            Path series = Files.createDirectories(base.resolve("长河彼岸系列"));
            Files.writeString(series.resolve("长河彼岸 第一卷.txt"), "长河彼岸 第一卷。\n");
            Files.writeString(series.resolve("长河彼岸 第二卷.txt"), "长河彼岸 第二卷。\n");
            Files.writeString(series.resolve("长河彼岸 第三卷.txt"), "长河彼岸 第三卷。\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 同名异内容：两个库各建一份，字节不同，验证库间隔离不串改。 */
    public static void createSameNameDifferentContent(Path baseA, Path baseB) {
        try {
            Path a = Files.createDirectories(baseA.resolve("同名异事"));
            Path b = Files.createDirectories(baseB.resolve("同名异事"));
            Files.writeString(a.resolve("正文.txt"), "版本 A 的独特正文：alpha。\n");
            Files.writeString(b.resolve("正文.txt"), "版本 B 的独特正文：beta-完全不同。\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void writeZip(Path target, String entryName, byte[] content) throws IOException {
        Files.createDirectories(target.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content);
            zos.closeEntry();
        }
    }

    /** 最小结构 PDF：真实 %PDF 头与 EOF，供下载/格式链路核对（不宣称渲染验收）。 */
    public static void writeSimplePdf(Path target, String uniqueText) {
        try {
            Files.createDirectories(target.getParent());
            String body = "%PDF-1.4\n1 0 obj<< /Type /Catalog >>endobj\n"
                    + "comment: " + uniqueText + "\n%%EOF\n";
            Files.writeString(target, body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 结构合法的最小 EPUB：mimetype 必须为首条目且 STORED。 */
    public static void writeMinimalEpub(Path target, String title, String bodyText) throws IOException {
        Files.createDirectories(target.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            ZipEntry mime = new ZipEntry("mimetype");
            mime.setMethod(ZipEntry.STORED);
            byte[] mimeBytes = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
            mime.setSize(mimeBytes.length);
            mime.setCompressedSize(mimeBytes.length);
            mime.setCrc(crc32(mimeBytes));
            zos.putNextEntry(mime);
            zos.write(mimeBytes);
            zos.closeEntry();

            putText(zos, "META-INF/container.xml",
                    "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                            + "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>"
                            + "</rootfiles></container>");
            putText(zos, "OEBPS/content.opf",
                    "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">"
                            + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>" + title
                            + "</dc:title><dc:language>zh</dc:language></metadata>"
                            + "<manifest><item id=\"ch1\" href=\"chapter1.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
                            + "<spine><itemref idref=\"ch1\"/></spine></package>");
            putText(zos, "OEBPS/chapter1.xhtml",
                    "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>"
                            + title + "</title></head><body><p>" + bodyText + "</p></body></html>");
        }
    }

    private static void putText(ZipOutputStream zos, String name, String text) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(text.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static long crc32(byte[] bytes) {
        return new java.util.zip.CRC32() {{ update(bytes); }}.getValue();
    }
}
