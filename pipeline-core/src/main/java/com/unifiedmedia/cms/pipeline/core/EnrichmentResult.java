package com.unifiedmedia.cms.pipeline.core;

import java.util.Map;

/**
 * 元数据增强结果 — 任意节点通过 out_enrichment 端口产出的通用数据包。
 * <p>
 * 设计原则：
 * <ol>
 *   <li><b>通用</b>：不绑定任何具体节点。
 *       未来 AI 自动补全、GoogleBooks 刮削等节点都复用此类型。</li>
 *   <li><b>可追溯</b>：每个字段带 sourceUrl，知道数据从哪来。</li>
 *   <li><b>可过滤</b>：每个字段带 confidence，显式元数据合并器按阈值过滤（宁缺毋滥）。</li>
 *   <li><b>可扩展</b>：fields 的 key 覆盖 AssetDraft + 所有 MediaDetailDraft 字段，
 *       未来加 Music/Video 只需在 MetadataMergeStrategy 加 case。</li>
 * </ol>
 *
 * <p>fields 的 key 约定：
 * <table>
 *   <tr><th>来源</th><th>key</th></tr>
 *   <tr><td>AssetDraft 通用</td><td>title, summary, coverUrl, tagline, publishYear</td></tr>
 *   <tr><td>AssetDraft 影子</td><td>author, categories[], tags[], ratings[]</td></tr>
 *   <tr><td>BookDetailDraft</td><td>subtitle, publisher, publishedDate, language, pages, wordCount,
 *       chapterCount, seriesName, completionStatus, rating</td></tr>
 *   <tr><td>未来 MusicDetailDraft</td><td>album, duration, bitrate...</td></tr>
 *   <tr><td>未来 VideoDetailDraft</td><td>resolution, director, framerate...</td></tr>
 * </table>
 *
 * @see FieldValue
 * @see Confidence
 */
public record EnrichmentResult(
    /** 来源标识（如 "catalog_provider"、"ai_auto"、"google_books"），用于日志追溯 */
    String source,
    /** 所有提取到的字段，key 为字段名，value 为带置信度的字段值 */
    Map<String, FieldValue> fields,
    /** PLUGIN-03C 二：来源优先级（节点实例配置 sourcePriority；越大越优先；默认 0） */
    int sourcePriority
) {
    /** PLUGIN-03C 二.1：默认优先级委托构造（兼容既有大量测试/插件消费者；唯一权威字段为 sourcePriority）。 */
    public EnrichmentResult(String source, Map<String, FieldValue> fields) {
        this(source, fields, 0);
    }

    public EnrichmentResult {
        if (sourcePriority < -1000 || sourcePriority > 1000) {
            throw new IllegalArgumentException("sourcePriority 超出合法范围（-1000..1000）: " + sourcePriority);
        }
        fields = fields == null ? Map.of() : fields;
    }
}
