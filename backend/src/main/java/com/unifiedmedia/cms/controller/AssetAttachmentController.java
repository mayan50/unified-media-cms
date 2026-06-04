package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * 附属媒介管理 API。
 * 
 * 核心操作：
 * - 查询某 Asset 下所有 Attachment（按 role 分组）
 * - 设置 Primary（同 role 下只能有一个 primary）
 * - 删除 Attachment（软删除或物理删除）
 */
@Slf4j
@RestController
@RequestMapping("/api/attachments")
@RequiredArgsConstructor
public class AssetAttachmentController {

    private final AssetAttachmentRepository attachmentRepository;

    // ═══════════════════════════════════════
    //  查询
    // ═══════════════════════════════════════

    /**
     * 获取某 Asset 下所有 Attachment。
     */
    @GetMapping("/asset/{assetId}")
    public List<AssetAttachmentDTO> listByAsset(@PathVariable UUID assetId) {
        List<AssetAttachment> attachments = attachmentRepository.findByAssetId(assetId);
        return attachments.stream().map(this::toDTO).toList();
    }

    /**
     * 获取某 Asset 下指定角色的 Attachment。
     */
    @GetMapping("/asset/{assetId}/role/{role}")
    public List<AssetAttachmentDTO> listByAssetAndRole(
            @PathVariable UUID assetId,
            @PathVariable String role) {
        List<AssetAttachment> attachments = attachmentRepository.findByAssetIdAndAttachmentRole(assetId, role);
        return attachments.stream().map(this::toDTO).toList();
    }

    // ═══════════════════════════════════════
    //  写操作
    // ═══════════════════════════════════════

    /**
     * 设置某 Attachment 为 Primary。
     * 同一 Asset + 同一 Role 下只能有一个 Primary。
     */
    @PostMapping("/{id}/set-primary")
    @Transactional
    public AssetAttachmentDTO setPrimary(@PathVariable UUID id) {
        AssetAttachment attachment = attachmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attachment not found: " + id));

        // 清除同 role 下的旧 primary
        attachmentRepository.clearPrimaryByAssetIdAndRole(
                attachment.getAsset().getId(), attachment.getAttachmentRole());

        // 设置新 primary
        attachment.setIsPrimary(true);
        attachmentRepository.save(attachment);

        return toDTO(attachment);
    }

    /**
     * 删除 Attachment。
     * 仅删除 DB 记录，物理文件由 SysOps 迁移任务统一清理。
     */
    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@PathVariable UUID id) {
        if (!attachmentRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found: " + id);
        }
        attachmentRepository.deleteById(id);
        log.info("[Attachment] Deleted: {}", id);
    }

    // ═══════════════════════════════════════
    //  DTO 转换
    // ═══════════════════════════════════════

    private AssetAttachmentDTO toDTO(AssetAttachment entity) {
        String vfsUri = entity.getVfsUri();
        String proxyUrl = vfsUri != null
                ? "/api/vfs/proxy?uri=" + URLEncoder.encode(vfsUri, StandardCharsets.UTF_8)
                : null;

        return AssetAttachmentDTO.builder()
                .id(entity.getId())
                .assetId(entity.getAsset() != null ? entity.getAsset().getId() : null)
                .storageNodeId(entity.getStorageNode() != null ? entity.getStorageNode().getId() : null)
                .attachmentRole(entity.getAttachmentRole())
                .fileName(entity.getFileName())
                .relativePath(entity.getRelativePath())
                .isPrimary(entity.getIsPrimary())
                .mimeType(entity.getMimeType())
                .fileSize(entity.getFileSize())
                .sourceUrl(entity.getSourceUrl())
                .vfsUri(vfsUri)
                .proxyUrl(proxyUrl)
                .build();
    }
}
