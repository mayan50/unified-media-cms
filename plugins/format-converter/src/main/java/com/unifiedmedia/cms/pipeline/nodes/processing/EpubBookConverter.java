package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookConversionPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.document.epub.EpubDocumentCodec;
import com.unifiedmedia.cms.document.pdf.PdfBookPackage;
import org.pf4j.Extension;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Direct deterministic EPUB conversion. No task context, node ports or graph execution. */
@Extension
public final class EpubBookConverter implements BookConversionPlugin {
    private static final long FIXED_ZIP_TIME = zipEpochMillis();
    static final String DEFAULT_TITLE = "未命名作品";
    static final String DEFAULT_AUTHOR = "未知作者";
    private static long zipEpochMillis() {
        var c=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();c.set(1980,Calendar.JANUARY,1,0,0,0);return c.getTimeInMillis();
    }
    @Override public MediaFormat outputFormat() { return MediaFormat.EPUB; }
    @Override public boolean supportsInput(MediaFormat format){return format!=MediaFormat.PDF||CalibreTool.available();}
    @Override public VfsFile convert(Input input) throws IOException {
        input.cancellation().run();
        var document=input.document();var catalog=input.chapters();var metadata=input.metadata();
        if(!supportsInput(document.sourceFormat())||!supported(document))throw new IllegalStateException("当前正文没有可转换为 EPUB 的完整结构");
        if(catalog!=null&&!catalog.sourceDocumentHash().equals(document.contentHash()))
            throw new IllegalStateException("章节目录与当前文档不匹配（sourceDocumentHash 不一致）");
        var cover=readCover(input.cover());
        input.cancellation().run();
        String name=epubFileNameOf(document.logicalName());
        Path output=emptyWorkspace(input.workspace(),name);
        if(document.sourceFormat()==MediaFormat.PDF) {
            if(document.content().isBlank())throw new IOException("该PDF没有可重排的文字，请下载PDF保留原页");
            Path archive=emptyWorkspace(input.workspace(),"pdf-package-"+UUID.randomUUID()+".pdfbook");
            Path source=emptyWorkspace(input.workspace(),"pdf-source-"+UUID.randomUUID()+".pdf");
            Path converted=emptyWorkspace(input.workspace(),"pdf-converted-"+UUID.randomUUID()+".epub");
            Path stable=emptyWorkspace(input.workspace(),"pdf-stable-"+UUID.randomUUID()+".epub");
            try {
                document.packageReference().copyTo(archive);
                PdfBookPackage.copyPdf(archive,source);
                CalibreTool.convert(source,converted,List.of("--no-default-epub-cover"),input.cancellation());
                CalibreEpubSnapshot.write(converted,stable,document.contentHash(),true);
                if(EpubDocumentCodec.read(stable).text().isBlank())
                    throw new IOException("转换结果未包含可读文字，请下载PDF保留原页");
                EpubDocumentCodec.rewrite(stable,output,metadata,cover==null?null:
                    new EpubDocumentCodec.Cover(cover.bytes(),cover.mime(),cover.name().substring(cover.name().lastIndexOf('.')+1)));
            } finally {
                input.workspace().release(archive);input.workspace().release(source);
                input.workspace().release(converted);input.workspace().release(stable);
            }
        } else if(document.packageReference()!=null) {
            Path original=emptyWorkspace(input.workspace(),"epub-package-"+UUID.randomUUID()+".epub");
            try {
                document.packageReference().copyTo(original);
                input.cancellation().run();
                EpubDocumentCodec.rewrite(original,output,metadata,cover==null?null:
                    new EpubDocumentCodec.Cover(cover.bytes(),cover.mime(),cover.name().substring(cover.name().lastIndexOf('.')+1)));
            } finally { input.workspace().release(original); }
        } else {
            Files.write(output,createEpub(orDefault(metadata.title(),DEFAULT_TITLE),orDefault(metadata.author(),DEFAULT_AUTHOR),
                    metadata.summary(),orDefault(metadata.language(),"zh"),document.content(),catalog,metadata,cover));
        }
        input.cancellation().run();
        String hash=DigestUtil.computeContentHash(output);
        if(hash==null)throw new IOException("EPUB输出校验失败");
        return VfsFile.builder().remotePath(name).localPath(output.toAbsolutePath().toString()).fileName(name)
                .format(MediaFormat.EPUB).contentHash(hash).size(Files.size(output)).mimeType("application/epub+zip")
                .providerType(StorageProviderType.LOCAL.name()).build();
    }
    static Path emptyWorkspace(Workspace workspace,String name) throws IOException {
        Path path=Objects.requireNonNull(workspace.create(name));
        if(Files.isSymbolicLink(path)||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)!=0)
            throw new IllegalStateException("转换输出必须是空白的受管工作文件");
        return path;
    }
    private static boolean supported(BookDocument document) {
        return isTxt(document) || document.packageReference() != null;
    }

    private static String encodeName(String name) {
        try {return new java.net.URI(null,null,"/"+name,null).getRawPath().substring(1);}
        catch(java.net.URISyntaxException invalid){throw new IllegalArgumentException("输出文件名不合法");}
    }

    /** 缺失元数据的稳定默认值（不误导、不写回）。 */
    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    /** logicalName → 安全 .epub 文件名（剥扩展名 + .epub；logicalName 已禁路径语义）。 */
    static String epubFileNameOf(String logicalName) {
        String base = logicalName.replaceAll("\\.[^.]+$", "").trim();
        if (base.isBlank()) base = "output";
        return base + ".epub";
    }

    /** 内容哈希前缀（SHA-256 前 8 hex；稳定候选 ID 基座）。 */
    private static String contentHashPrefix(byte[] content) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(content);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) sb.append(String.format("%02x", digest[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    // ==================== EPUB 组装（确定性） ====================

    private record Cover(byte[] bytes,String name,String mime) {
        @Override public String toString() { return "EpubCover{resource=***}"; }
    }

    private static Cover readCover(VfsFile file) throws IOException {
        if(file==null) return null;
        String name=switch(file.getMimeType()==null?"":file.getMimeType()) {
            case "image/png" -> "cover.png";
            case "image/jpeg" -> "cover.jpg";
            case "image/gif" -> "cover.gif";
            default -> throw new IllegalStateException("EPUB封面格式暂不支持");
        };
        if(file.getLocalPath()==null) throw new IllegalStateException("EPUB封面尚未准备");
        byte[] bytes;
        try(var in=Files.newInputStream(java.nio.file.Path.of(file.getLocalPath()))) {
            bytes=in.readNBytes(25*1024*1024+1);
        } catch(IOException failure) { throw new IOException("EPUB封面当前不可读取"); }
        if(bytes.length==0 || bytes.length>25*1024*1024) throw new IllegalStateException("EPUB封面大小不合法");
        if(file.getContentHash()!=null && !file.getContentHash().equals(sha256Hex(bytes)))
            throw new IllegalStateException("EPUB封面内容校验失败");
        return new Cover(bytes,name,file.getMimeType());
    }

    private byte[] createEpub(String title, String author, String summary, String language,
                              String content, ChapterCatalog catalog, ResolvedMetadata metadata,Cover cover) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(baos);

        // mimetype
        ZipEntry mimetypeEntry = new ZipEntry("mimetype");
        mimetypeEntry.setMethod(ZipEntry.STORED);
        mimetypeEntry.setTime(FIXED_ZIP_TIME);
        byte[] mtBytes = "application/epub+zip".getBytes(StandardCharsets.UTF_8);
        mimetypeEntry.setSize(mtBytes.length); mimetypeEntry.setCompressedSize(mtBytes.length);
        CRC32 crc = new CRC32(); crc.update(mtBytes); mimetypeEntry.setCrc(crc.getValue());
        zos.putNextEntry(mimetypeEntry); zos.write(mtBytes); zos.closeEntry();

        // container.xml
        writeZip(zos, "META-INF/container.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>");

        // 章节切分（catalog.charOffset 边界；空/缺 catalog → 单一"正文"章节）
        List<ChapterPart> parts = splitChapters(content, catalog);

        StringBuilder manifest = new StringBuilder();
        StringBuilder spine = new StringBuilder();
        StringBuilder nav = new StringBuilder("<nav epub:type=\"toc\"><h1>目录</h1><ol>");

        if(cover!=null) {
            ZipEntry image=new ZipEntry("OEBPS/"+cover.name());image.setTime(FIXED_ZIP_TIME);
            zos.putNextEntry(image);zos.write(cover.bytes());zos.closeEntry();
            manifest.append("<item id=\"cover-image\" href=\"").append(cover.name())
                    .append("\" media-type=\"").append(cover.mime()).append("\" properties=\"cover-image\"/>");
            manifest.append("<item id=\"cover-page\" href=\"cover.xhtml\" media-type=\"application/xhtml+xml\"/>");
            spine.append("<itemref idref=\"cover-page\"/>");
            writeZip(zos,"OEBPS/cover.xhtml","<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>"+
                    esc(title)+"</title><style>body{margin:0;text-align:center}img{max-width:100%;max-height:95vh}</style></head><body><img src=\""+
                    cover.name()+"\" alt=\""+esc(title)+"\"/></body></html>");
        }

        for (int i = 0; i < parts.size(); i++) {
            String id = "chapter" + (i + 1);
            String file = id + ".xhtml";
            manifest.append(String.format("<item id=\"%s\" href=\"%s\" media-type=\"application/xhtml+xml\"/>", id, file));
            spine.append(String.format("<itemref idref=\"%s\"/>", id));
            nav.append(String.format("<li><a href=\"%s\">%s</a></li>", file, esc(parts.get(i).title)));

            String body = esc(parts.get(i).body).replace("\n", "<br/>\n");
            String chapterHtml = String.format(
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>%s</title></head><body><h2>%s</h2>%s</body></html>",
                    esc(parts.get(i).title), esc(parts.get(i).title), body);
            writeZip(zos, "OEBPS/" + file, chapterHtml);
        }
        nav.append("</ol></nav>");

        manifest.append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>");

        String descriptionMeta = (summary != null && !summary.isBlank())
                ? String.format("<dc:description>%s</dc:description>", esc(summary))
                : "";
        String publicationMeta = optionalMetadata(metadata,"publisher","publisher")
                + optionalMetadata(metadata,"publishedDate","date")
                + optionalMetadata(metadata,"isbn","identifier")
                + optionalMetadata(metadata,"translator","contributor");
        // 确定性书籍 ID：正文内容哈希（非随机 UUID）—— 同一输入重试逐字节一致
        String bookId = "urn:uid:" + sha256Hex(content);
        writeZip(zos, "OEBPS/content.opf",
                String.format("<?xml version=\"1.0\" encoding=\"UTF-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" unique-identifier=\"BookId\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"BookId\">%s</dc:identifier><dc:title>%s</dc:title><dc:creator>%s</dc:creator><dc:language>%s</dc:language>%s</metadata><manifest>%s</manifest><spine>%s</spine></package>",
                        bookId, esc(title), esc(author), esc(language), descriptionMeta + publicationMeta,
                        manifest.toString(), spine.toString()));

        writeZip(zos, "OEBPS/nav.xhtml",
                String.format("<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>TOC</title></head><body>%s</body></html>", nav.toString()));

        zos.finish(); zos.close();
        return baos.toByteArray();
    }

    private String optionalMetadata(ResolvedMetadata metadata,String field,String element) {
        var value=metadata.fields().get(field);
        if (value==null || !(value.value() instanceof String text) || text.isBlank()) return "";
        return "<dc:"+element+">"+esc(text)+"</dc:"+element+">";
    }

    private static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes);
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 章节切分：边界来自 {@code ChapterCatalog.charOffset}（正文真实偏移），
     * 标题行本身不进入章节正文。行分隔规则与 BookDocument 行统计一致
     * （CRLF/CR/LF/NEL/LS/PS）；不用 {@code split("\\R")}（其无法携带偏移语义）。
     * 空 catalog 或无 catalog → 单一"正文"章节。
     */
    static List<ChapterPart> splitChapters(String content, ChapterCatalog catalog) {
        List<ChapterPart> parts = new ArrayList<>();
        List<ChapterInfo> chapters = catalog == null ? List.of() : catalog.chapters();
        if (chapters.isEmpty()) {
            parts.add(new ChapterPart("正文", content));
            return parts;
        }

        for (int i = 0; i < chapters.size(); i++) {
            ChapterInfo ch = chapters.get(i);
            // ChapterInfo.title 是规范化展示标题，长度不一定等于原始标题行长度。
            // 必须从真实 charOffset 扫描到行尾，避免前导空格/重复空白残留进正文。
            int startOffset = endOfLine(content, ch.charOffset());
            int sepLen = lineSeparatorLength(content, startOffset);
            if (sepLen > 0) startOffset += sepLen;

            int endOffset = (i + 1 < chapters.size())
                    ? chapters.get(i + 1).charOffset() : content.length();
            String body = startOffset < endOffset
                    ? content.substring(startOffset, endOffset) : "";
            parts.add(new ChapterPart(ch.title(), body.trim()));
        }

        // 第一章之前的引导内容并入第一章
        int firstOffset = chapters.get(0).charOffset();
        if (firstOffset > 0) {
            String pre = content.substring(0, firstOffset).trim();
            if (!pre.isEmpty()) {
                parts.get(0).body = pre + "\n\n" + parts.get(0).body;
            }
        }

        // The registered catalog owns chapter boundaries, including heading-only entries.
        return parts;
    }

    /** pos 处的行分隔符长度（CRLF=2；CR/LF/NEL/LS/PS=1；非分隔符=0）。 */
    static int lineSeparatorLength(String content, int pos) {
        if (pos >= content.length()) return 0;
        char c = content.charAt(pos);
        if (c == '\r') return (pos + 1 < content.length() && content.charAt(pos + 1) == '\n') ? 2 : 1;
        if (c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029') return 1;
        return 0;
    }

    /** 从行首扫描到下一个受支持的行分隔符或正文末尾。 */
    private static int endOfLine(String content, int pos) {
        int cursor = Math.max(0, pos);
        while (cursor < content.length() && lineSeparatorLength(content, cursor) == 0) {
            cursor++;
        }
        return cursor;
    }

    private static boolean isTxt(BookDocument document) {
        return document != null && document.sourceFormat() == MediaFormat.TXT;
    }

    private void writeZip(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(FIXED_ZIP_TIME);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    static final class ChapterPart {
        final String title;
        String body;
        ChapterPart(String t, String b) { title = t; body = b; }
    }
}

