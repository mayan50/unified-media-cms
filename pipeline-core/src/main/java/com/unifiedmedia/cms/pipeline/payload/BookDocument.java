package com.unifiedmedia.cms.pipeline.payload;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 规范化书籍文档（PLUGIN-02B）— "格式专用 Reader → 规范化文档 → 格式无关分析器"
 * 链路的内核载荷（{@link com.unifiedmedia.cms.pipeline.core.DataTypeRef#BOOK_DOCUMENT}
 * 的运行时类型）。
 *
 * <p>纯 Java 内核对象：不依赖 Spring / JPA / PF4J 实现类 / Repository /
 * StorageAdapter / LLM Service。
 *
 * <p><b>派生统计唯一来源</b>：{@code contentHash}（SHA-256 小写 hex）、
 * {@code lineCount}、{@code nonWhitespaceCharCount} 均由 {@link #of(MediaFormat, String,
 * Charset, String)} 工厂从正文统一计算。record 的公开规范构造器同样会复算并校验，
 * 因此调用方无法构造派生值互相矛盾的实例。
 *
 * <p><b>内存生命周期</b>：{@link #content()} 返回的 String 是当前 Task 生命周期中的
 * 内存载荷。Java String 不可变，<b>无法可靠清零</b>（字符数组可能被 GC 前的多代复制）；
 * 本载荷不写入数据库全文字段、日志/Run 快照/DTO。显式成果保存节点可把正文保存为
 * 受管文件，记录版本归属与清理生命周期；后续加载节点重新构造本载荷。
 *
 * <p><b>脱敏</b>：{@code toString()} 只输出统计摘要，绝不输出正文、完整文件名
 * 或任何路径。
 */
public record BookDocument(
        /** 来源格式；TXT为标准文字，EPUB附带完整受管图书包引用。 */
        MediaFormat sourceFormat,
        /** 逻辑文件名（仅文件名，无路径）。 */
        String logicalName,
        /** 规范字符集名称（如 "UTF-8"）。 */
        String charsetName,
        /** 解码后的全文（内存载荷，见类 Javadoc）。 */
        String content,
        /** 内容身份SHA-256：纯文本绑定文字，结构化EPUB同时绑定完整包。 */
        String contentHash,
        /** 行数（与 content 一致，工厂计算）。 */
        int lineCount,
        /** 非空白字符数（与 content 一致，工厂计算）。 */
        int nonWhitespaceCharCount,
        @com.fasterxml.jackson.annotation.JsonIgnore BookPackageReference packageReference) {

    /** 逻辑文件名规则：允许 Unicode 书名，只禁止路径语义与控制字符。 */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");

    public BookDocument {
        Objects.requireNonNull(sourceFormat, "sourceFormat 不能为 null");
        if (logicalName == null || logicalName.isBlank()
                || logicalName.codePointCount(0, logicalName.length()) > 255
                || CONTROL_CHARS.matcher(logicalName).find()
                || ".".equals(logicalName) || "..".equals(logicalName)
                || !logicalName.equals(logicalName.strip()) || logicalName.contains("\\")
                || logicalName.contains("/")) {
            throw new IllegalArgumentException("logicalName 必须是 1–255 字符的纯文件名（禁止路径、首尾空白和控制字符）");
        }
        Objects.requireNonNull(charsetName, "charsetName 不能为 null");
        // charsetName 必须是 JVM 可识别的规范名称（拒绝伪造编码名）
        try {
            if (!charsetName.equals(Charset.forName(charsetName).name())) {
                throw new IllegalArgumentException("charsetName 不是规范字符集名称");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("charsetName 不是规范字符集名称");
        }
        if (content == null || (content.isBlank()&&packageReference==null)) {
            throw new IllegalArgumentException("content 不能为空或空白");
        }
        if (packageReference!=null&&!java.util.Set.of(MediaFormat.EPUB,MediaFormat.MOBI,MediaFormat.AZW3,MediaFormat.AZW,MediaFormat.PDF).contains(sourceFormat))
            throw new IllegalArgumentException("该来源格式没有已支持的结构化图书表示");
        if (contentHash == null || !contentHash.equals(documentHash(content,packageReference,sourceFormat))) {
            throw new IllegalArgumentException("contentHash 与正文不一致（派生值不可伪造）");
        }
        if (lineCount != countLines(content)) {
            throw new IllegalArgumentException("lineCount 与正文不一致（派生值不可伪造）");
        }
        if (nonWhitespaceCharCount != countNonWhitespace(content)) {
            throw new IllegalArgumentException("nonWhitespaceCharCount 与正文不一致（派生值不可伪造）");
        }
    }
    /** Retains the existing plain-text construction contract. */
    public BookDocument(MediaFormat format,String name,String charset,String content,String hash,int lines,int chars) {
        this(format,name,charset,content,hash,lines,chars,null);
    }
    public static BookDocument packaged(String name,String content,BookPackageReference reference) {
        return packaged(MediaFormat.EPUB,name,content,reference);
    }
    public static BookDocument packaged(MediaFormat sourceFormat,String name,String content,BookPackageReference reference) {
        Objects.requireNonNull(reference,"图书包引用不能为空");
        return new BookDocument(sourceFormat,name,StandardCharsets.UTF_8.name(),content,documentHash(content,reference,sourceFormat),countLines(content),countNonWhitespace(content),reference);
    }
    private static String documentHash(String content,BookPackageReference reference,MediaFormat format) {
        String textHash=sha256Hex(content);
        return reference==null?textHash:sha256Hex((format==MediaFormat.PDF?"pdf-package-v1\n":"epub-package-v1\n")+textHash+"\n"+reference.contentHash());
    }
    /**
     * 首选构造入口：只接收最小原始字段，派生统计由本工厂统一计算。
     *
     * @param sourceFormat 来源格式；完整EPUB使用packaged工厂，不可用文字替代图书包
     * @param logicalName  逻辑文件名（无路径）
     * @param charset      解码字符集
     * @param content      解码后的全文（非空非空白）
     */
    public static BookDocument of(MediaFormat sourceFormat, String logicalName,
                                  Charset charset, String content) {
        Objects.requireNonNull(charset, "charset 不能为 null");
        String text = Objects.requireNonNull(content, "content 不能为 null");
        return new BookDocument(
                sourceFormat,
                logicalName,
                charset.name(),
                text,
                sha256Hex(text),
                countLines(text),
                countNonWhitespace(text));
    }

    /** UTF-8 便捷工厂。 */
    public static BookDocument utf8(MediaFormat sourceFormat, String logicalName, String content) {
        return of(sourceFormat, logicalName, StandardCharsets.UTF_8, content);
    }

    /** SHA-256 小写十六进制（内容摘要的唯一计算来源）。 */
    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 行数：识别 CRLF、CR、LF、NEL、Unicode LS/PS；结尾分隔符产生一个空末行。 */
    private static int countLines(String text) {
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                lines++;
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            } else if (c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029') {
                lines++;
            }
        }
        return lines;
    }

    /** 非空白 Unicode 码点数（Unicode whitespace/space 判定）。 */
    private static int countNonWhitespace(String text) {
        int count = 0;
        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)
                    && codePoint != 0x85) count++;
            i += Character.charCount(codePoint);
        }
        return count;
    }

    /** 脱敏摘要：统计字段 + 来源格式，绝不含正文/文件名/路径。 */
    @Override
    public String toString() {
        return "BookDocument{format=" + sourceFormat
                + ", charset=" + charsetName
                + ", contentHash=" + contentHash.substring(0, 12)
                + ", lines=" + lineCount
                + ", nonWsChars=" + nonWhitespaceCharCount + "}";
    }
}
