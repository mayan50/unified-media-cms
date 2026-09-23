package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.service.AssetAttachmentService;
import com.unifiedmedia.cms.service.StorageRoutingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.Locale;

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
    private final AssetAttachmentService attachmentService;
    private final MessageSource messageSource;
    private final TransactionTemplate transactionTemplate;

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
     * @param assetId   资产 ID
     * @param file      上传的文件
     * @param role      附件角色（COVER, BACKDROP, SUBTITLE 等）
     * @param language  语种标记（可选，如 zh-CN, en-US），仅字幕/音轨类附件使用
     */
    @PostMapping("/upload")
    @Transactional
    public AssetAttachmentDTO upload(
            @RequestParam("assetId") UUID assetId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "role", defaultValue = "COVER") String role,
            @RequestParam(value = "language", required = false) String language) {

        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件不能为空");
        }

        // 校验 role 必须是 AssetRole 枚举值
        try {
            AssetRole.valueOf(role);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "无效的附件角色: '" + role + "'。有效值: " + java.util.Arrays.toString(AssetRole.values()));
        }

        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "资产不存在: " + assetId));

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unknown";

        // 生成标准化文件名：{role小写}-{6位随机hex}.{后缀}
        String ext = getExtension(originalName);
        String standardName = generateAttachmentFileName(role, ext);

        // 通过路由服务决定存储位置和路径
        String mediaCategory = asset.getMediaType() != null ? asset.getMediaType() : "BOOK";
        Map<String, Object> ctx = Map.of(
                "material", Map.of("role", role, "fileName", standardName,
                        "ext", ext != null ? ext : ""),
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

        // 创建 DB 记录（fileName 用标准化命名）
        // 第一个附件设为 primary，后续附件设为 false
        // 并发竞态由 afterCommit 的 syncCoverUrl 修复
        AssetAttachment attachment = AssetAttachment.builder()
                .asset(asset)
                .storageNode(targetNode)
                .attachmentRole(role)
                .fileName(standardName)
                .relativePath(relativePath)
                .mimeType(file.getContentType())
                .fileSize(file.getSize())
                .isPrimary(isFirst)
                .language(language)
                .build();

        attachmentRepository.save(attachment);

        // 事务提交后同步封面等角色字段，确保能看到所有并发事务的结果
        UUID attachmentAssetId = assetId;
        String attachmentRole = role;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    attachmentService.syncRoleField(attachmentAssetId, attachmentRole);
                } catch (Exception e) {
                    log.error("[Attachment] Post-commit sync failed for assetId={}, role={}: {}",
                            attachmentAssetId, attachmentRole, e.getMessage());
                }
            }
        });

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

        // 事务提交后同步，确保能看到当前事务的结果
        UUID assetId = attachment.getAsset().getId();
        String role = attachment.getAttachmentRole();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    attachmentService.syncRoleField(assetId, role);
                } catch (Exception e) {
                    log.error("[Attachment] Post-commit sync failed after set-primary: {}", e.getMessage());
                }
            }
        });

        return toDTO(attachment);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@PathVariable UUID id) {
        AssetAttachment attachment = attachmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found: " + id));

        UUID assetId = attachment.getAsset().getId();
        String role = attachment.getAttachmentRole();

        // 删除物理文件
        deletePhysicalFile(attachment);

        attachmentRepository.deleteById(id);

        // 事务提交后同步，确保能看到当前事务的结果（删除后的附件列表）
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    attachmentService.syncRoleField(assetId, role);
                } catch (Exception e) {
                    log.error("[Attachment] Post-commit sync failed after delete: {}", e.getMessage());
                }
            }
        });

        log.info("[Attachment] Deleted: {} (physical file removed)", id);
    }

    // ═══════════════════════════════════════
    //  更新附件属性
    // ═══════════════════════════════════════

    /**
     * 更新附件属性（目前仅支持 language 字段）。
     *
     * @param id   附件 ID
     * @param body 更新内容，如 {"language": "zh-CN"}
     */
    @PutMapping("/{id}")
    @Transactional
    public AssetAttachmentDTO update(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        AssetAttachment attachment = attachmentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Attachment not found: " + id));

        if (body.containsKey("language")) {
            attachment.setLanguage(body.get("language"));
        }

        attachmentRepository.save(attachment);

        log.info("[Attachment] Updated: id={}, fields={}", id, body.keySet());
        return toDTO(attachment);
    }

    // ═══════════════════════════════════════
    //  角色元数据
    // ═══════════════════════════════════════

    /**
     * 获取所有附件角色定义。
     * 前端通过此接口获取角色的显示标签、所属 Tab、图标等，避免前端硬编码。
     *
     * @return 角色定义列表
     * @deprecated 已迁移到 Dictionary API（GET /api/system/dictionaries 的 AssetRole），
     *             通过 ext.tab / ext.icon / ext.isMainFile 获取相同信息。
     *             保留此接口以兼容现有前端消费者，后续 Phase 2 迁移后删除。
     */
    @Deprecated
    @GetMapping("/roles")
    public List<Map<String, String>> listRoles(
            @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage) {
        Locale locale = resolveLocale(acceptLanguage);
        return java.util.Arrays.stream(AssetRole.values())
                .filter(role -> !role.isMainFile())  // 只返回附件角色，排除主体文件角色
                .map(role -> {
                    String key = "enum.AssetRole." + role.name();
                    String label;
                    try { label = messageSource.getMessage(key, null, locale); }
                    catch (Exception e) { label = role.getLabel(); }
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put("role", role.name());
                    m.put("label", label);
                    m.put("tab", getTabForRole(role));
                    m.put("icon", getIconForRole(role));
                    return m;
                })
                .toList();
    }

    private Locale resolveLocale(String acceptLanguage) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) return Locale.SIMPLIFIED_CHINESE;
        try {
            String[] parts = acceptLanguage.split(",");
            double bestQ = -1;
            String bestLang = null;
            for (String part : parts) {
                String[] segs = part.trim().split(";");
                String lang = segs[0].trim();
                double q = 1.0;
                for (int i = 1; i < segs.length; i++) {
                    if (segs[i].trim().startsWith("q=")) {
                        q = Double.parseDouble(segs[i].trim().substring(2));
                    }
                }
                if (q > bestQ) { bestQ = q; bestLang = lang; }
            }
            return bestLang != null ? Locale.forLanguageTag(bestLang) : Locale.SIMPLIFIED_CHINESE;
        } catch (Exception e) { return Locale.SIMPLIFIED_CHINESE; }
    }

    @Deprecated
    private String getTabForRole(AssetRole role) {
        // 直接使用枚举的 tab 属性（已内置），避免 switch 漏掉新增枚举值
        return role.getTab() != null ? role.getTab() : "other";
    }

    @Deprecated
    private String getIconForRole(AssetRole role) {
        // 直接使用枚举的 icon 属性（已内置），避免 switch 漏掉新增枚举值
        return role.getIcon() != null ? role.getIcon() : "mdi-file";
    }

    // ═══════════════════════════════════════
    //  DTO 转换
    // ═══════════════════════════════════════

    private AssetAttachmentDTO toDTO(AssetAttachment entity) {
        String vfsUri = entity.getVfsUri();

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
                .language(entity.getLanguage())
                .vfsUri(vfsUri)
                .proxyUrl(vfsUri)  // VfsUriSerializer 会自动转为代理 URL
                .createdAt(entity.getCreatedAt())
                .build();
    }

    // ═══════════════════════════════════════
    //  辅助
    // ═══════════════════════════════════════

    private String getExtension(String fileName) {
        if (fileName == null) return null;
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot + 1) : null;
    }

    /**
     * 生成图片附件标准化文件名：{role小写}-{6位随机hex}.{ext}
     * 例如：cover-a3f7b2.png、backdrop-9e1d4f.jpg
     */
    private String generateAttachmentFileName(String role, String ext) {
        String roleLower = role != null ? role.toLowerCase(Locale.ROOT) : "file";
        String hex = Integer.toHexString(ThreadLocalRandom.current().nextInt() & 0xFFFFFF).toLowerCase(Locale.ROOT);
        while (hex.length() < 6) hex = "0" + hex;
        String base = roleLower + "-" + hex;
        if (ext != null && !ext.isBlank()) {
            return base + "." + ext.toLowerCase(Locale.ROOT);
        }
        return base;
    }

    private String resolveBasePath(StorageNode node) {
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) return node.getBasePath();
        return "/";
    }

    /**
     * 删除附件的物理文件。
     * 根据 storageNode + relativePath 拼接绝对路径，尝试删除。
     * 删除失败仅记录警告，不阻止数据库记录的删除。
     */
    private void deletePhysicalFile(AssetAttachment attachment) {
        try {
            StorageNode node = attachment.getStorageNode();
            if (node == null || attachment.getRelativePath() == null) return;
            String basePath = resolveBasePath(node);
            java.nio.file.Path physicalFile = java.nio.file.Path.of(basePath, attachment.getRelativePath());
            if (java.nio.file.Files.exists(physicalFile)) {
                java.nio.file.Files.delete(physicalFile);
                log.info("[Attachment] Deleted physical file: {}", physicalFile);
            }
        } catch (Exception e) {
            log.warn("[Attachment] Failed to delete physical file for attachment {}: {}", attachment.getId(), e.getMessage());
        }
    }
}
