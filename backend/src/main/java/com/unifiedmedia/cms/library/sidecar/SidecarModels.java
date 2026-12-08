package com.unifiedmedia.cms.library.sidecar;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 全媒体三层伴生元数据（work.json / group.json / <文件名>.json）共享的值对象集合。
 * <p>
 * 设计原则：
 * <ul>
 *   <li>零目录绑定：所有文件与封面路径一律相对当前伴生文件所在目录；</li>
 *   <li>零库与系统噪音：不包含库名、内部修订号、数据库 UUID 或诊断状态；</li>
 *   <li>统一时间格式：{@code updatedAt} 统一为 {@code yyyy-MM-dd HH:mm:ss}，{@code releaseDate} 为 {@code yyyy-MM-dd}/{@code yyyy-MM}/{@code yyyy}；</li>
 *   <li>有值才写：序列化使用 {@code NON_EMPTY}，不输出 null、空字符串或空集合。</li>
 * </ul>
 */
public final class SidecarModels {

    public static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private SidecarModels() {}

    public static String nowTimestamp() {
        return LocalDateTime.now().format(TIMESTAMP_FORMAT);
    }

    /** 创作者 / 演职员统一模型（覆盖图书作者/译者/插画、有声书演播、影视导演/演员、音乐歌手/作曲）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Credit(
            String name,
            String role,
            String character,
            Map<String, String> externalIds,
            String avatar,
            String profileUrl) {
        public Credit(String name, String role) {
            this(name, role, null, null, null, null);
        }
    }

    /** 跨作品逻辑系列（如《三体》1/3、《指环王》1/3；音乐专辑本身是 work，不塞进 series）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SeriesRef(String name, BigDecimal index, Integer total) {}

    /** 相对当前目录的图片文件引用（含可选 SHA-256 校验）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ArtworkRef(String file, String sha256) {}

    /** 视觉资源集合：图书主要使用 cover；影视/剧集可按需扩展 backdrop/banner/logo/thumb。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ArtworkSet(
            ArtworkRef cover,
            ArtworkRef backdrop,
            ArtworkRef banner,
            ArtworkRef logo,
            ArtworkRef thumb) {
        public static ArtworkSet ofCover(String file, String sha256) {
            return (file == null || file.isBlank()) ? null : new ArtworkSet(new ArtworkRef(file, sha256), null, null, null, null);
        }
    }

    /** 分组/分卷/分集坐标（如 SEASON 1、VOLUME 1、EPISODE 1、TRACK 1）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Coordinate(String kind, Integer index, String title) {}

    /** 同名主媒体文件的物理校验信息（文件名由伴生文件同名绑定，无需重复写路径）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileRef(String format, Long size, String sha256) {}

    /** 随主媒体文件伴生的附属文件（如 PDF 的 OCR_TEXT、影视的 SUBTITLE）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CompanionRef(String kind, String language, String file, String sha256) {
        public static CompanionRef ocrText(String file, String sha256) {
            return new CompanionRef("OCR_TEXT", null, file, sha256);
        }
    }

    /** 图书专属扩展块（仅 mediaType=BOOK 时出现）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BookDetails(
            Long wordCount,
            Integer chapterCount,
            Integer pages,
            String completionStatus) {
        public boolean isEmpty() {
            return wordCount == null && chapterCount == null && pages == null
                    && (completionStatus == null || completionStatus.isBlank());
        }
    }

    /** 影视专属扩展块预留（mediaType=MOVIE/TV）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VideoDetails(Integer runtimeMinutes, String resolution, String codec) {}

    /** 音频/音乐专属扩展块预留（mediaType=AUDIO/MUSIC）。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AudioDetails(Integer durationSeconds, Integer bitrate) {}

    /** 辅助：过滤空字符串并返回不可变列表（空时返回 null 以触发 NON_EMPTY 省略）。 */
    public static List<String> cleanList(List<String> raw) {
        if (raw == null || raw.isEmpty()) return null;
        var list = raw.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).distinct().toList();
        return list.isEmpty() ? null : list;
    }

    public static String cleanText(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
