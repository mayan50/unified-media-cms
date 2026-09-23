package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.AssetAttachmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * 附件数据库写库策略 — 写入 asset_attachments 表。
 * <p>
 * 拦截条件：{@link TargetEntityType#ASSET_ATTACHMENT}
 * <p>
 * 去重逻辑：同资产 + 同角色 + 同文件名 → 更新，否则新增。
 * 写入后自动同步封面等角色对应的 Asset 字段（通过 AssetAttachmentService）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetAttachmentDbHandler implements VfsDbHandler {

    private final AssetAttachmentRepository attachmentRepository;
    private final AssetRepository assetRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final AssetAttachmentService attachmentService;

    @Override
    public boolean supports(TargetEntityType targetEntity) {
        return targetEntity == TargetEntityType.ASSET_ATTACHMENT;
    }

    @Override
    public void saveRecord(VfsSaveCommand cmd, VfsFile savedPhysicalFile, TaskContext context) {
        Asset asset = assetRepository.findById(context.getAssetId())
                .orElseThrow(() -> new IllegalStateException("Asset 不存在: " + context.getAssetId()));
        StorageNode storageNode = storageNodeRepository.findById(savedPhysicalFile.getStorageNodeId())
                .orElseThrow(() -> new IllegalStateException("StorageNode 不存在: " + savedPhysicalFile.getStorageNodeId()));

        String mimeType = savedPhysicalFile.getMimeType() != null
                ? savedPhysicalFile.getMimeType() : "application/octet-stream";
        String fileName = cmd.originalFileName() != null ? cmd.originalFileName() : savedPhysicalFile.getFileName();
        String role = cmd.targetRole().name();

        // 去重：同资产同角色同文件名 → 更新，否则新增
        AssetAttachment entity = findExisting(asset.getId(), role, fileName)
                .map(existing -> updateExisting(existing, storageNode, savedPhysicalFile, fileName, mimeType, cmd))
                .orElseGet(() -> createNew(asset, storageNode, savedPhysicalFile, fileName, mimeType, role, cmd));

        attachmentRepository.save(entity);

        // 同步封面等角色对应的 Asset 字段
        attachmentService.syncRoleField(context.getAssetId(), role);

        log.info("[AssetAttachmentDbHandler] Saved AssetAttachment: assetId={}, role={}, path={}",
                context.getAssetId(), role, entity.getRelativePath());
    }

    private Optional<AssetAttachment> findExisting(UUID assetId, String role, String fileName) {
        return attachmentRepository.findByAssetIdAndAttachmentRole(assetId, role)
                .stream()
                .filter(a -> fileName != null && fileName.equals(a.getFileName()))
                .findFirst();
    }

    private AssetAttachment updateExisting(AssetAttachment existing, StorageNode storageNode,
                                            VfsFile savedPhysicalFile, String fileName,
                                            String mimeType, VfsSaveCommand cmd) {
        existing.setStorageNode(storageNode);
        existing.setFileName(fileName);
        existing.setRelativePath(savedPhysicalFile.getRemotePath());
        existing.setMimeType(mimeType);
        existing.setFileSize(savedPhysicalFile.getSize());
        existing.setSourceUrl(isHttpSource(cmd.source()) ? cmd.source() : null);
        log.debug("[AssetAttachmentDbHandler] Updating existing Attachment id={}", existing.getId());
        return existing;
    }

    private AssetAttachment createNew(Asset asset, StorageNode storageNode,
                                       VfsFile savedPhysicalFile, String fileName,
                                       String mimeType, String role, VfsSaveCommand cmd) {
        // 如果该角色下还没有任何附件，自动设为 primary
        boolean isFirst = attachmentRepository
                .findByAssetIdAndAttachmentRole(asset.getId(), role).isEmpty();
        return AssetAttachment.builder()
                .asset(asset)
                .storageNode(storageNode)
                .attachmentRole(role)
                .fileName(fileName)
                .relativePath(savedPhysicalFile.getRemotePath())
                .isPrimary(isFirst)
                .mimeType(mimeType)
                .fileSize(savedPhysicalFile.getSize())
                .sourceUrl(isHttpSource(cmd.source()) ? cmd.source() : null)
                .build();
    }

    private boolean isHttpSource(String source) {
        return source != null
                && (source.toLowerCase().startsWith("http://") || source.toLowerCase().startsWith("https://"));
    }
}
