package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.StorageRouting;
import lombok.Builder;
import lombok.Data;

import java.util.UUID;

/**
 * StorageRouting DTO — 避免 Hibernate 代理序列化问题。
 * 前端通过此 DTO 与后端交互。
 */
@Data
@Builder
public class StorageRoutingDTO {
    private UUID id;
    private UUID libraryId;
    private String mediaCategory;
    private String attachmentRole;
    private UUID primaryNodeId;
    private String primaryNodeName;
    private String pathTemplate;
    private String outputDirectory;
    private int priority;

    public static StorageRoutingDTO fromEntity(StorageRouting routing) {
        StorageNodeRef nodeRef = resolveNodeRef(routing);
        return StorageRoutingDTO.builder()
                .id(routing.getId()).libraryId(routing.getLibraryId())
                .mediaCategory(routing.getMediaCategory())
                .attachmentRole(routing.getAttachmentRole())
                .primaryNodeId(nodeRef.id)
                .primaryNodeName(nodeRef.name)
                .pathTemplate(routing.getPathTemplate())
                .outputDirectory(routing.getOutputDirectory())
                .priority(routing.getPriority())
                .build();
    }

    /**
     * 安全地从 StorageRouting 中提取节点信息。
     * primaryNode 是 LAZY 代理，在 Hibernate Session 内可安全访问 id（代理始终持有），
     * name 等字段需触发初始化（由 @EntityGraph 保证已加载）。
     */
    private static StorageNodeRef resolveNodeRef(StorageRouting routing) {
        if (routing.getPrimaryNode() == null) return new StorageNodeRef(null, null);
        try {
            return new StorageNodeRef(
                    routing.getPrimaryNode().getId(),
                    routing.getPrimaryNode().getName()
            );
        } catch (Exception e) {
            // Session 已关闭或代理无法初始化，返回仅含 id 的降级结果
            return new StorageNodeRef(routing.getPrimaryNode().getId(), null);
        }
    }

    private record StorageNodeRef(UUID id, String name) {}
}
