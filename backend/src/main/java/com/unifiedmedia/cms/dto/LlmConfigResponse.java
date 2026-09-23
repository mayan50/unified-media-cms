package com.unifiedmedia.cms.dto;

import lombok.Data;

@Data
public class LlmConfigResponse {
    private String provider;
    private String baseUrl;
    private String apiKeyMasked;
    private String modelName;
}