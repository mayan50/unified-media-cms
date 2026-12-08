package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.ToString;

import java.util.Map;

@Data
public class StorageNodeRequest {
    @NotBlank
    private String name;
    @NotBlank
    private String providerType; // LOCAL, MINIO, S3, WEBDAV
    private Map<String, Object> connectionConfig;
    @ToString.Exclude
    private Map<String, SecretFieldUpdate> credentialUpdates;
    private Boolean isReadonly;
    @jakarta.validation.constraints.Min(value=0,message="阈值不能为负数")
    private Long autoSwitchThreshold; // 自动切换阈值（字节），默认 5GB
    /** MinIO/S3 自动创建桶（桶不存在时自动创建） */
    private Boolean autoCreateBucket;
    @ToString.Exclude
    private java.util.UUID loginTicket;
}
