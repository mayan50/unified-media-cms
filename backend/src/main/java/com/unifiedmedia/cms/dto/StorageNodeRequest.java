package com.unifiedmedia.cms.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

@Data
public class StorageNodeRequest {
    @NotBlank
    private String name;
    @NotBlank
    private String providerType; // LOCAL, MINIO, S3, WEBDAV
    private Map<String, Object> connectionConfig;
    private Boolean isReadonly;
    private Long autoSwitchThreshold; // 自动切换阈值（字节），默认 5GB
    private String basePath; // 存储根路径（一级字段，不再放 connectionConfig）
    /** MinIO/S3 自动创建桶（桶不存在时自动创建） */
    private Boolean autoCreateBucket;
}
