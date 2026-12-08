package com.unifiedmedia.cms.library.sidecar;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 第一层：作品根伴生文件（{@code work.json}）。
 * 仅描述作品本身共享的权威资料，不混入物理文件哈希/大小、库名或系统内部运行状态。
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkSidecar(
        String schema,
        int version,
        String mediaType,
        String updatedAt,
        String title,
        String subtitle,
        String originalTitle,
        List<String> aliases,
        String summary,
        String originalSummary,
        String tagline,
        String releaseDate,
        List<String> publishers,
        List<String> countries,
        String language,
        String ageRating,
        BigDecimal rating,
        List<String> categories,
        List<String> tags,
        List<String> characters,
        List<SidecarModels.Credit> credits,
        SidecarModels.SeriesRef series,
        Map<String, String> externalIds,
        Map<String, String> sourceUrls,
        List<String> lockedFields,
        SidecarModels.ArtworkSet artwork,
        SidecarModels.BookDetails book,
        SidecarModels.VideoDetails video,
        SidecarModels.AudioDetails audio
) {
    public static final String SCHEMA = "umc-work";
    public static final int CURRENT_VERSION = 1;
}
