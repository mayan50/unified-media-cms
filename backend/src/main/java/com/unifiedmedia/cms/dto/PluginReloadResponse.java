package com.unifiedmedia.cms.dto;

import lombok.Data;

@Data
public class PluginReloadResponse {
    private String status;
    private int pluginCount;
    private int capabilityCount;
}
