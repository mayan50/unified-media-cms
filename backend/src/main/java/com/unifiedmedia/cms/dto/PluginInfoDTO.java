package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.List;

@Data
public class PluginInfoDTO {
    private String pluginId;
    private List<com.unifiedmedia.cms.plugin.BookPluginCatalog.Capability> capabilities;
    private boolean running;
    private String state;
    private String name;
    private String description;
    private String version;
    private String provider;
    private boolean webSearch;
}
