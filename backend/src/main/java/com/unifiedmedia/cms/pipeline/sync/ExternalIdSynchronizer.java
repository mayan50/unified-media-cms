package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.ExternalId;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.ExternalIdRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 外部ID同步器 — 将 pendingExternalIds 写入 external_ids 表。
 * <p>
 * 同一 asset + source + identifier 只保留一条记录（upsert）。
 * 支持同一资产多个同 source 但不同 identifier 的记录（如多个 ISBN）。
 * metadata 一起写入（版本/发行属性扩展）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExternalIdSynchronizer implements AssetDataSynchronizer {

    private final ExternalIdRepository externalIdRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        if (draft.getPendingExternalIds() == null || draft.getPendingExternalIds().isEmpty()) return;

        for (Map<String, String> ext : draft.getPendingExternalIds()) {
            String source = ext.get("source");
            String identifier = ext.get("identifier");
            String url = ext.get("url");

            if (source == null || identifier == null) continue;

            // upsert: 同一 asset + source + identifier 只保留一条
            List<ExternalId> existing = externalIdRepository.findByAssetId(managedAsset.getId())
                    .stream().filter(e -> source.equals(e.getSource()) && identifier.equals(e.getIdentifier()))
                    .toList();

            ExternalId externalId;
            if (!existing.isEmpty()) {
                externalId = existing.get(0);
                externalId.setUrl(url);
                // 合并 metadata（如果 pending 中有）
                @SuppressWarnings("unchecked")
                Map<String, Object> pendingMeta = (Map<String, Object>) (Object) ext.get("metadata");
                if (pendingMeta != null && !pendingMeta.isEmpty()) {
                    externalId.getMetadata().putAll(pendingMeta);
                }
            } else {
                @SuppressWarnings("unchecked")
                Map<String, Object> pendingMeta = (Map<String, Object>) (Object) ext.get("metadata");
                externalId = ExternalId.builder()
                        .assetId(managedAsset.getId())
                        .source(source)
                        .identifier(identifier)
                        .url(url)
                        .metadata(pendingMeta != null ? pendingMeta : Map.of())
                        .build();
            }

            externalIdRepository.save(externalId);
            log.debug("[ExternalIdSynchronizer] Saved: assetId={}, source={}, identifier={}, metadata={}",
                    managedAsset.getId(), source, identifier, externalId.getMetadata());
        }

        draft.getPendingExternalIds().clear();
    }
}
