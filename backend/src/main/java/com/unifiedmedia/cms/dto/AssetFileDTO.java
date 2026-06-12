package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.AssetFile;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;
import java.util.UUID;

/**
 * AssetFile DTO — 避免 AssetController 直接暴露 Entity。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetFileDTO {
    private UUID id;
    private UUID assetId;
    private UUID storageNodeId;
    private String remotePath;
    private String fileName;
    private Long fileSize;
    private String mimeType;
    private String mediaCategory;
    private String mediaFormat;
    private Map<String, Object> mediaDetails;

    public static AssetFileDTO fromEntity(AssetFile f) {
        return AssetFileDTO.builder()
                .id(f.getId())
                .assetId(f.getAssetId())
                .storageNodeId(f.getStorageNodeId())
                .remotePath(f.getRemotePath())
                .fileName(f.getFileName())
                .fileSize(f.getFileSize())
                .mimeType(f.getMimeType())
                .mediaCategory(f.getMediaCategory())
                .mediaFormat(f.getMediaFormat())
                .mediaDetails(f.getMediaDetails())
                .build();
    }
}
