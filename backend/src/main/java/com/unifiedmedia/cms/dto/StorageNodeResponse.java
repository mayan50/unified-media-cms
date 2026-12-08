package com.unifiedmedia.cms.dto;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/** 对外 StorageNode DTO；connectionConfig 永远只含非敏感字段。 */
@Value
@Builder
public class StorageNodeResponse {
    UUID id;
    String name;
    String providerType;
    String providerLabel;
    String providerIcon;
    Boolean providerAvailable;
    Boolean localZeroCopy;
    Boolean cloudStorage;
    Map<String, Object> connectionConfig;
    Map<String, Boolean> credentialStates;
    Boolean isReadonly;
    Boolean isMaintaining;
    Boolean sourceFileOperationsSupported;
    Boolean sourceDirectoryOperationsSupported;
    Long autoSwitchThreshold;
    LocalDateTime createdAt;
}
