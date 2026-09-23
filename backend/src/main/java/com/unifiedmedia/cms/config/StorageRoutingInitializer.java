package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.RequiredArgsConstructor;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.extern.slf4j.Slf4j;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.context.event.EventListener;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.stereotype.Component;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.transaction.annotation.Transactional;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

import java.nio.file.Path;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.util.Map;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

/**
 * 项目启动时写入基础兜底路由规则和默认本地存储节点。
 *
 * 1. 若系统中无 LOCAL 存储节点，自动创建一个（basePath = 项目目录下的 media-storage/）
 * 2. 若无兜底路由（ALL → ALL），自动创建一条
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
        // ── 1. 确保至少存在一个 LOCAL 存储节点 ──
        StorageNode defaultNode = storageNodeRepository.findAll().stream()
                .filter(n -> StorageProviderType.LOCAL.name().equals(n.getProviderType()))
                .findFirst()
                .orElse(null);

        if (defaultNode == null) {
            String basePath = resolveDefaultBasePath();
            defaultNode = StorageNode.builder()
                    .name("本地存储")
                    .providerType(StorageProviderType.LOCAL.name())
                    .basePath(basePath)
                    .connectionConfig("{}")
                    .isReadonly(false)
                    .build();
            storageNodeRepository.save(defaultNode);
            log.info("[StorageRouting] Auto-created default LOCAL storage node: name='本地存储', basePath={}", basePath);
        }

        // ── 2. 确保兜底路由 ALL → ALL 存在 ──
        if (routingRepository.existsByMediaCategoryAndAttachmentRole("ALL", "ALL")) {
            log.info("[StorageRouting] Default ALL→ALL routing already exists, skipping");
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

    /**
     * 解析默认本地存储路径：
     * 1. 项目根目录下的 media-storage/（优先）
     * 2. fallback 到用户 home 目录下的 .unified-media-cms/media/
     */
    private String resolveDefaultBasePath() {
        String projectRoot = System.getProperty("user.dir");
        Path mediaPath = Path.of(projectRoot, "media-storage");
        if (mediaPath.toFile().mkdirs()) {
            log.info("[StorageRouting] Created media-storage directory: {}", mediaPath.toAbsolutePath());
        }
        if (mediaPath.toFile().isDirectory()) {
            return mediaPath.toAbsolutePath().toString();
        }
        // fallback: home directory
        Path homePath = Path.of(System.getProperty("user.home"), ".unified-media-cms", "media");
        homePath.toFile().mkdirs();
        return homePath.toAbsolutePath().toString();
    }
}
