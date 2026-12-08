package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TriggerCapabilities {
    private String providerType;
    private List<String> supportedWatchModes;
    private Integer defaultIntervalSeconds;
    private Integer minIntervalSeconds;
    private String recommendation;
    private Boolean webhookSupported;
    private String webhookDocUrl;
}
