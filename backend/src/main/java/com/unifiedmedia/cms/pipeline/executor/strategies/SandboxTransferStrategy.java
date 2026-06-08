package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 沙盒搬运策略 — 处理操作系统本地绝对路径（沙盒临时文件）。
 * <p>
 * 拦截条件：source 以 {@code /} 开头（Unix 绝对路径）或 Windows 盘符（如 {@code C:\}）。
 * <p>
 * 行为：将沙盒临时文件上传到目标存储节点，然后删除沙盒文件。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SandboxTransferStrategy implements VfsTransferStrategy {

    private final StorageAdapterRegistry adapterRegistry;

    @Override
    public boolean supports(String source) {
        if (source == null) return false;
        try {
            return SourceScheme.from(source) == SourceScheme.SANDBOX;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public VfsFile transfer(VfsSaveCommand cmd, StorageNode targetNode, String relativePath) {
        Path sandboxFile = Path.of(cmd.source());

        if (!Files.exists(sandboxFile)) {
            throw new RuntimeException("沙盒文件不存在: " + cmd.source());
        }

        StorageAdapter adapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        try {
            long fileSize = Files.size(sandboxFile);

            // 上传到目标节点
            adapter.uploadFromSandbox(targetNode, sandboxFile, relativePath);

            // 删除沙盒文件
            try {
                Files.deleteIfExists(sandboxFile);
            } catch (Exception e) {
                log.warn("[SandboxTransferStrategy] Failed to delete sandbox file: {}", sandboxFile, e);
            }

            String localPath = resolveLocalPath(targetNode, relativePath);

            log.info("[SandboxTransferStrategy] Sandbox file transferred: {} -> node {} / {}, size={}",
                    cmd.source(), targetNode.getName(), relativePath, fileSize);

            return VfsFile.builder()
                    .storageNodeId(targetNode.getId())
                    .providerType(targetNode.getProviderType())
                    .remotePath(relativePath)
                    .localPath(localPath)
                    .fileName(extractFileName(relativePath))
                    .mimeType(guessMimeType(cmd.originalFileName()))
                    .format(MediaFormat.fromExtension(cmd.originalFileName()))
                    .size(fileSize)
                    .build();

        } catch (Exception e) {
            throw new RuntimeException("沙盒文件搬运失败: " + cmd.source(), e);
        }
    }

    private String resolveLocalPath(StorageNode node, String relativePath) {
        String basePath = node.getBasePath();
        if (basePath == null || basePath.isBlank()) basePath = "/";
        return basePath.endsWith("/") ? basePath + relativePath : basePath + "/" + relativePath;
    }

    private String extractFileName(String path) {
        if (path == null) return null;
        int lastSlash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
    }

    private String guessMimeType(String fileName) {
        MediaFormat fmt = MediaFormat.fromExtension(fileName);
        return fmt.getMimeType();
    }
}
