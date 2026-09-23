package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.RequiredArgsConstructor;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.extern.slf4j.Slf4j;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.stereotype.Component;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

import java.io.*;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.nio.file.Files;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.nio.file.Path;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

/**
 * VfsManager 门面实现 — Node 读取已有 VFS 文件的唯一入口。
 * <p>
 * 内部组合 VfsUriResolver 和 StorageAdapter，对 Node 屏蔽底层细节。
 * 零拷贝优化由 VfsTransferStrategy 内部黑盒处理，不经过本实现。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VfsManagerImpl implements VfsManager {

    private final VfsUriResolverImpl uriResolver;
    private final StorageAdapterRegistry adapterRegistry;
    private final StorageNodeRepository storageNodeRepository;

    /** 复用 HttpClient 实例（线程安全，避免每次请求都新建） */
    private static final java.net.http.HttpClient SHARED_HTTP_CLIENT = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(30))
            .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
            .build();

    @Override
    public InputStream getAsStream(String sourceUri) {
        SourceScheme scheme = SourceScheme.from(sourceUri);
        switch (scheme) {
            case HTTP -> { return openHttpStream(sourceUri); }
            case VFS -> { return openVfsStream(sourceUri); }
            default -> throw new IllegalArgumentException("VfsManager 不支持协议: " + scheme);
        }
    }

    @Override
    public File downloadToSandbox(String sourceUri, TaskContext ctx) {
        SourceScheme scheme = SourceScheme.from(sourceUri);
        switch (scheme) {
            case HTTP -> { return downloadHttpToSandbox(sourceUri, ctx); }
            case VFS -> { return downloadVfsToSandbox(sourceUri, ctx); }
            default -> throw new IllegalArgumentException("VfsManager 不支持协议: " + scheme);
        }
    }

    // ═══════════════════════════════════════
    //  VFS URI 处理
    // ═══════════════════════════════════════

    private InputStream openVfsStream(String vfsUri) {
        VfsFile file = uriResolver.resolve(vfsUri);
        if (file == null) {
            throw new RuntimeException("无法解析 VFS URI: " + vfsUri);
        }

        // 本地文件：直接打开流
        if (StorageProviderType.LOCAL.name().equals(file.getProviderType()) && file.getLocalPath() != null) {
            try {
                return Files.newInputStream(Path.of(file.getLocalPath()));
            } catch (IOException e) {
                throw new RuntimeException("无法读取本地文件: " + file.getLocalPath(), e);
            }
        }

        // 远端文件：下载到沙盒后返回流
        StorageNode node = storageNodeRepository.findById(file.getStorageNodeId())
                .orElseThrow(() -> new RuntimeException("存储节点不存在: " + file.getStorageNodeId()));
        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        Path localPath = adapter.downloadToSandbox(node, file, "vfs-read");
        try {
            return Files.newInputStream(localPath);
        } catch (IOException e) {
            throw new RuntimeException("无法读取下载的文件: " + localPath, e);
        }
    }

    private File downloadVfsToSandbox(String vfsUri, TaskContext ctx) {
        VfsFile file = uriResolver.resolve(vfsUri);
        if (file == null) {
            throw new RuntimeException("无法解析 VFS URI: " + vfsUri);
        }

        // 本地文件：直接返回物理路径（零拷贝）
        if (StorageProviderType.LOCAL.name().equals(file.getProviderType()) && file.getLocalPath() != null) {
            return new File(file.getLocalPath());
        }

        // 远端文件：下载到沙盒
        StorageNode node = storageNodeRepository.findById(file.getStorageNodeId())
                .orElseThrow(() -> new RuntimeException("存储节点不存在: " + file.getStorageNodeId()));
        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        Path localPath = adapter.downloadToSandbox(node, file, ctx.getTaskId().toString());

        // 复制到 Task 的沙盒目录（确保 finally 块能统一清理）
        File sandboxFile = ctx.createSandboxFile(file.getFileName());
        try {
            Files.copy(localPath, sandboxFile.toPath());
            // 只删除沙盒目录下的临时文件，不删除用户源文件
            if (localPath.toString().startsWith("/tmp/unified-media-cms/")) {
                Files.deleteIfExists(localPath);
            }
        } catch (IOException e) {
            throw new RuntimeException("沙盒文件复制失败", e);
        }

        return sandboxFile;
    }

    // ═══════════════════════════════════════
    //  HTTP 处理
    // ═══════════════════════════════════════

    private InputStream openHttpStream(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(java.time.Duration.ofMinutes(10))
                    .GET()
                    .build();
            java.net.http.HttpResponse<InputStream> response = SHARED_HTTP_CLIENT.send(
                    request, java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 400) {
                throw new RuntimeException("HTTP 请求失败: " + response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw new RuntimeException("HTTP 流打开失败: " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("HTTP 请求被中断: " + url, e);
        }
    }

    private File downloadHttpToSandbox(String url, TaskContext ctx) {
        try (InputStream is = openHttpStream(url)) {
            String fileName = extractFileName(url);
            if (fileName == null || fileName.isBlank()) {
                fileName = "download_" + System.currentTimeMillis();
            }
            File sandboxFile = ctx.createSandboxFile(fileName);
            Files.copy(is, sandboxFile.toPath());
            return sandboxFile;
        } catch (IOException e) {
            throw new RuntimeException("HTTP 下载到沙盒失败: " + url, e);
        }
    }

    // ═══════════════════════════════════════
    //  工具方法
    // ═══════════════════════════════════════

    private String extractFileName(String url) {
        if (url == null) return null;
        // 去掉 query string
        String path = url.contains("?") ? url.substring(0, url.indexOf('?')) : url;
        int lastSlash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
    }
}
