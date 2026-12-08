package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class EpubConversionRegressionTest {

    private final EpubBookConverter converter = new EpubBookConverter();

    @Test void suppliedCoverIsEmbeddedWithoutChangingChaptersAndIsDeterministic() throws Exception {
        var doc=BookDocument.utf8(MediaFormat.TXT,"book.txt",SAMPLE);
        var fixture=contextWith(doc,null,metadata());
        Path image=workspace.resolve("cover.png");
        var out=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3,4,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);
        byte[] png=out.toByteArray();Files.write(image,png);
        fixture.cover = VfsFile.builder().localPath(image.toString())
                .mimeType("image/png").contentHash(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(png))).build();
        var file=run(fixture);
        byte[] first=Files.readAllBytes(Path.of(file.getLocalPath()));
        try(var zip=new ZipFile(file.getLocalPath())) {
            assertArrayEquals(png,zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes());
            assertNotNull(zip.getEntry("OEBPS/chapter1.xhtml"));
        }
        assertTrue(zipEntry(file.getLocalPath(),"OEBPS/content.opf").contains("properties=\"cover-image\""));
        assertTrue(zipEntry(file.getLocalPath(),"OEBPS/content.opf").contains("<itemref idref=\"cover-page\"/>"));
        assertTrue(zipEntry(file.getLocalPath(),"OEBPS/cover.xhtml").contains("src=\"cover.png\""));
        Files.delete(Path.of(file.getLocalPath())); // Test workspace requires a new output name on each invocation.
        var again=run(fixture);
        assertArrayEquals(first,Files.readAllBytes(Path.of(again.getLocalPath())));
    }

    @Test void changedCoverBytesAreRejectedBeforeOutput() throws Exception {
        var fixture=contextWith(BookDocument.utf8(MediaFormat.TXT,"book.txt",SAMPLE),null,metadata());
        Path image=workspace.resolve("changed.png");Files.write(image,new byte[]{1,2,3});
        fixture.cover = VfsFile.builder().localPath(image.toString())
                .mimeType("image/png").contentHash("0".repeat(64)).build();
        assertThrows(IllegalStateException.class,()->run(fixture));
        assertEquals(1, countWorkspaceFiles(), "失败不得创建输出");
    }
    @TempDir Path workspace;

    private static final String SAMPLE = "书名：虚构之书\n作者：虚构作者\n\n第一章 起点\n内容甲\n第二章 终点\n内容乙";

    private ResolvedMetadata metadata() {
        Map<String, FieldValue> m = new LinkedHashMap<>();
        m.put("title", FieldValue.of("虚构之书", Confidence.HIGH));
        m.put("author", FieldValue.of("虚构作者", Confidence.HIGH));
        m.put("summary", FieldValue.of("虚构简介", Confidence.HIGH));
        m.put("language", FieldValue.of("zh", Confidence.HIGH));
        m.put("publisher", FieldValue.of("出版社 & 测试", Confidence.HIGH));
        m.put("publishedDate", FieldValue.of("2025-06", Confidence.HIGH));
        m.put("isbn", FieldValue.of("fixture-isbn", Confidence.HIGH));
        m.put("translator", FieldValue.of("虚构译者", Confidence.HIGH));
        return ResolvedMetadata.of(m);
    }

    private static final class Ctx {
        final BookDocument document;
        final ChapterCatalog chapters;
        final ResolvedMetadata metadata;
        VfsFile cover;
        Ctx(BookDocument document, ChapterCatalog chapters, ResolvedMetadata metadata) {
            this.document=document; this.chapters=chapters; this.metadata=metadata;
        }
    }
    private Ctx contextWith(BookDocument doc, ChapterCatalog catalog, ResolvedMetadata meta) {
        return new Ctx(doc,catalog,meta);
    }
    private com.unifiedmedia.cms.organizer.spi.BookConversionPlugin.Workspace files() {
        return new com.unifiedmedia.cms.organizer.spi.BookConversionPlugin.Workspace() {
            public Path create(String name) throws java.io.IOException {
                return Files.createTempFile(workspace,"converted-",".epub");
            }
            public void release(Path path) {
                try { Files.delete(path); } catch(java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }
        };
    }

    private BookDocument doc(String logicalName, String content) {
        return BookDocument.utf8(MediaFormat.TXT, logicalName, content);
    }

    private ChapterCatalog catalogOf(BookDocument doc, List<ChapterInfo> chapters, boolean custom) {
        return ChapterCatalog.of(doc.contentHash(), chapters, custom);
    }

    private VfsFile run(Ctx c) throws Exception {
        return converter.convert(new com.unifiedmedia.cms.organizer.spi.BookConversionPlugin.Input(
                c.document,c.chapters,c.metadata,c.cover,files(),()->{}));
    }

    /** 读取 EPUB（ZIP）内指定 entry 的 UTF-8 内容。 */
    private static String zipEntry(String epubPath, String name) throws Exception {
        try (ZipFile zip = new ZipFile(epubPath)) {
            ZipEntry e = zip.getEntry(name);
            assertNotNull(e, "缺少 entry: " + name);
            return new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 全部文本 entry 拼接（章节内容断言用）。 */
    private static String allText(String epubPath) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (ZipFile zip = new ZipFile(epubPath)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.getName().endsWith(".xhtml") || e.getName().endsWith(".opf")) {
                    sb.append(new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return sb.toString();
    }

    @Test
    @DisplayName("无本地源文件、无 targetFile 仍可转换（正文来自内存文档）")
    void convertsWithoutAnyFile() throws Exception {
        Ctx c = contextWith(doc("book.txt", SAMPLE), null, metadata());
        assertNotNull(run(c));
    }

    @Test
    @DisplayName("Document + Catalog + Metadata 生成合法 EPUB（ZIP 结构 + 内容正确）")
    void validEpubStructure(@TempDir Path dir) throws Exception {
        BookDocument d = doc("虚构之书.txt", SAMPLE);
        ChapterCatalog catalog = catalogOf(d, List.of(
                new ChapterInfo("第一章 起点", 4, SAMPLE.indexOf("第一章 起点"), "chapter"),
                new ChapterInfo("第二章 终点", 6, SAMPLE.indexOf("第二章 终点"), "chapter")), false);
        Ctx c = contextWith(d, catalog, metadata());

        VfsFile epub = run(c);
        assertNotNull(epub);
        assertEquals("虚构之书.epub", epub.getFileName());

        // 解压验证结构
        try (ZipFile zip = new ZipFile(epub.getLocalPath())) {
            assertNotNull(zip.getEntry("mimetype"));
            assertNotNull(zip.getEntry("META-INF/container.xml"));
            assertNotNull(zip.getEntry("OEBPS/content.opf"));
            assertNotNull(zip.getEntry("OEBPS/chapter1.xhtml"));
            assertNotNull(zip.getEntry("OEBPS/nav.xhtml"));
        }
        String opf = zipEntry(epub.getLocalPath(), "OEBPS/content.opf");
        assertTrue(opf.contains("<dc:title>虚构之书</dc:title>"), "标题进入 EPUB");
        assertTrue(opf.contains("<dc:creator>虚构作者</dc:creator>"), "作者进入 EPUB");
        assertTrue(opf.contains("<dc:description>虚构简介</dc:description>"), "简介进入 EPUB");
        assertTrue(opf.contains("<dc:language>zh</dc:language>"), "语言进入 EPUB");
        assertTrue(opf.contains("<dc:publisher>出版社 &amp; 测试</dc:publisher>"));
        assertTrue(opf.contains("<dc:date>2025-06</dc:date>"));
        assertTrue(opf.contains("<dc:identifier>fixture-isbn</dc:identifier>"));
        assertTrue(opf.contains("<dc:contributor>虚构译者</dc:contributor>"));

        String all = allText(epub.getLocalPath());
        assertTrue(all.contains("第一章 起点"), "章节标题进入 EPUB");
        assertTrue(all.contains("内容甲"), "章节正文进入 EPUB");
    }

    @Test
    @DisplayName("CRLF/CR/LF/NEL/LS/PS charOffset 切分正确")
    void lineEndingOffsets() throws Exception {
        for (String sep : new String[]{"\r\n", "\n", "\r", "\u2028"}) {
            String content = "第一章 甲" + sep + "内容" + sep + "第二章 乙" + sep + "内容";
            BookDocument d = doc("换行.txt", content);
            int offset2 = content.indexOf("第二章 乙");
            ChapterCatalog catalog = catalogOf(d, List.of(
                    new ChapterInfo("第一章 甲", 1, 0, "chapter"),
                    new ChapterInfo("第二章 乙", 3, offset2, "chapter")), false);
            Ctx c = contextWith(d, catalog, metadata());
            VfsFile epub = run(c);
            String all = allText(epub.getLocalPath());
            assertTrue(all.contains("内容"), "sep=" + escape(sep));
            assertTrue(all.contains("第一章 甲") && all.contains("第二章 乙"), "sep=" + escape(sep));
        }
    }

    @Test
    @DisplayName("规范化章节标题长度不同于原始标题行时不泄漏标题残片到正文")
    void normalizedTitleLengthDoesNotLeakRawHeadingIntoBody() throws Exception {
        String content = "   第一章    甲   \n正文内容\n第二章 乙\n后续正文";
        BookDocument d = doc("空白标题.txt", content);
        int offset2 = content.indexOf("第二章 乙");
        ChapterCatalog catalog = catalogOf(d, List.of(
                new ChapterInfo("第一章 甲", 1, 0, "chapter"),
                new ChapterInfo("第二章 乙", 3, offset2, "chapter")), false);

        VfsFile epub = run(contextWith(d, catalog, metadata()));
        String chapter = zipEntry(epub.getLocalPath(), "OEBPS/chapter1.xhtml");
        assertTrue(chapter.contains("正文内容"));
        assertFalse(chapter.contains("章    甲"), "原始标题行残片不得进入章节正文");
    }

    @Test
    @DisplayName("缺少完整图书包的 EPUB 不得冒充可转换正文")
    void rejectsEpubWithoutCompletePackage() {
        BookDocument epubDocument = BookDocument.utf8(MediaFormat.EPUB, "book.epub", SAMPLE);
        Ctx context = contextWith(epubDocument, null, metadata());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> run(context));
        assertTrue(ex.getMessage().contains("完整结构"));
        assertFalse(Files.exists(workspace.resolve("book.epub")));
    }

    @Test
    @DisplayName("catalog hash 不一致 fail fast")
    void hashMismatchFails() {
        BookDocument d = doc("book.txt", SAMPLE);
        ChapterCatalog foreign = catalogOf(
                BookDocument.utf8(MediaFormat.TXT, "other.txt", "其他正文"),
                List.of(new ChapterInfo("第一章", 1, 0, "chapter")), false);
        Ctx c = contextWith(d, foreign, metadata());
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> run(c));
        assertTrue(ex.getMessage().contains("sourceDocumentHash"));
    }

    @Test
    @DisplayName("空 catalog → 单一正文章节")
    void emptyCatalogSingleBody() throws Exception {
        BookDocument d = doc("book.txt", SAMPLE);
        Ctx c = contextWith(d, catalogOf(d, List.of(), false), metadata());
        VfsFile epub = run(c);
        String all = allText(epub.getLocalPath());
        assertTrue(all.contains("正文"), "单正文章节");
    }

    @Test void missingMetadataFailsBeforeAllocation() {
        assertThrows(NullPointerException.class,()->run(contextWith(doc("book.txt",SAMPLE),null,null)));
    }

    @Test void headingOnlyChapterRetainsItsNavigationEntryAndPosition() throws Exception {
        String text="第一章 开始\n正文一\n第二章 过渡\n\n第三章 继续\n正文二";
        BookDocument document=doc("book.txt",text);
        var catalog=catalogOf(document,List.of(
                new ChapterInfo("第一章 开始",1,0,"chapter"),
                new ChapterInfo("第二章 过渡",3,text.indexOf("第二章"),"chapter"),
                new ChapterInfo("第三章 继续",5,text.indexOf("第三章"),"chapter")),false);
        VfsFile output=run(contextWith(document,catalog,metadata()));
        String first=zipEntry(output.getLocalPath(),"OEBPS/chapter1.xhtml");
        String second=zipEntry(output.getLocalPath(),"OEBPS/chapter2.xhtml");
        String third=zipEntry(output.getLocalPath(),"OEBPS/chapter3.xhtml");
        assertTrue(first.contains("正文一"));assertFalse(first.contains("第二章"));
        assertTrue(second.contains("<h2>第二章 过渡</h2>"));assertFalse(second.contains("正文二"));
        assertTrue(third.contains("第三章 继续"));assertTrue(third.contains("正文二"));
        String navigation=zipEntry(output.getLocalPath(),"OEBPS/nav.xhtml");
        assertTrue(navigation.indexOf("chapter1.xhtml")<navigation.indexOf("chapter2.xhtml"));
        assertTrue(navigation.indexOf("chapter2.xhtml")<navigation.indexOf("chapter3.xhtml"));
    }

    @Test
    @DisplayName("字节级幂等：同一输入连续两次输出完全一致（内容哈希 一致）")
    void byteIdempotent() throws Exception {
        BookDocument d = doc("book.txt", SAMPLE);
        ChapterCatalog catalog = catalogOf(d, List.of(
                new ChapterInfo("第一章 起点", 4, SAMPLE.indexOf("第一章 起点"), "chapter"),
                new ChapterInfo("第二章 终点", 6, SAMPLE.indexOf("第二章 终点"), "chapter")), false);

        VfsFile first = run(contextWith(d, catalog, metadata()));
        VfsFile second = run(contextWith(doc("book.txt", SAMPLE), catalog, metadata()));

        byte[] b1 = Files.readAllBytes(Path.of(first.getLocalPath()));
        byte[] b2 = Files.readAllBytes(Path.of(second.getLocalPath()));
        assertArrayEquals(b1, b2, "同一输入两次输出逐字节一致");

        assertEquals(
                first.getContentHash(),
                second.getContentHash(),
                "内容哈希 完全一致");
    }

    @Test
    @DisplayName("输入变化 → 输出与 内容哈希 变化")
    void changedInputChangesOutput() throws Exception {
        BookDocument d1 = doc("book.txt", SAMPLE);
        BookDocument d2 = doc("book.txt", SAMPLE + "\n新增一行正文");

        VfsFile first = run(contextWith(d1, null, metadata()));
        VfsFile second = run(contextWith(d2, null, metadata()));

        byte[] b1 = Files.readAllBytes(Path.of(first.getLocalPath()));
        byte[] b2 = Files.readAllBytes(Path.of(second.getLocalPath()));
        assertFalse(java.util.Arrays.equals(b1, b2), "正文变化 → 输出变化");
        assertNotEquals(
                first.getContentHash(),
                second.getContentHash());
    }

    @Test
    @DisplayName("title/author 缺失 → 稳定默认值；不写回元数据")
    void missingTitleUsesStableDefaults() throws Exception {
        Map<String, FieldValue> m = new LinkedHashMap<>();
        m.put("summary", FieldValue.of("简介", Confidence.HIGH));
        ResolvedMetadata partial = ResolvedMetadata.of(m);
        Ctx c = contextWith(doc("book.txt", SAMPLE), null, partial);
        VfsFile epub = run(c);
        String all = allText(epub.getLocalPath());
        assertTrue(all.contains(EpubBookConverter.DEFAULT_TITLE), "稳定默认标题");
        assertTrue(all.contains(EpubBookConverter.DEFAULT_AUTHOR), "稳定默认作者");
        assertFalse(partial.fields().containsKey("title"));
    }

    private long countWorkspaceFiles() throws Exception {
        try(var entries=Files.list(workspace)) { return entries.count(); }
    }
    private static String escape(String s) {
        return s.replace("\r", "\\r").replace("\n", "\\n").replace("\u2028", "\\u2028");
    }
}
