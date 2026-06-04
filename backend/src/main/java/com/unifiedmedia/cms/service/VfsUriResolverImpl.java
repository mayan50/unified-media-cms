package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/**
 * VFS URI 解析器实现。
 * 
 * VFS URI 格式: {providerType}://{nodeId}/{relativePath}
 * 示例: local://a1b2c3d4-e5f6-7890-abcd-ef1234567890/covers/cover.jpg
 * 
 * 职责：
 * 1. 解析 URI，提取 providerType、nodeId、relativePath
 * 2. 查库获取 StorageNode
 * 3. 拼接物理路径（basePath + relativePath）
 * 4. 返回 VfsFile 对象
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsUriResolverImpl implements VfsUriResolver {

    private final StorageNodeRepository storageNodeRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public VfsFile resolve(String vfsUri) {
        if (vfsUri == null || vfsUri.isBlank()) {
            log.warn("[VfsUriResolver] URI is null or blank");
            return null;
        }

        // 解析 URI: {providerType}://{nodeId}/{relativePath}
        // 示例: local://fb4e1800-ee94-4d94-9713-d0516af7601f/covers/cover.jpg
        try {
            int schemeEnd = vfsUri.indexOf("://");
            if (schemeEnd < 0) {
                log.warn("[VfsUriResolver] Invalid URI format (missing ://): {}", vfsUri);
                return null;
            }

            String providerType = vfsUri.substring(0, schemeEnd);
            String afterScheme = vfsUri.substring(schemeEnd + 3);

            int pathStart = afterScheme.indexOf('/');
            if (pathStart < 0) {
                log.warn("[VfsUriResolver] Invalid URI format (missing path): {}", vfsUri);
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

            // 拼接物理路径
            String basePath = resolveBasePath(node);
            String localPath = basePath + "/" + relativePath;

            // 提取文件名
            String fileName = relativePath.contains("/") 
                    ? relativePath.substring(relativePath.lastIndexOf('/') + 1) 
                    : relativePath;

            return VfsFile.builder()
                    .storageNodeId(nodeId)
                    .providerType(providerType)
                    .remotePath(relativePath)
                    .localPath(localPath)
                    .fileName(fileName)
                    .build();

        } catch (Exception e) {
            log.error("[VfsUriResolver] Failed to resolve URI: {}", vfsUri, e);
            return null;
        }
    }

    @Override
    public boolean exists(String vfsUri) {
        VfsFile file = resolve(vfsUri);
        if (file == null || file.getLocalPath() == null) return false;
        return new java.io.File(file.getLocalPath()).exists();
    }

    @Override
    public String toProxyUrl(String vfsUri) {
        if (vfsUri == null) return null;
        return "/api/vfs/proxy?uri=" + URLEncoder.encode(vfsUri, StandardCharsets.UTF_8);
    }

    /**
     * 解析存储节点的 basePath。
     * 优先使用一级字段，fallback 到 connectionConfig JSON。
     */
    private String resolveBasePath(StorageNode node) {
        // 优先使用一级字段
        if (node.getBasePath() != null && !node.getBasePath().isBlank()) {
            return node.getBasePath();
        }

        // Fallback: 从 connectionConfig 解析
        String config = node.getConnectionConfig();
        if (config == null || config.isBlank()) return "/";

        try {
            Map<String, Object> cfg = objectMapper.readValue(config, Map.class);
            Object bp = cfg.get("basePath");
            return bp instanceof String s ? s : "/";
        } catch (Exception e) {
            log.warn("[VfsUriResolver] Failed to parse connectionConfig for node {}", node.getId(), e);
            return "/";
        }
    }
}
