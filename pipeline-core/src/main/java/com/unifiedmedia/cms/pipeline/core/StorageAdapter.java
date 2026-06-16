package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.entity.StorageNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 存储适配器 SPI — 虚拟文件系统的核心抽象。
 * <p>
 * 所有存储类型必须实现此接口，底座通过 {@code StorageAdapterRegistry} 自动发现。
 * 本地文件实现零拷贝优化，远端存储按需拉取。
 */
public interface StorageAdapter {

    /** 支持的存储类型，如 "LOCAL"、"S3"、"WEBDAV" */
    String supports();

    /**
     * 判断是否可以处理指定 providerType。
     * 默认只匹配 supports()，子类可覆盖以支持多种类型（如 S3 适配器同时处理 MINIO）。
     */
    default boolean canHandle(String providerType) {
        return supports().equalsIgnoreCase(providerType);
    }

    /** 列出存储节点指定路径下的所有文件 */
    List<VfsFile> listFiles(StorageNode node, String targetPath);

    /** 将远端文件拉取到本地沙箱，返回本地路径。本地文件直接返回原始路径（零拷贝） */
    Path downloadToSandbox(StorageNode node, VfsFile file, String taskId);

    /** 将本地沙箱文件推送到远端存储 */
    void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath);

    /** 删除远端文件（可选） */
    default void delete(StorageNode node, String remotePath) {
        throw new UnsupportedOperationException("delete not supported by " + supports());
    }

    /** 重命名远端文件（可选） */
    default void rename(StorageNode node, String oldPath, String newName) {
        throw new UnsupportedOperationException("rename not supported by " + supports());
    }

    /** 复制文件到新路径（可选）— LOCAL=Files.copy, S3=CopyObject, WebDAV=COPY */
    default void copyTo(StorageNode node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("copyTo not supported by " + supports());
    }

    /** 创建硬链接（可选）— 仅 LOCAL 支持，同文件系统零额外空间 */
    default void hardlink(StorageNode node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("hardlink not supported by " + supports());
    }

    /** 创建软链接（可选）— 仅 LOCAL 支持，跨文件系统零额外空间 */
    default void symlink(StorageNode node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("symlink not supported by " + supports());
    }

    /**
     * 获取存储节点的容量指标。
     * 本地存储：FileStore.getTotalSpace/getUsableSpace（毫秒级，零 DB I/O）
     * 远端存储：Admin API 或 ListObjects 累加
     * <p>
     * 严禁将返回值持久化到数据库——容量是易变数据，真相源是文件系统。
     */
    default StorageMetrics getStorageMetrics(StorageNode node) {
        throw new UnsupportedOperationException("getStorageMetrics not supported by " + supports());
    }

    /**
     * 检查指定相对路径的文件是否存在于存储节点上。
     * LOCAL: Files.exists()
     * S3/MinIO: HeadObject
     * WebDAV: PROPFIND
     */
    default boolean exists(StorageNode node, String relativePath) {
        throw new UnsupportedOperationException("exists not supported by " + supports());
    }

    /**
     * 批量检查文件是否存在，返回不存在的文件路径列表。
     * 默认实现逐个调用 exists()，子类可覆盖为批量 API 以提升性能。
     * <p>
     * 用途：basePath 修改前的抽样探针校验。
     *
     * @param node          存储节点
     * @param relativePaths 待检查的相对路径列表
     * @return 不存在的文件路径列表（空列表表示全部存在）
     */
    default List<String> batchExists(StorageNode node, List<String> relativePaths) {
        List<String> missing = new ArrayList<>();
        for (String path : relativePaths) {
            if (!exists(node, path)) {
                missing.add(path);
            }
        }
        return missing;
    }

    /**
     * 测试存储节点连通性。
     * <p>
     * 返回 ConnectionTestResult 包含是否成功、失败原因、以及可选的额外信息（如桶是否已存在）。
     * 各适配器必须实现此方法以支持前端"测试连接"按钮。
     */
    default ConnectionTestResult testConnection(StorageNode node) {
        throw new UnsupportedOperationException("testConnection not supported by " + supports());
    }

    /**
     * 确保存储桶/目录存在（如 MinIO 自动创建桶）。
     * <p>
     * 仅 S3/MinIO 适配器需要实现。其他类型默认无操作。
     *
     * @return true 如果桶被新创建，false 如果桶已存在
     */
    default boolean ensureBucket(StorageNode node) {
        return false; // 默认无操作
    }

    /**
     * 处理完成后清理。本地文件零拷贝不做事；远端文件推回+删除临时副本。
     * 适配器自己判断 localPath vs remotePath。
     */
    default void cleanupAfterProcessing(VfsFile file) {
        if (file.getLocalPath() != null && !file.getLocalPath().equals(file.getRemotePath())) {
            uploadFromSandbox(null, Path.of(file.getLocalPath()), file.getRemotePath());
            try { java.nio.file.Files.deleteIfExists(Path.of(file.getLocalPath())); } catch (Exception ignored) {}
        }
    }
}
