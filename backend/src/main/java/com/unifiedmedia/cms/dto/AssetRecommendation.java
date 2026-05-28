package com.unifiedmedia.cms.dto;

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
    private String coverUrl;
    private String mediaType;
}