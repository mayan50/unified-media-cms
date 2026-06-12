package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 存储适配器注册表 — 自动发现所有 StorageAdapter 实现。
 * <p>
 * 支持一个适配器处理多种 providerType（如 S3StorageAdapter 同时处理 S3 和 MINIO）。
 * 优先匹配 supports() 精确值，其次匹配 canHandle()。
 */
@Component
@RequiredArgsConstructor
public class StorageAdapterRegistry {

    private final List<StorageAdapter> adapters;

    public StorageAdapter getAdapter(String providerType) {
        // 1. 精确匹配 supports()
        for (StorageAdapter a : adapters) {
            if (a.supports().equalsIgnoreCase(providerType)) {
                return a;
            }
        }
        // 2. 模糊匹配 canHandle()（如 S3 适配器同时处理 MINIO）
        for (StorageAdapter a : adapters) {
            if (a.canHandle(providerType)) {
                return a;
            }
        }
        throw new UnsupportedOperationException("No storage adapter for: " + providerType);
    }
}
