package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;

/**
 * 项目启动时写入基础兜底路由规则和默认本地存储节点。
 *
 * 1. 若系统中无 LOCAL 存储节点，自动创建一个（仅表示本机连接，不绑定目录）
 * 2. 若无兜底路由（ALL → ALL），自动创建一条
 */
@Slf4j
@Component
public class StorageRoutingInitializer {

    private final StorageRoutingRepository routingRepository;
    private final StorageNodeRepository storageNodeRepository;
    /** 经 Spring 环境解析的数据根：环境变量、命令行 --cms.data-root 与 EPP 注入值都走同一来源。 */
    private final String dataRoot;

    public StorageRoutingInitializer(StorageRoutingRepository routingRepository,
                                     StorageNodeRepository storageNodeRepository,
                                     @Value("${cms.data-root}") String dataRoot) {
        this.routingRepository = routingRepository;
        this.storageNodeRepository = storageNodeRepository;
        this.dataRoot = Path.of(dataRoot).toAbsolutePath().normalize().toString();
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initDefaultRouting() {
        // ── 1. 确保至少存在一个 LOCAL 存储节点 ──
        StorageNode defaultNode = storageNodeRepository.findAll().stream()
                .filter(n -> StorageProviderType.LOCAL.name().equals(n.getProviderType()))
                .findFirst()
                .orElse(null);

        if (defaultNode == null) {
            defaultNode = StorageNode.builder()
                    .name("本地存储")
                    .providerType(StorageProviderType.LOCAL.name())
                    .connectionConfig("{}")
                    .isReadonly(false)
                    .build();
            storageNodeRepository.save(defaultNode);
            log.info("[StorageRouting] 已创建默认本地连接，输出目录由路由规则独立管理");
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
                .outputDirectory(resolveDefaultOutputDirectory())
                .pathTemplate(com.unifiedmedia.cms.service.StorageRoutingService.DEFAULT_PATH)
                .priority(0)
                .build();

        routingRepository.save(fallback);
        log.info("[StorageRouting] Default fallback routing created: ALL→ALL→node '{}' (id={})",
                defaultNode.getName(), defaultNode.getId());
    }

    /**
     * 默认输出目标指向项目唯一的运行数据根（绝对路径）。
     * 消费 Spring 环境的 cms.data-root：命令行、环境变量与 EPP 注入的值与内容根保持一致，
     * 不会再按 user.dir 静态展开。此处不创建任何目录。
     */
    private String resolveDefaultOutputDirectory() {
        return dataRoot;
    }
}
