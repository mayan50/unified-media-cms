package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.UUID;

@Data
public class StoragePathSpec {
    private UUID storageNodeId;
    private String path;
}