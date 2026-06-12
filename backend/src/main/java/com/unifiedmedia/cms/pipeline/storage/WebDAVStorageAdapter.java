package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;

import com.github.sardine.Sardine;
import com.github.sardine.SardineFactory;
import com.github.sardine.DavResource;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;

/**
 * WebDAV 存储适配器。
 * <p>
 * connectionConfig 格式：
 * <pre>{
 *   "url": "https://dav.example.com/path",   // 必填，WebDAV 服务根 URL
 *   "username": "user",                       // 可选
 *   "password": "pass"                        // 可选
 * }</pre>
 * basePath 作为 URL 路径后缀使用（如 basePath="books/" → 所有操作在 url/books/ 下）。
 */
@Slf4j
@Component
public class WebDAVStorageAdapter implements StorageAdapter {

    private static final String SANDBOX_DIR = System.getProperty("java.io.tmpdir") + "/umcms-webdav-sandbox";

    @Override
    public String supports() {
        return StorageProviderType.WEBDAV.name();
    }

    // ═══════════════════════════════════════
    //  Sardine Client 构建
    // ═══════════════════════════════════════

    private Sardine buildClient(StorageNode node) {
        Map<String, Object> cfg = node.getConfig();
        String username = (String) cfg.get("username");
        String password = (String) cfg.get("password");
        if (username != null && !username.isBlank()) {
            return SardineFactory.begin(username, password);
        }
        return SardineFactory.begin();
    }

    /**
     * 解析 WebDAV 基础 URL。
     * url + basePath 拼接，保证以 / 结尾。
     */
    private String resolveBaseUrl(StorageNode node) {
        Map<String, Object> cfg = node.getConfig();
        String url = (String) cfg.get("url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("WebDAV url is required in connectionConfig");
        }
        String base = url;
        String pathSuffix = node.getBasePath();
        if (pathSuffix != null && !pathSuffix.isBlank() && !"/".equals(pathSuffix)) {
            if (!base.endsWith("/")) base = base + "/";
            base = base + (pathSuffix.startsWith("/") ? pathSuffix.substring(1) : pathSuffix);
        }
        if (!base.endsWith("/")) base = base + "/";
        return base;
    }

    /**
     * 解析完整的远程 URL。
     */
    private String resolveUrl(StorageNode node, String relativePath) {
        String base = resolveBaseUrl(node);
        if (relativePath == null || relativePath.isBlank() || "/".equals(relativePath)) {
            return base;
        }
        String normalized = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
        return base + normalized;
    }

    // ═══════════════════════════════════════
    //  StorageAdapter 接口实现
    // ═══════════════════════════════════════

    @Override
    public List<VfsFile> listFiles(StorageNode node, String targetPath) {
        String url = resolveUrl(node, targetPath);
        List<VfsFile> result = new ArrayList<>();

        Sardine sardine = buildClient(node);
        try {
            List<DavResource> resources = sardine.list(url, 1); // depth=1，只列一级

            for (DavResource res : resources) {
                // 跳过自身（请求的 URL 本身）
                if (res.getHref().toString().equals(url)
                        || res.getHref().toString().equals(url.substring(0, url.length() - 1))) {
                    continue;
                }

                String name = res.getName();
                if (name == null || name.isBlank()) continue;

                // 计算相对路径
                String baseUrl = resolveBaseUrl(node);
                String href = res.getHref().toString();
                String relativePath;
                if (href.startsWith(baseUrl)) {
                    relativePath = href.substring(baseUrl.length());
                } else {
                    relativePath = name;
                }

                result.add(VfsFile.builder()
                        .storageNodeId(node.getId())
                        .providerType(StorageProviderType.WEBDAV.name())
                        .remotePath(relativePath)
                        .localPath(null)
                        .fileName(name)
                        .size(res.getContentLength() != null ? res.getContentLength() : 0L)
                        .isDirectory(res.isDirectory())
                        .lastModifiedTime(res.getModified() != null ? res.getModified().getTime() : null)
                        .build());
            }
        } catch (IOException e) {
            log.error("[WebDAVStorageAdapter] Failed to list files: url={}", url, e);
        }
        return result;
    }

