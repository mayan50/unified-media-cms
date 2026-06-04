package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 项目启动时写入基础兜底路由规则。
 * ALL → ALL → 默认本地节点，priority=0，path_template 为最简单的扁平结构。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StorageRoutingInitializer {

    private final StorageRoutingRepository routingRepository;
    private final StorageNodeRepository storageNodeRepository;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initDefaultRouting() {
        // 已存在则跳过
        if (routingRepository.existsByMediaCategoryAndAttachmentRole("ALL", "ALL")) {
            log.info("[StorageRouting] Default ALL→ALL routing already exists, skipping initialization");
            return;
        }

        // 找默认本地节点（第一个 LOCAL 类型的节点）
        StorageNode defaultNode = storageNodeRepository.findAll().stream()
                .filter(n -> "LOCAL".equals(n.getProviderType()))
                .findFirst()
                .orElse(null);

        if (defaultNode == null) {
            log.warn("[StorageRouting] No LOCAL storage node found, cannot create default routing");
            return;
        }

        StorageRouting fallback = StorageRouting.builder()
                .mediaCategory("ALL")
                .attachmentRole("ALL")
                .primaryNode(defaultNode)
                .pathTemplate("{{material.role}}/{{material.fileName}}")
                .priority(0)
                .build();

        routingRepository.save(fallback);
        log.info("[StorageRouting] Default fallback routing created: ALL→ALL→node '{}' (id={})",
                defaultNode.getName(), defaultNode.getId());
    }
}
