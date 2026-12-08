package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.AssetAttachmentService;
import com.unifiedmedia.cms.content.ManagedResourceCleanup;
import org.springframework.transaction.annotation.Transactional;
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
 * D-1.4 碰撞策略：根据 {@link AssetRole#collisionPolicy} 区分处理：
 * <ul>
 *   <li>OVERWRITE — 同角色同文件名 → 更新；同角色不同文件名 → 新增并标记为主</li>
 *   <li>DEMOTE — 同角色直接共存（新增），新记录 isPrimary=true，旧记录 isPrimary=false</li>
 * </ul>
 * 写入后自动同步封面等角色对应的 Asset 字段（通过 AssetAttachmentService）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetAttachmentDbHandler implements PublicationRecordWriter {

    private final AssetAttachmentRepository attachmentRepository;
    private final AssetRepository assetRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final AssetAttachmentService attachmentService;
    private final ManagedResourceCleanup resourceCleanup;
    private final com.unifiedmedia.cms.content.BookVersionAttachmentService versionImages;
    private final com.unifiedmedia.cms.content.AttachmentRecoverySources recoverySources;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Override public boolean supportsCoverReuse(){return true;}

    @Override
    @Transactional
    public void savePublication(VfsSaveCommand cmd, VfsFile savedPhysicalFile, PublicationOwner context) {
        // Serialize record replacement with work deletion and other publications.
        Asset asset = assetRepository.lockContentOwner(context.assetId())
                .orElseThrow(() -> new IllegalStateException("作品不存在，无法保存附件"));
        StorageNode storageNode = storageNodeRepository.findById(savedPhysicalFile.getStorageNodeId())
                .orElseThrow(() -> new IllegalStateException("StorageNode 不存在: " + savedPhysicalFile.getStorageNodeId()));

        String mimeType = savedPhysicalFile.getMimeType() != null
                ? savedPhysicalFile.getMimeType() : "application/octet-stream";
        String fileName = cmd.originalFileName() != null ? cmd.originalFileName() : savedPhysicalFile.getFileName();
        String role = cmd.targetRole().name();
        CollisionPolicy policy = cmd.targetRole().getCollisionPolicy();

        if("COVER".equals(role)&&context.generatedCover()==null) {
            var existing=attachmentRepository.findByAssetIdAndAttachmentRole(asset.getId(),role).stream()
                    .filter(a->!Boolean.TRUE.equals(a.getGeneratedCover())&&storageNode.getId().equals(a.getStorageNode().getId())
                            &&savedPhysicalFile.getRemotePath().equals(a.getRelativePath())
                            &&java.util.Objects.equals(savedPhysicalFile.getContentHash(),a.getContentHash())).findFirst();
            if(existing.isPresent()) {
                var image=existing.get();
                if(context.versionId()!=null) {
                    boolean manual=context.isManualAttachmentPath(cmd.targetRelativePath());
                    versionImages.link(asset,context.versionId(),image,!manual);
                    if(manual)versionImages.setPrimary(asset,context.versionId(),image);
                } else {
                    demoteExisting(asset.getId(),role);image.setIsPrimary(true);attachmentRepository.saveAndFlush(image);
                    attachmentService.syncRoleFieldInTransaction(asset.getId(),role);
                }
                verified(image,cmd,context);return;
            }
        }

        var workProof=context.generatedCover();
        if(workProof!=null && workProof.workId()!=null) {
            if(!asset.getId().equals(workProof.workId())||!"COVER".equals(role)||cmd.scheme()!=SourceScheme.SANDBOX
                    ||!workProof.contentHash().equals(savedPhysicalFile.getContentHash())||workProof.options()==null)
                throw new IllegalStateException("图书生成封面发布证据不一致");
            var image=createNew(asset,storageNode,savedPhysicalFile,fileName,mimeType,role,cmd,false);
            image.setGeneratedCover(true);image.setGeneratedCoverLayout(workProof.options().layout().name());image.setGeneratedCoverPalette(workProof.options().palette().name());
            image.setGeneratedCoverBackgroundId(workProof.options().backgroundId());
            image.setGeneratedCoverRecipe(workProof.options().recipe());
            image=attachmentRepository.saveAndFlush(image);
            verified(image,cmd,context);
            versionImages.replaceGeneratedWork(asset,image,workProof);
            return;
        }

        UUID versionId=context.versionId();
        if(versionId!=null) {
            var version=versionImages.require(asset,versionId);
            var proof=context.generatedCover();
            AssetAttachment replaced=null;
            if(proof!=null && proof.replacesAttachmentId()!=null) {
                if(!versionId.equals(proof.versionId())||!proof.contentHash().equals(savedPhysicalFile.getContentHash())
                        || cmd.scheme()!=SourceScheme.SANDBOX||!"COVER".equals(role)) throw new IllegalStateException("生成封面发布证据不一致");
                if(!proof.manualStyleChange()) versionImages.assertAutomaticAllowed(asset,versionId,role);
                if(!proof.replacesAttachmentId().equals(version.getCoverAttachmentId())
                        || proof.expectedVersionRevision()==null || proof.expectedVersionRevision()!=version.getRowVersion())
                    throw new IllegalStateException("版本资料或封面已变化，未覆盖当前封面");
                replaced=attachmentRepository.findById(proof.replacesAttachmentId()).filter(a->Boolean.TRUE.equals(a.getGeneratedCover()))
                        .orElseThrow(()->new IllegalStateException("原生成封面不可替换"));
            }
            // A published edition image is a new immutable record. Mutating a shared
            // attachment row would change another edition even at a different path.
            var image=createNew(asset,storageNode,savedPhysicalFile,fileName,mimeType,role,cmd,false);
            var generated=context.generatedCover();
            if("COVER".equals(role) && cmd.scheme()==SourceScheme.SANDBOX && generated!=null
                    && versionId.equals(generated.versionId()) && generated.contentHash().equals(savedPhysicalFile.getContentHash()))
            {
                image.setGeneratedCover(true);
                if(generated.options()!=null) {
                    image.setGeneratedCoverLayout(generated.options().layout().name());
                    image.setGeneratedCoverPalette(generated.options().palette().name());
                    image.setGeneratedCoverBackgroundId(generated.options().backgroundId());
                    image.setGeneratedCoverRecipe(generated.options().recipe());
                }
            }
            image=attachmentRepository.saveAndFlush(image);
            verified(image,cmd,context);
            boolean manual=context.isManualAttachmentPath(cmd.targetRelativePath());
            if(replaced!=null && proof.manualStyleChange()) versionImages.replaceGeneratedManually(asset,versionId,replaced,image);
            else {
                versionImages.link(asset,versionId,image,!manual);
                if(replaced!=null) versionImages.remove(asset,versionId,replaced);
            }
            if(manual && "COVER".equals(role)) versionImages.setPrimary(asset,versionId,image);
            return;
        }

        AssetAttachment entity;
        // The newly published attachment is primary, including OVERWRITE with a
        // different display filename. Do not let projection repair choose an older primary.
        demoteExisting(asset.getId(), role);
        if (policy == CollisionPolicy.OVERWRITE) {
            // OVERWRITE 策略：同角色同文件名 → 更新；同角色不同文件名 → 新增并标记为主
            entity = findExisting(asset.getId(), role, fileName)
                    .map(existing -> updateExisting(existing, storageNode, savedPhysicalFile, fileName, mimeType, cmd))
                    .orElseGet(() -> createNew(asset, storageNode, savedPhysicalFile, fileName, mimeType, role, cmd, true));
        } else {
            // DEMOTE 策略：直接新增，新记录 isPrimary=true，旧记录降级
            // 先将同角色的旧记录全部降级
            entity = createNew(asset, storageNode, savedPhysicalFile, fileName, mimeType, role, cmd, true);
        }

        attachmentRepository.saveAndFlush(entity);
        verified(entity,cmd,context);

        // 同步封面等角色对应的 Asset 字段
        attachmentService.syncRoleFieldInTransaction(context.assetId(), role);

        log.info("[AssetAttachmentDbHandler] Saved AssetAttachment: assetId={}, role={}, path={}, policy={}",
                context.assetId(), role, entity.getRelativePath(), policy);
    }

    /**
     * DEMOTE 策略：将同角色的旧记录全部降级（isPrimary = false）。
     */
    private void demoteExisting(UUID assetId, String role) {
        attachmentRepository.findByAssetIdAndAttachmentRole(assetId, role)
                .stream()
                .filter(a -> Boolean.TRUE.equals(a.getIsPrimary()))
                .forEach(a -> {
                    a.setIsPrimary(false);
                    attachmentRepository.save(a);
                    log.debug("[AssetAttachmentDbHandler] Demoted existing attachment id={}", a.getId());
                });
    }

    private void verified(AssetAttachment image,VfsSaveCommand cmd,PublicationOwner context) {
        jdbc.update("UPDATE asset_attachments SET resource_state='AVAILABLE',resource_checked_at=CURRENT_TIMESTAMP WHERE id=?",image.getId());
        var source=cmd.targetRelativePath()==null?null:context.recoverySources().get(cmd.targetRelativePath());
        if(source==null && cmd.scheme()==SourceScheme.HTTP)source=MediaSourceReference.parse(cmd.source());
        recoverySources.remember(image.getId(),image.getContentHash(),source);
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
        // Keep the old locator BEFORE mutating the managed entity. The deletion intent and
        // new association commit or roll back together; no physical deletion here.
        if (!java.util.Objects.equals(existing.getStorageNode().getId(), storageNode.getId())
                || !java.util.Objects.equals(existing.getRelativePath(), savedPhysicalFile.getRemotePath())) {
            resourceCleanup.queueAttachment(existing);
        }
        existing.setStorageNode(storageNode);
        existing.setFileName(fileName);
        existing.setRelativePath(savedPhysicalFile.getRemotePath());
        existing.setContentHash(savedPhysicalFile.getContentHash());
        existing.setMimeType(mimeType);
        existing.setFileSize(savedPhysicalFile.getSize());
        // source_url 是持久化字段：只能保存可追踪的脱敏展示，不可保存签名 URL/token。
        existing.setSourceUrl(isHttpSource(cmd.source()) ? cmd.safeSourceDescription() : null);
        // OVERWRITE 时标记为主
        existing.setIsPrimary(true);
        log.debug("[AssetAttachmentDbHandler] Updating existing Attachment id={}", existing.getId());
        return existing;
    }

    private AssetAttachment createNew(Asset asset, StorageNode storageNode,
                                       VfsFile savedPhysicalFile, String fileName,
                                       String mimeType, String role, VfsSaveCommand cmd,
                                       boolean isPrimary) {
        return AssetAttachment.builder()
                .asset(asset)
                .storageNode(storageNode)
                .attachmentRole(role)
                .fileName(fileName)
                .relativePath(savedPhysicalFile.getRemotePath())
                .contentHash(savedPhysicalFile.getContentHash())
                .isPrimary(isPrimary)
                .mimeType(mimeType)
                .fileSize(savedPhysicalFile.getSize())
                .sourceUrl(isHttpSource(cmd.source()) ? cmd.safeSourceDescription() : null)
                .build();
    }

    private boolean isHttpSource(String source) {
        return source != null
                && (source.toLowerCase().startsWith("http://") || source.toLowerCase().startsWith("https://"));
    }
}
