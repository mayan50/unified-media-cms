package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;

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
    public String supports() { return StorageProviderType.LOCAL.name(); }

    @Override
    public List<VfsFile> listFiles(StorageNode node, String targetPath) {
        Path root = resolveBasePath(node);
        // path="/" 或空白 → 列出 basePath 根目录
        Path target;
        if (targetPath == null || targetPath.isBlank() || "/".equals(targetPath)) {
            target = root;
        } else {
            target = root.resolve(targetPath);
        }

        if (!Files.exists(target)) return List.of();

        // 单文件：包装成单元素列表返回
        if (Files.isRegularFile(target)) {
            return List.of(buildVfsFile(node, target, false));
        }

        // 目录：遍历（只列一级内容，跳过无权限）
        List<VfsFile> entries = new ArrayList<>();
        try {
            Files.walkFileTree(target, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    entries.add(buildVfsFile(node, file, false));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE; // 跳过无权限/损坏的文件
                }

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(target)) return FileVisitResult.CONTINUE; // 根目录继续
                    entries.add(buildVfsFile(node, dir, true)); // 子目录加入列表（但不递归）
                    return FileVisitResult.SKIP_SUBTREE;
                }
            });
        } catch (IOException e) {
            log.error("[LocalStorageAdapter] Failed to list files in {}", target, e);
        }
        return entries;
    }

    private VfsFile buildVfsFile(StorageNode node, Path file, boolean isDirectory) {
        try {
            String absPath = file.toRealPath().toString();
            return VfsFile.builder()
                    .storageNodeId(node.getId())
                    .providerType(StorageProviderType.LOCAL.name())
                    .remotePath(absPath)
                    .localPath(absPath)
                    .fileName(file.getFileName().toString())
                    .size(isDirectory ? 0L : Files.size(file))
                    .isDirectory(isDirectory)
                    .creationTime(Files.getLastModifiedTime(file).toMillis())
                    .lastModifiedTime(Files.getLastModifiedTime(file).toMillis())
                    .build();
        } catch (IOException e) {
            String absPath = file.toAbsolutePath().toString();
            return VfsFile.builder()
                    .storageNodeId(node.getId())
                    .providerType(StorageProviderType.LOCAL.name())
                    .remotePath(absPath)
                    .localPath(absPath)
                    .fileName(file.getFileName().toString())
                    .isDirectory(isDirectory)
                    .build();
        }
    }

    @Override
    public Path downloadToSandbox(StorageNode node, VfsFile file, String taskId) {
        // 本地文件零拷贝：localPath 就是 remotePath，不需要下载
        if (file.getLocalPath() == null) file.setLocalPath(file.getRemotePath());
        return Path.of(file.getLocalPath());
    }

    @Override
    public void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath) {
        Path root = resolveBasePath(node);
        Path targetPath = root.resolve(targetRemotePath);

        log.debug("[LocalStorageAdapter] uploadFromSandbox: basePath={}, root={}, remotePath={}, targetPath={}",
                node.getBasePath(), root, targetRemotePath, targetPath);

        try {
            // 确保目标目录存在
            Path parentDir = targetPath.getParent();
            if (parentDir != null) {
                Files.createDirectories(parentDir);
            }
            // 复制文件到目标路径
            Files.copy(localSandboxFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
            log.info("[LocalStorageAdapter] Uploaded sandbox file to: {}", targetPath);
        } catch (IOException e) {
            throw new RuntimeException("Failed to upload sandbox file to " + targetPath, e);
        }
    }

    /**
     * 本地文件重命名/移动 — 操作系统级 mv，零拷贝。
     */
    @Override
    public void rename(StorageNode node, String oldPath, String newName) {
        Path oldFilePath = resolveAbsolutePath(node, oldPath);
        Path newFilePath = resolveAbsolutePath(node, newName);

        try {
            ensureParentDir(newFilePath);
            Files.move(oldFilePath, newFilePath, StandardCopyOption.REPLACE_EXISTING);
            log.info("[LocalStorageAdapter] Renamed: {} -> {}", oldFilePath, newFilePath);
        } catch (IOException e) {
            throw new RuntimeException("Failed to rename " + oldFilePath + " to " + newFilePath, e);
        }
    }

    /**
     * 本地文件复制 — 保留源文件，目标路径多一份副本。
     */
    @Override
    public void copyTo(StorageNode node, String sourcePath, String targetPath) {
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            ensureParentDir(tgt);
            Files.copy(src, tgt, StandardCopyOption.REPLACE_EXISTING);
            log.info("[LocalStorageAdapter] Copied: {} -> {}", src, tgt);
        } catch (IOException e) {
            throw new RuntimeException("Failed to copy " + src + " to " + tgt, e);
        }
    }

    /**
     * 本地硬链接 — 同文件系统零额外空间。
     */
    @Override
    public void hardlink(StorageNode node, String sourcePath, String targetPath) {
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            ensureParentDir(tgt);
            Files.deleteIfExists(tgt);
            Files.createLink(tgt, src);
            log.info("[LocalStorageAdapter] Hardlinked: {} -> {}", src, tgt);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create hardlink " + src + " -> " + tgt
                    + "（可能不在同一文件系统）", e);
        }
    }

    /**
     * 本地软链接 — 跨文件系统零额外空间。
     */
    @Override
    public void symlink(StorageNode node, String sourcePath, String targetPath) {
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            ensureParentDir(tgt);
            Files.deleteIfExists(tgt);
            Files.createSymbolicLink(tgt, src);
            log.info("[LocalStorageAdapter] Symlinked: {} -> {}", src, tgt);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create symlink " + src + " -> " + tgt, e);
        }
    }

    // ═══════════════════════════════════════
    //  路径解析与目录创建 — rename/copyTo/hardlink/symlink 共用
    // ═══════════════════════════════════════

    /**
     * 解析绝对路径 — 绝对路径直接返回，相对路径拼接 basePath。
     */
    private Path resolveAbsolutePath(StorageNode node, String path) {
        Path p = Path.of(path);
        if (p.isAbsolute()) return p;
        Path root = resolveBasePath(node);
        return root.resolve(path);
    }

    private void ensureParentDir(Path filePath) throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) Files.createDirectories(parent);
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

    private Path resolveBasePath(StorageNode node) {
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) {
            return Path.of(node.getBasePath());
        }
        return Path.of("/");
    }

    // ═══════════════════════════════════════
    //  连通性测试
    // ═══════════════════════════════════════

    @Override
    public ConnectionTestResult testConnection(StorageNode node) {
        Path basePath = resolveBasePath(node);
        if (!Files.exists(basePath)) {
            return ConnectionTestResult.fail("目录不存在: " + basePath);
        }
        if (!Files.isReadable(basePath)) {
            return ConnectionTestResult.fail("目录无读取权限: " + basePath);
        }
        log.info("[LocalStorageAdapter] testConnection OK: {}", basePath);
        return ConnectionTestResult.ok("连接成功，目录可访问");
    }
}
