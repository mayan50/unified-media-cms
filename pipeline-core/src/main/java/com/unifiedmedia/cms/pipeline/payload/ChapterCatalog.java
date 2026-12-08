package com.unifiedmedia.cms.pipeline.payload;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 类型化章节目录（PLUGIN-02C）— {@link com.unifiedmedia.cms.pipeline.core.DataTypeRef#CHAPTER_CATALOG}
 * （{@code core:chapter-catalog@1}）的运行时载荷。
 *
 * <p>由章节解析节点从规范化 {@link BookDocument} 一次性计算产出：
 * {@code sourceDocumentHash} 绑定来源文档（消费方必须校验与当前文档 hash 一致，
 * 防止把其他文档的章节目录用于当前正文）；{@code chapters} 顺序即章节顺序；
 * {@code customPatternUsed} 标记自定义正则是否参与识别。
 *
 * <p>纯 Java 内核对象：不依赖 Spring / JPA / PF4J / Repository。
 * <b>脱敏</b>：{@code toString()} 只输出 hash 前缀、章节数与 customPatternUsed，
 * 绝不输出章节标题或正文。
 *
 * <p><b>空章节列表合法</b>：表示解析成功但没有识别到任何章节（不等于失败）。
 *
 * <p>防御性复制：构造时对 chapters 做 {@code List.copyOf}，拒绝 null 元素。
 */
public record ChapterCatalog(
        /** 来源文档正文 SHA-256 小写十六进制（与 BookDocument.contentHash 同源同值）。 */
        String sourceDocumentHash,
        /** 章节列表（顺序 = 章节顺序；可为空列表，不可为 null 或含 null 元素）。 */
        List<ChapterInfo> chapters,
        /** 识别时是否使用了自定义正则。 */
        boolean customPatternUsed) {

    /** SHA-256 小写 hex：恰好 64 个 [0-9a-f]。 */
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public ChapterCatalog {
        Objects.requireNonNull(sourceDocumentHash, "sourceDocumentHash 不能为 null");
        if (!SHA256_HEX.matcher(sourceDocumentHash).matches()) {
            throw new IllegalArgumentException("sourceDocumentHash 必须是 64 位小写十六进制 SHA-256");
        }
        Objects.requireNonNull(chapters, "chapters 不能为 null（无章节请传空列表）");
        chapters = List.copyOf(chapters);
        for (int i = 0; i < chapters.size(); i++) {
            ChapterInfo ch = chapters.get(i);
            Objects.requireNonNull(ch, "chapters 不允许 null 元素（第 " + i + " 项）");
            if (ch.title() == null || ch.title().isBlank()) {
                throw new IllegalArgumentException("章节 title 必须非空白（第 " + i + " 项）");
            }
            if (ch.lineNumber() <= 0) {
                throw new IllegalArgumentException("章节 lineNumber 必须大于 0（第 " + i + " 项）");
            }
            if (ch.charOffset() < 0) {
                throw new IllegalArgumentException("章节 charOffset 必须大于等于 0（第 " + i + " 项）");
            }
            if (i > 0) {
                ChapterInfo prev = chapters.get(i - 1);
                if (ch.lineNumber() <= prev.lineNumber() || ch.charOffset() <= prev.charOffset()) {
                    throw new IllegalArgumentException(
                            "章节顺序必须严格递增（lineNumber 与 charOffset 均不允许重复或倒序，第 " + i + " 项）");
                }
            }
        }
    }

    /** 便捷工厂：绑定来源文档 hash 与章节列表。 */
    public static ChapterCatalog of(String sourceDocumentHash, List<ChapterInfo> chapters,
                                    boolean customPatternUsed) {
        return new ChapterCatalog(sourceDocumentHash, chapters, customPatternUsed);
    }

    /** 脱敏摘要：hash 前缀 + 章节数 + customPatternUsed，绝不含章节标题或正文。 */
    @Override
    public String toString() {
        return "ChapterCatalog{sourceHash=" + sourceDocumentHash.substring(0, 12)
                + ", chapters=" + chapters.size()
                + ", customPatternUsed=" + customPatternUsed + "}";
    }
}
