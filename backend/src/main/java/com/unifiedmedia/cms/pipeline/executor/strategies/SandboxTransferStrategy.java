package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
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
 * 行为：将工作文件上传到目标存储节点；工作文件由 Task 资源服务在不再需要时释放。
 * 不能在单次上传后删除：同一文件可能用于多个发布目标，失败/裁决恢复也可能依赖它。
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
    public VfsFile transfer(VfsSaveCommand cmd, StorageConnection targetNode, String relativePath) {
        Path sandboxFile = Path.of(cmd.source());

        if (!Files.exists(sandboxFile)) {
            throw new RuntimeException("沙盒文件不存在: " + cmd.safeSourceDescription());
        }

        StorageAdapter adapter = adapterRegistry.getAdapter(targetNode.getProviderType());

        try {
            long fileSize = Files.size(sandboxFile);
            String contentHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(sandboxFile);
            if (contentHash == null) throw new IllegalStateException("派生产物内容身份不可验证");

            // 上传到目标节点
            String displayName=extractFileName(relativePath);
            relativePath=adapter.publishFromSandbox(targetNode, sandboxFile, relativePath);

            String localPath = resolveLocalPath(targetNode, relativePath);

            log.info("[SandboxTransferStrategy] Sandbox file transferred: {} -> node {} / {}, size={}",
                    cmd.safeSourceDescription(), targetNode.getName(), relativePath, fileSize);

            return VfsFile.builder()
                    .storageNodeId(targetNode.getId())
                    .providerType(targetNode.getProviderType())
                    .remotePath(com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(targetNode, relativePath))
                    .localPath(localPath)
                    .fileName(displayName)
                    .mimeType(guessMimeType(cmd.originalFileName()))
                    .format(MediaFormat.fromExtension(cmd.originalFileName()))
                    .size(fileSize)
                    .contentHash(contentHash)
                    .build();

        } catch (Exception e) {
            throw new RuntimeException("沙盒文件搬运失败: " + cmd.safeSourceDescription(), e);
        }
    }

    private String resolveLocalPath(StorageConnection node, String path) {
        return VfsFileUtils.resolveLocalPath(node, path);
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
