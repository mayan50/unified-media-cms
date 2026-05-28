package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.UUID;

@Data
public class JobUpdateRequest {
    private String name;
    private String inputPathText;
    private String outputPathText;
    private UUID inputStorageNodeId;
    private UUID outputStorageNodeId;
}