package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.service.AssetAttachmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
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
    private final com.unifiedmedia.cms.content.ManualAttachmentPublication manualPublication;
    private final com.unifiedmedia.cms.content.AttachmentTextPreview textPreview;
    private final AssetAttachmentService attachmentService;
    private final MessageSource messageSource;
    private final com.unifiedmedia.cms.content.ManagedResourceCleanup resourceCleanup;
    private final com.unifiedmedia.cms.repository.AssetRepository assets;
    private final com.unifiedmedia.cms.content.BookVersionMetadataService versionMetadata;
    private final com.unifiedmedia.cms.content.BookVersionAttachmentService versionImages;

    // ═══════════════════════════════════════
    //  查询
    // ═══════════════════════════════════════

    @GetMapping("/{id}/preview")
    public com.unifiedmedia.cms.content.AttachmentTextPreview.Preview preview(@PathVariable UUID id) {
        return textPreview.read(id);
    }

    @GetMapping("/asset/{assetId}")
    @Transactional(readOnly=true)
    public List<AssetAttachmentDTO> listByAsset(@PathVariable UUID assetId,
            @RequestParam(required=false) UUID contentVersionId) {
        var owner=assets.findById(assetId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"作品不存在"));
        var version=contentVersionId==null?versionMetadata.selected(owner):versionImages.require(owner,contentVersionId);
        return versionImages.list(owner,version==null?null:version.getId()).stream().map(a->editionDTO(a,version)).toList();
    }

    @GetMapping("/asset/{assetId}/role/{role}")
    @Transactional(readOnly=true)
    public List<AssetAttachmentDTO> listByAssetAndRole(
            @PathVariable UUID assetId, @PathVariable String role) {
        return listByAsset(assetId,null).stream().filter(a->role.equals(a.getAttachmentRole())).toList();
    }

    // ═══════════════════════════════════════
    //  上传 — 统一受管资源发布
    // ═══════════════════════════════════════

    /**
     * 上传附件。
     * 保存到全局受管资源位置，复用校验发布与持久清理，不使用外部导出路由。
     *
     * @param assetId   资产 ID
     * @param file      上传的文件
     * @param role      附件角色（COVER, BACKDROP, SUBTITLE 等）
     * @param language  语种标记（可选，如 zh-CN, en-US），仅字幕/音轨类附件使用
     */
    @PostMapping("/upload")
    public AssetAttachmentDTO upload(
            @RequestParam("assetId") UUID assetId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "role", defaultValue = "COVER") String role,
            @RequestParam(value = "language", required = false) String language) {

        return toDTO(manualPublication.upload(assetId,file,role,language));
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

        var owner=assets.lockContentOwner(attachment.getAsset().getId()).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versionMetadata.selected(owner);
        if(version!=null || "BOOK".equals(owner.getMediaType()) && "COVER".equals(attachment.getAttachmentRole())) {
            versionImages.setPrimary(owner,version==null?null:version.getId(),attachment);
            return editionDTO(attachment,version);
        }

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

        // Keep deletion intent in the same transaction; no physical delete before commit.
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versionMetadata.selected(owner);
        if(version!=null || "BOOK".equals(owner.getMediaType()) && "COVER".equals(attachment.getAttachmentRole())) {
            versionImages.remove(owner,version==null?null:version.getId(),attachment);
            return;
        }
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

        log.info("[Attachment] Deleted record and queued managed resource cleanup: {}", id);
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

        var owner=assets.lockContentOwner(attachment.getAsset().getId()).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versionMetadata.selected(owner);
        if(version!=null) {
            if(body.containsKey("language")) attachment=versionImages.updateLanguage(owner,version.getId(),attachment,body.get("language"));
            return editionDTO(attachment,version);
        }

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

    private AssetAttachmentDTO editionDTO(AssetAttachment entity,com.unifiedmedia.cms.entity.AssetContentVersion version) {
        var dto=toDTO(entity);
        dto.setIsPrimary(versionImages.isPrimary(entity.getAsset(),version,entity));
        return dto;
    }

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



    /**
     * 在删除记录的事务中登记精确定位及内容身份；物理清理由统一服务延后执行。
     */
    private void deletePhysicalFile(AssetAttachment attachment) {
        resourceCleanup.queueAttachment(attachment);
    }
}
