package com.unifiedmedia.cms.pipeline.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.VfsFile;

import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地磁盘存储适配器 — 零拷贝优化。
 * <p>
 * 本地文件无需下载到沙箱，直接返回原始路径供下游只读使用。
 */
@Slf4j
@Component
public class LocalStorageAdapter implements StorageAdapter {

    @Override
    public String supports() { return "LOCAL"; }

    @Override
    public List<VfsFile> listFiles(StorageNode node, String targetPath) {
        Path root = resolveBasePath(node);
        Path target = targetPath != null && !targetPath.isBlank() ? root.resolve(targetPath) : root;

        if (!Files.exists(target)) return List.of();

        // 单文件：包装成单元素列表返回
        if (Files.isRegularFile(target)) {
            return List.of(buildVfsFile(node, target));
        }

        // 目录：遍历
        List<VfsFile> entries = new ArrayList<>();
        try {
            Files.walkFileTree(target, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!Files.isDirectory(file)) entries.add(buildVfsFile(node, file));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.error("[LocalStorageAdapter] Failed to list files in {}", target, e);
        }
        return entries;
    }

    private VfsFile buildVfsFile(StorageNode node, Path file) {
        try {
            String absPath = file.toRealPath().toString();
            return VfsFile.builder()
                    .storageNodeId(node.getId())
                    .providerType("LOCAL")
                    .remotePath(absPath)
                    .localPath(absPath)
                    .fileName(file.getFileName().toString())
                    .size(Files.size(file))
                    .isDirectory(false)
                    .creationTime(Files.getLastModifiedTime(file).toMillis())
                    .lastModifiedTime(Files.getLastModifiedTime(file).toMillis())
                    .build();
        } catch (IOException e) {
            String absPath = file.toAbsolutePath().toString();
            return VfsFile.builder()
                    .storageNodeId(node.getId())
                    .providerType("LOCAL")
                    .remotePath(absPath)
                    .localPath(absPath)
                    .fileName(file.getFileName().toString())
                    .isDirectory(false)
                    .build();
        }
    }

    @Override
    public Path downloadToSandbox(StorageNode node, VfsFile file, String taskId) {
        // 本地文件零拷贝：localPath 就是 remotePath
        if (file.getLocalPath() == null) file.setLocalPath(file.getRemotePath());
        return null; // 无临时文件需清理
    }

    @Override
    public void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath) {
        // 本地文件无需上传
    }

    /**
     * 本地磁盘容量探针 — 毫秒级 OS 系统调用，零 DB I/O。
     */
    @Override
    public StorageMetrics getStorageMetrics(StorageNode node) {
        try {
            Path root = resolveBasePath(node);
            FileStore store = Files.getFileStore(root);
            long total = store.getTotalSpace();
            long usable = store.getUsableSpace();
            return new StorageMetrics(total, total - usable, usable);
        } catch (IOException e) {
            log.error("[LocalStorageAdapter] Failed to get storage metrics for node {}", node.getName(), e);
            return new StorageMetrics(0, 0, 0);
        }
    }

    /**
     * 检查文件是否存在于本地存储节点上。
     * 拼接 basePath + relativePath，调用 Files.exists()。
     */
    @Override
    public boolean exists(StorageNode node, String relativePath) {
        Path root = resolveBasePath(node);
        Path fullPath = root.resolve(relativePath);
        return Files.exists(fullPath);
    }

    private final ObjectMapper objectMapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private Path resolveBasePath(StorageNode node) {
        // 优先使用一级字段
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) {
            return Path.of(node.getBasePath());
        }
        // Fallback: 从 connectionConfig 解析
        String config = node.getConnectionConfig();
        if (config == null || config.isBlank()) return Path.of("/");
        try {
            Map<String, Object> cfg = objectMapper.readValue(config, Map.class);
            String basePath = (String) cfg.getOrDefault("basePath", "/");
            return Path.of(basePath);
        } catch (Exception e) {
            log.error("[LocalStorageAdapter] Failed to parse connectionConfig: {}", config, e);
            return Path.of("/");
        }
    }
}
