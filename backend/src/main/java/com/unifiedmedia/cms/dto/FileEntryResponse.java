package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.UUID;

@Data
public class FileEntryResponse {
    private String name;
    private boolean isDir;
    private String path;
}