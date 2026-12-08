package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.UUID;

@Data
public class JobUpdateRequest {
    private String name;
    private String inputPathText;
    private UUID inputStorageNodeId;
}