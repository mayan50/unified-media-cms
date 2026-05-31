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
 * 同一 asset + source 只保留一条记录（upsert）。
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

            // upsert: 同一 asset + source 只保留一条
            List<ExternalId> existing = externalIdRepository.findByAssetId(managedAsset.getId())
                    .stream().filter(e -> source.equals(e.getSource()))
                    .toList();

            ExternalId externalId;
            if (!existing.isEmpty()) {
                externalId = existing.get(0);
                externalId.setIdentifier(identifier);
                externalId.setUrl(url);
            } else {
                externalId = ExternalId.builder()
                        .assetId(managedAsset.getId())
                        .source(source)
                        .identifier(identifier)
                        .url(url)
                        .build();
            }

            externalIdRepository.save(externalId);
            log.debug("[ExternalIdSynchronizer] Saved: assetId={}, source={}, identifier={}",
                    managedAsset.getId(), source, identifier);
        }

        draft.getPendingExternalIds().clear();
    }
}
