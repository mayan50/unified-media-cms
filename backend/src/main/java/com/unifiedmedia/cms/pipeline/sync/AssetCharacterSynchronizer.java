package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetCharacter;
import com.unifiedmedia.cms.enums.CharacterType;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.AssetCharacterRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 角色同步器 — 将 pendingCharacters 写入 asset_characters 表。
 * <p>
 * 同步策略：每次全量替换（先删后插），保证 sort_order 正确。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssetCharacterSynchronizer implements AssetDataSynchronizer {

    private final AssetCharacterRepository characterRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        synchronize(draft,managedAsset,null);
    }

    public void synchronize(AssetDraft draft, Asset managedAsset, java.util.UUID versionId) {
        List<Map<String, Object>> pending = draft.getPendingCharacters();
        if (pending == null || pending.isEmpty()) return;

        // 先查出现有角色，用于判断是否需要更新
        List<AssetCharacter> existing = versionId==null?characterRepository.findByAssetIdOrderBySortOrder(managedAsset.getId())
                :characterRepository.findByContentVersionIdOrderBySortOrder(versionId);
        Map<String, AssetCharacter> existingMap = new LinkedHashMap<>();
        for (AssetCharacter c : existing) {
            existingMap.put(key(c.getCharacterName(), c.getCharacterType()), c);
        }

        int order = 0;
        for (Map<String, Object> ch : pending) {
            String name = (String) ch.get("name");
            String typeStr = (String) ch.get("type");
            CharacterType type = parseType(typeStr);
            if (name == null || type == null) continue;

            String source = (String) ch.getOrDefault("source", "unknown");
            String avatarUrl = (String) ch.get("avatarUrl");
            String description = (String) ch.get("description");

            // upsert: 同名+同类型视为同一角色
            AssetCharacter entity = existingMap.remove(key(name, type));
            if (entity != null) {
                entity.setSortOrder(order);
                entity.setSource(source);
                if (avatarUrl != null) entity.setAvatarUrl(avatarUrl);
                if (description != null) entity.setDescription(description);
            } else {
                entity = AssetCharacter.builder()
                        .assetId(managedAsset.getId())
                        .contentVersionId(versionId)
                        .characterName(name)
                        .characterType(type)
                        .source(source)
                        .avatarUrl(avatarUrl)
                        .description(description)
                        .sortOrder(order)
                        .build();
            }
            characterRepository.save(entity);
            order++;
        }

        // 删除不再出现的旧角色
        for (AssetCharacter leftover : existingMap.values()) {
            characterRepository.delete(leftover);
        }

        draft.getPendingCharacters().clear();
    }

    private CharacterType parseType(String typeStr) {
        if (typeStr == null) return null;
        try {
            return CharacterType.valueOf(typeStr);
        } catch (IllegalArgumentException e) {
            log.warn("[AssetCharacterSynchronizer] Unknown character type: {}", typeStr);
            return null;
        }
    }

    private String key(String name, CharacterType type) {
        return name + "|" + type;
    }
}
