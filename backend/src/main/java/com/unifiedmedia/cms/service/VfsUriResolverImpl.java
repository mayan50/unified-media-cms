package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * VFS URI 解析器实现。
 *
 * VFS URI 格式: {providerType}://{nodeId}/{resourceAddress}
 * LOCAL 示例: local://a1b2c3d4-e5f6-7890-abcd-ef1234567890//media/covers/cover.jpg
 *
 * 职责：
 * 1. 解析 URI，提取 providerType、nodeId、relativePath
 * 2. 查库获取 StorageNode
 * 3. 按服务类型验证明确资源地址
 * 4. 返回 VfsFile 对象
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsUriResolverImpl implements VfsUriResolver {

    private final StorageNodeRepository storageNodeRepository;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry adapterRegistry;

    @Override
    public VfsFile resolve(String vfsUri) {
        if (vfsUri == null || vfsUri.isBlank()) {
            log.warn("[VfsUriResolver] URI is null or blank");
            return null;
        }

        // URI 的第一个 / 是分隔符，之后完整保留资源地址（LOCAL 包含开头的 /）。
        try {
            int schemeEnd = vfsUri.indexOf("://");
            if (schemeEnd < 0) {
                log.warn("[VfsUriResolver] Invalid resource format");
                return null;
            }

            String providerType = vfsUri.substring(0, schemeEnd);
            String afterScheme = vfsUri.substring(schemeEnd + 3);

            int pathStart = afterScheme.indexOf('/');
            if (pathStart < 0) {
                log.warn("[VfsUriResolver] Missing resource path");
                return null;
            }

            String nodeIdStr = afterScheme.substring(0, pathStart);
            String relativePath = afterScheme.substring(pathStart + 1);

            UUID nodeId = UUID.fromString(nodeIdStr);
            StorageNode node = storageNodeRepository.findById(nodeId).orElse(null);
            if (node == null) {
                log.warn("[VfsUriResolver] StorageNode not found: {}", nodeId);
                return null;
            }

            if (!providerType.equalsIgnoreCase(node.getProviderType())) return null;
            relativePath = com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(node, relativePath);
            String localPath = "LOCAL".equals(node.getProviderType()) ? relativePath : null;

            // 提取文件名
            String fileName = relativePath.contains("/")
                    ? relativePath.substring(relativePath.lastIndexOf('/') + 1)
                    : relativePath;

            // 从文件名推断格式与 MIME
            com.unifiedmedia.cms.pipeline.core.MediaFormat fmt =
                    com.unifiedmedia.cms.pipeline.core.MediaFormat.fromExtension(fileName);

            // 尝试获取文件大小（如果本地路径可访问）
            Long fileSize = null;
            try {
                java.io.File localFile = localPath == null ? null : new java.io.File(localPath);
                if (localFile != null && localFile.exists() && localFile.isFile()) {
                    fileSize = localFile.length();
                }
            } catch (Exception e) {
                log.debug("[VfsUriResolver] Cannot determine file size");
            }

            return VfsFile.builder()
                    .storageNodeId(nodeId)
                    .providerType(node.getProviderType())
                    .remotePath(relativePath)
                    .localPath(localPath)
                    .fileName(fileName)
                    .format(fmt)
                    .mimeType(fmt.getMimeType())
                    .size(fileSize)
                    .build();

        } catch (Exception e) {
            log.warn("[VfsUriResolver] 无法解析资源位置: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    @Override
    public boolean exists(String vfsUri) {
        VfsFile file = resolve(vfsUri);
        if (file == null) return false;
        StorageNode node = storageNodeRepository.findById(file.getStorageNodeId()).orElse(null);
        return node != null && adapterRegistry.getAdapter(node.getProviderType()).exists(node, file.getRemotePath());
    }

    @Override
    public String toProxyUrl(String vfsUri) {
        if (vfsUri == null) return null;
        return "/api/vfs/proxy?uri=" + URLEncoder.encode(vfsUri, StandardCharsets.UTF_8);
    }

}
