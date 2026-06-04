package com.unifiedmedia.cms.dto;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

/**
 * 附属媒介 DTO — 避免直接序列化 JPA Entity（懒加载、循环引用等问题）。
 */
@Data
@Builder
public class AssetAttachmentDTO {

    private UUID id;
    private UUID assetId;
    private UUID storageNodeId;
    private String attachmentRole;
    private String fileName;
    private String relativePath;
    private Boolean isPrimary;
    private String mimeType;
    private Long fileSize;
    private String sourceUrl;

    /** VFS URI（运行时生成，不持久化） */
    private String vfsUri;

    /** 代理访问 URL（前端直接使用） */
    private String proxyUrl;
}
