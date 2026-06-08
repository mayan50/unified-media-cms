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

import java.util.List;
import java.util.UUID;

/**
 * 附件同步服务 — 封面等角色附件变更后统一刷新 Asset 对应字段。
 * <p>
 * 核心原则：附件表是唯一真相源，Asset.coverUrl 只是便捷缓存。
 * 任何场景（刮削落盘、手动上传、setPrimary、删除）触发附件变更后，
 * 都应调用本服务同步 Asset 上的冗余字段。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssetAttachmentService {

    private final AssetRepository assetRepository;
    private final AssetAttachmentRepository attachmentRepository;

    /**
     * 封面同步 — 刷新 Asset.coverUrl 为附件表中最优先的 COVER 附件的 VFS URI。
     * <p>
     * 规则：
     * <ol>
     *   <li>查找该 asset 的 role=COVER 的所有附件</li>
     *   <li>优先取 isPrimary=true 的附件</li>
     *   <li>如果没有 primary，取第一个附件</li>
     *   <li>如果没有任何 COVER 附件 → coverUrl 设为 null</li>
     * </ol>
     *
     * @param assetId 资产 ID
     */
    @Transactional
    public void syncCoverUrl(UUID assetId) {
        Asset asset = assetRepository.findById(assetId).orElse(null);
        if (asset == null) {
            log.warn("[AssetAttachmentService] Asset not found: {}, skip sync", assetId);
            return;
        }

        List<AssetAttachment> covers = attachmentRepository.findByAssetIdAndAttachmentRole(assetId, "COVER");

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
    @Transactional
    public void syncRoleField(UUID assetId, String role) {
        if (role == null) return;

        switch (role) {
            case "COVER" -> syncCoverUrl(assetId);
            // 未来扩展：
            // case "BACKDROP" -> syncBackdropUrl(assetId);
            default -> { /* 其他角色不需要同步到 Asset 字段 */ }
        }
    }
}