    @Override
    public Path downloadToSandbox(StorageNode node, VfsFile file, String taskId) {
        String url = resolveUrl(node, file.getRemotePath());

        try {
            Path sandboxDir = Path.of(SANDBOX_DIR, taskId != null ? taskId : "default");
            Files.createDirectories(sandboxDir);
            String fileName = file.getFileName() != null ? file.getFileName() : "download";
            Path localFile = sandboxDir.resolve(fileName);

            Sardine sardine = buildClient(node);
            log.debug("[WebDAVStorageAdapter] Downloading {} → {}", url, localFile);
            try (InputStream is = sardine.get(url);
                 OutputStream os = Files.newOutputStream(localFile, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                is.transferTo(os);
            }

            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (IOException e) {
            throw new RuntimeException("Failed to download WebDAV resource: " + url, e);
        }
    }

    @Override
    public void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath) {
        String url = resolveUrl(node, targetRemotePath);

        Sardine sardine = buildClient(node);
        try {
            // 确保父目录存在
            String parentUrl = url.substring(0, url.lastIndexOf('/') + 1);
            ensureDirectoryExists(sardine, parentUrl, resolveBaseUrl(node));

            log.debug("[WebDAVStorageAdapter] Uploading {} → {}", localSandboxFile, url);
            try (InputStream is = Files.newInputStream(localSandboxFile)) {
                sardine.put(url, is, "application/octet-stream");
            }
            log.info("[WebDAVStorageAdapter] Uploaded to {}", url);
        } catch (IOException e) {
            throw new RuntimeException("Failed to upload to WebDAV: " + url, e);
        }
    }

    @Override
    public void delete(StorageNode node, String remotePath) {
        String url = resolveUrl(node, remotePath);

        Sardine sardine = buildClient(node);
        try {
            sardine.delete(url);
            log.info("[WebDAVStorageAdapter] Deleted {}", url);
        } catch (IOException e) {
            throw new RuntimeException("Failed to delete WebDAV resource: " + url, e);
        }
    }

    @Override
    public void copyTo(StorageNode node, String sourcePath, String targetPath) {
        String srcUrl = resolveUrl(node, sourcePath);
        String tgtUrl = resolveUrl(node, targetPath);

        Sardine sardine = buildClient(node);
        try {
            // 确保目标父目录存在
            String parentUrl = tgtUrl.substring(0, tgtUrl.lastIndexOf('/') + 1);
            ensureDirectoryExists(sardine, parentUrl, resolveBaseUrl(node));

            sardine.copy(srcUrl, tgtUrl);
            log.info("[WebDAVStorageAdapter] Copied {} → {}", srcUrl, tgtUrl);
        } catch (IOException e) {
            throw new RuntimeException("Failed to copy WebDAV resource", e);
        }
    }

    @Override
    public boolean exists(StorageNode node, String relativePath) {
        String url = resolveUrl(node, relativePath);

        Sardine sardine = buildClient(node);
        try {
            return sardine.exists(url);
        } catch (IOException e) {
            log.error("[WebDAVStorageAdapter] Failed to check existence: {}", url, e);
            return false;
        }
    }

    @Override
    public StorageMetrics getStorageMetrics(StorageNode node) {
        // WebDAV 没有标准容量查询 API，返回未知（与 LocalStorage 异常时一致）
        log.debug("[WebDAVStorageAdapter] Storage metrics not supported for WebDAV, returning unknown");
        return new StorageMetrics(0, 0, 0);
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    /**
     * 递归确保 WebDAV 目录存在。
     * 逐级检查并创建不存在的目录。
     */
    private void ensureDirectoryExists(Sardine sardine, String dirUrl, String baseUrl) throws IOException {
        if (sardine.exists(dirUrl)) return;

        // 递归创建父目录
        String parentUrl = dirUrl.substring(0, dirUrl.lastIndexOf('/', dirUrl.length() - 2) + 1);
        if (parentUrl.length() < baseUrl.length()) {
            // 超出基础路径，不再递归
            return;
        }
        ensureDirectoryExists(sardine, parentUrl, baseUrl);

        try {
            sardine.createDirectory(dirUrl);
            log.debug("[WebDAVStorageAdapter] Created directory: {}", dirUrl);
        } catch (IOException e) {
            // 可能被并发创建，忽略
            if (!sardine.exists(dirUrl)) {
                throw e;
            }
        }
    }
}
