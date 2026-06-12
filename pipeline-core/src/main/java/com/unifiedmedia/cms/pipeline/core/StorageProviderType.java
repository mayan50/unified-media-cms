package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 存储节点提供商类型 — 标识底层存储技术。
 * <p>
 * 新增 SPI 适配器时需同步扩展此枚举。
 */
@Getter
public enum StorageProviderType {

    LOCAL("本地存储", "mdi-harddisk"),
    MINIO("MinIO", "mdi-cloud-outline"),
    S3("Amazon S3", "mdi-cloud-outline"),
    WEBDAV("WebDAV", "mdi-cloud-sync");

    private final String label;
    /** Vuetify mdi 图标名 */
    private final String icon;

    StorageProviderType(String label, String icon) {
        this.label = label;
        this.icon = icon;
    }
}
