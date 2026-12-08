package com.unifiedmedia.cms.library.store;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 受控远端适配器注册处（首包 A 测试基建）。
 * 生产代码路径默认不注册任何远端；隔离测试把一个临时目录注册为某节点的“受控远端”，
 * 用于离线/写失败注入。真实网盘适配器在工作包 B 接入，本类不冒充其验收。
 */
@Component
public class ControlledRemoteRegistry {

    private final Map<UUID, ControlledRemoteMetadataStore> stores = new ConcurrentHashMap<>();

    public void register(UUID storageNodeId, ControlledRemoteMetadataStore store) {
        stores.put(storageNodeId, store);
    }

    public void unregister(UUID storageNodeId) {
        stores.remove(storageNodeId);
    }

    public Optional<ControlledRemoteMetadataStore> find(UUID storageNodeId) {
        return Optional.ofNullable(stores.get(storageNodeId));
    }
}
