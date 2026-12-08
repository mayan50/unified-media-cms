package com.unifiedmedia.cms.library.sidecar;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * 第二层：可选中层分组伴生文件（{@code group.json}）。
 * 对应剧集的季（Season）、漫画/长篇小说的部（Arc）、多碟专辑的碟（Disc）或同作品下独立子目录版本。
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public record GroupSidecar(
        String schema,
        int version,
        String updatedAt,
        String kind,
        Integer index,
        String edition,
        String title,
        String summary,
        String releaseDate,
        Map<String, String> externalIds,
        SidecarModels.ArtworkSet artwork
) {
    public static final String SCHEMA = "umc-group";
    public static final int CURRENT_VERSION = 1;
}
