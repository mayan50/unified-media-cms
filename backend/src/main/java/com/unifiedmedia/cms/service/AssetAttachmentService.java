package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 附件同步服务 — 封面等角色附件变更后统一刷新 Asset 对应字段。
 * <p>
 * 图书的明确封面选择由 BookWorkMetadata 保存，Asset.coverUrl 只是便捷缓存。
 * 无图书资料的旧资产仍使用附件主图标记。
 * 任何场景（刮削落盘、手动上传、setPrimary、删除）触发附件变更后，
 * 都应调用本服务同步 Asset 上的冗余字段。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssetAttachmentService {

    private final AssetRepository assetRepository;
    private final AssetAttachmentRepository attachmentRepository;
    private final com.unifiedmedia.cms.repository.BookWorkMetadataRepository workMetadata;

    /**
     * 封面同步 — 图书读取明确选定的封面；旧资产读取附件主图的 VFS URI。
     * <p>
     * 规则：
     * <ol>
     *   <li>已有图书资料时，只投影其封面选择，清空也保持清空</li>
     *   <li>其他资产查找 role=COVER 的所有附件</li>
     *   <li>优先取 isPrimary=true 的附件</li>
     *   <li>如果没有 primary，取第一个附件</li>
     *   <li>如果没有任何 COVER 附件 → coverUrl 设为 null</li>
     * </ol>
     * <p>
     * 使用 REQUIRES_NEW 传播，确保在新事务中执行，能看到所有并发上传已提交的附件。
     *
     * @param assetId 资产 ID
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void syncCoverUrl(UUID assetId) {
        Asset asset = assetRepository.lockContentOwner(assetId).orElse(null);
        if (asset == null) {
            log.warn("[AssetAttachmentService] Asset not found: {}, skip sync", assetId);
            return;
        }

        List<AssetAttachment> covers = attachmentRepository.findByAssetIdAndAttachmentRole(assetId, "COVER");
        var metadata=workMetadata.findById(assetId).orElse(null);
        if(metadata!=null) {
            // Work selection remains authoritative even after the last body is moved away.
            // A deliberately cleared cover must not be restored from legacy primary flags.
            asset.setCoverUrl(metadata.getCoverAttachmentId()==null?null:attachmentRepository.findById(metadata.getCoverAttachmentId())
                    .filter(a->assetId.equals(a.getAsset().getId())&&"COVER".equals(a.getAttachmentRole()))
                    .orElseThrow(()->new IllegalStateException("图书封面归属无效")).getVfsUri());
            assetRepository.save(asset);return;
        }

        // 自动修复 primary — 保证同角色下有且仅有一个 primary
        AssetAttachment currentPrimary = null;
        List<AssetAttachment> duplicatePrimaries = new ArrayList<>();
        for (AssetAttachment a : covers) {
            if (Boolean.TRUE.equals(a.getIsPrimary())) {
                if (currentPrimary == null) {
                    currentPrimary = a;
                } else {
                    duplicatePrimaries.add(a);
                }
            }
        }

        if (currentPrimary == null && !covers.isEmpty()) {
            // 没有 primary — 提升第一个
            AssetAttachment newPrimary = covers.get(0);
            newPrimary.setIsPrimary(true);
            attachmentRepository.save(newPrimary);
            currentPrimary = newPrimary;
            log.info("[AssetAttachmentService] Auto-promoted first COVER attachment to primary: assetId={}, attachmentId={}",
                    assetId, newPrimary.getId());
        } else if (!duplicatePrimaries.isEmpty()) {
            // 多个 primary — 清除多余的，只保留第一个
            for (AssetAttachment dup : duplicatePrimaries) {
                dup.setIsPrimary(false);
                attachmentRepository.save(dup);
                log.info("[AssetAttachmentService] Cleared duplicate primary: assetId={}, attachmentId={}",
                        assetId, dup.getId());
            }
        }

        // 优先取 primary，没有 primary 取第一个
        AssetAttachment primaryCover = covers.stream()
                .filter(a -> Boolean.TRUE.equals(a.getIsPrimary()))
                .findFirst()
                .orElse(covers.isEmpty() ? null : covers.get(0));

        String newCoverUrl = primaryCover != null ? primaryCover.getVfsUri() : null;
        // 只有值变化时才更新，避免无意义的写库
        if (newCoverUrl == null && asset.getCoverUrl() == null) return;
        if (newCoverUrl != null && newCoverUrl.equals(asset.getCoverUrl())) return;

        asset.setCoverUrl(newCoverUrl);
        assetRepository.save(asset);

        log.info("[AssetAttachmentService] Synced coverUrl: assetId={}, coverUrl={}", assetId, newCoverUrl);
    }

    /**
     * 通用角色同步 — 刷新 Asset 上与附件角色对应的冗余字段。
     * <p>
     * 目前只处理 COVER，未来扩展 BACKDROP 等只需在此方法内加分支。
     *
     * @param assetId  资产 ID
     * @param role     附件角色（AssetRole.name() 或原始字符串）
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void syncRoleField(UUID assetId, String role) {
        syncRoleFieldInTransaction(assetId, role);
    }

    /** Publication uses its existing transaction; after-commit callers keep the new-tx API above. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void syncRoleFieldInTransaction(UUID assetId, String role) {
        if (role == null) return;

        switch (role) {
            case "COVER" -> syncCoverUrl(assetId);
            // 未来扩展：
            // case "BACKDROP" -> syncBackdropUrl(assetId);
            default -> { /* 其他角色不需要同步到 Asset 字段 */ }
        }
    }
}
