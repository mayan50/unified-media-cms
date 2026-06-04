package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * 将 storage_nodes.config JSONB 中的 basePath 迁移到一级字段。
 * 一次性迁移：如果 basePath 字段为空但 config 中有 basePath，则提取并填充。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StorageNodeBasePathMigrator {

    private final StorageNodeRepository storageNodeRepository;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void migrateBasePath() {
        var nodes = storageNodeRepository.findAll();
        int migrated = 0;

        for (StorageNode node : nodes) {
            if (node.getBasePath() != null && !node.getBasePath().isEmpty()) {
                continue; // 已经有值，跳过
            }

            Map<String, Object> config = node.getConfig();
            if (config != null && config.containsKey("basePath")) {
                Object basePathObj = config.get("basePath");
                if (basePathObj instanceof String basePath && !basePath.isEmpty()) {
                    node.setBasePath(basePath);
                    storageNodeRepository.save(node);
                    migrated++;
                    log.info("[StorageNode] Migrated basePath for node '{}': {}", node.getName(), basePath);
                }
            }
        }

        if (migrated > 0) {
            log.info("[StorageNode] basePath migration complete: {} nodes migrated", migrated);
        } else {
            log.debug("[StorageNode] basePath migration: no nodes needed migration");
        }
    }
}
