package com.unifiedmedia.cms.library.sidecar;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 第三层：原子文件伴生文件（{@code <文件主名>.json}），与同名媒体文件一一绑定。
 * 通过正交的 {@code edition}（横向多版本）与 {@code group}/{@code part}（纵向分季/分卷/分集）
 * 描述当前文件的独立属性、校验信息与伴生附属文件（如 PDF 的 {@code OCR_TEXT}、影视的 {@code SUBTITLE}）。
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ItemSidecar(
        String schema,
        int version,
        String updatedAt,
        String edition,
        SidecarModels.Coordinate group,
        SidecarModels.Coordinate part,
        String title,
        String summary,
        String originalSummary,
        String releaseDate,
        BigDecimal rating,
        Map<String, String> externalIds,
        List<SidecarModels.Credit> credits,
        SidecarModels.ArtworkSet artwork,
        SidecarModels.FileRef file,
        List<SidecarModels.CompanionRef> companions
) {
    public static final String SCHEMA = "umc-item";
    public static final int CURRENT_VERSION = 1;
}
