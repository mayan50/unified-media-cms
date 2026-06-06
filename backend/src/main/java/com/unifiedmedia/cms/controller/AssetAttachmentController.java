package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.service.StorageRoutingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 附属媒介管理 API。
 */
@Slf4j
@RestController
@RequestMapping("/api/attachments")
@RequiredArgsConstructor
public class AssetAttachmentController {

    private final AssetAttachmentRepository attachmentRepository;
    private final AssetRepository assetRepository;
    private final StorageRoutingService routingService;
    private final StorageAdapterRegistry adapterRegistry;

    // ═══════════════════════════════════════
    //  查询
    // ═══════════════════════════════════════

    @GetMapping("/asset/{assetId}")
    public List<AssetAttachmentDTO> listByAsset(@PathVariable UUID assetId) {
        return attachmentRepository.findByAssetId(assetId).stream().map(this::toDTO).toList();
    }

    @GetMapping("/asset/{assetId}/role/{role}")
    public List<AssetAttachmentDTO> listByAssetAndRole(
            @PathVariable UUID assetId, @PathVariable String role) {
        return attachmentRepository.findByAssetIdAndAttachmentRole(assetId, role)
                .stream().map(this::toDTO).toList();
    }

    // ═══════════════════════════════════════
    //  上传 — 走 StorageRoutingService 路由
    // ═══════════════════════════════════════

    /**
     * 上传附件。
     * 自动通过 StorageRoutingService 决定存储节点和路径，无需前端指定。
     *
     * @param assetId 资产 ID
     * @param file    上传的文件
     * @param role    附件角色（COVER, BACKDROP, SUBTITLE 等）
     */
    @PostMapping("/upload")
    @Transactional
    public AssetAttachmentDTO upload(
            @RequestParam("assetId") UUID assetId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "role", defaultValue = "COVER") String role) {

        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件不能为空");
        }

        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "资产不存在: " + assetId));

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unknown";

        // 通过路由服务决定存储位置和路径
        String mediaCategory = asset.getMediaType() != null ? asset.getMediaType() : "BOOK";
        Map<String, Object> ctx = Map.of(
                "material", Map.of("role", role, "fileName", originalName,
                        "ext", getExtension(originalName)),
                "asset", Map.of("id", asset.getId().toString(),
                        "title", asset.getTitle() != null ? asset.getTitle() : "",
                        "mediaType", mediaCategory)
        );

        StorageRoutingService.RoutingResult routing = routingService.resolve(mediaCategory, role, ctx);
        StorageNode targetNode = routing.storageNode();
        String relativePath = routing.relativePath();

        // 通过 StorageAdapter 写文件
        StorageAdapter adapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        // 解析 basePath
        String basePath = resolveBasePath(targetNode);
        Path targetFile = Path.of(basePath, relativePath);

        // 确保目录存在
        try {
            Files.createDirectories(targetFile.getParent());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "创建目录失败: " + targetFile.getParent());
        }

        // 写文件
        try (InputStream is = file.getInputStream()) {
            Files.copy(is, targetFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "文件写入失败: " + e.getMessage());
        }

        // 是否为该 role 下的第一个附件——自动设为 primary
        boolean isFirst = attachmentRepository
                .findByAssetIdAndAttachmentRole(assetId, role).isEmpty();

        // 创建 DB 记录
        AssetAttachment attachment = AssetAttachment.builder()
                .asset(asset)
                .storageNode(targetNode)
                .attachmentRole(role)
                .fileName(originalName)
                .relativePath(relativePath)
                .mimeType(file.getContentType())
                .fileSize(file.getSize())
                .isPrimary(isFirst)
                .build();

        attachmentRepository.save(attachment);

        log.info("[Attachment] Uploaded: assetId={}, role={}, file={}, node={}, path={}",
                assetId, role, originalName, targetNode.getName(), relativePath);

        return toDTO(attachment);
    }

    // ═══════════════════════════════════════
    //  Set Primary / Delete
    // ═══════════════════════════════════════

    @PostMapping("/{id}/set-primary")
    @Transactional
    public AssetAttachmentDTO setPrimary(@PathVariable UUID id) {
        AssetAttachment attachment = attachmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attachment not found: " + id));

        attachmentRepository.clearPrimaryByAssetIdAndRole(
                attachment.getAsset().getId(), attachment.getAttachmentRole());

        attachment.setIsPrimary(true);
        attachmentRepository.save(attachment);
        return toDTO(attachment);
    }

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

    // ═══════════════════════════════════════
    //  辅助
    // ═══════════════════════════════════════

    private String getExtension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot + 1) : "";
    }

    private String resolveBasePath(StorageNode node) {
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) return node.getBasePath();
        Map<String, Object> config = node.getConfig();
        if (config != null && config.get("basePath") instanceof String bp) return bp;
        return "/";
    }
}
