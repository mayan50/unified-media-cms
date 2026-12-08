package com.unifiedmedia.cms.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AssetRecommendation {
    private UUID id;
    private String title;

    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverUrl;

    private String mediaType;
    private String authors;
    @JsonSerialize(using = VfsUriSerializer.class)
    private String coverProxyUrl;
    private java.util.List<Reason> reasons;

    public record Reason(String kind, String value) {}
}
