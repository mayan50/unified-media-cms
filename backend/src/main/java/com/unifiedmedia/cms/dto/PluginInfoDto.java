package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.List;

@Data
public class PluginInfoDto {
    private String pluginId;
    private int nodeCount;
    private List<String> nodeNames;
    private boolean running;
    private String name;
    private String description;
    private String version;
}