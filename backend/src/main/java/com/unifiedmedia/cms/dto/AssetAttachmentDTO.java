package com.unifiedmedia.cms.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.unifiedmedia.cms.config.VfsUriSerializer;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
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

    /** 附件语种标记（如 zh-CN, en-US），仅字幕/音轨类附件使用 */
    private String language;

    /** VFS URI（运行时生成，不持久化），保留原始协议格式（如 local://nodeId/path），不自动转换 */
    private String vfsUri;

    /** 代理访问 URL（前端直接使用），序列化时自动将 VFS URI 转为 HTTP 代理 URL */
    @JsonSerialize(using = VfsUriSerializer.class)
    private String proxyUrl;

    private LocalDateTime createdAt;
}
