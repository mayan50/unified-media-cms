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
     * <p>
     * 对 relativePath 先做 URL 解码（防止双重编码），再逐段 URLEncoder 编码。
     * WebDAV 服务器（Apache）要求路径全部 percent-encoded，否则 404。
     * 同时确保全角空格（U+3000）等非法 URI 字符不会导致 Apache HttpClient 抛 URISyntaxException。
     */
    private String resolveUrl(StorageNode node, String relativePath) {
        String base = resolveBaseUrl(node);
        if (relativePath == null || relativePath.isBlank() || "/".equals(relativePath)) {
            return base;
        }
        // URL 解码：防止双重编码（数据库存了 %E8%93%9D → 解码为 蓝）
        String decoded;
        try {
            decoded = java.net.URLDecoder.decode(relativePath, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            decoded = relativePath; // 解码失败就用原值
        }
        String normalized = decoded.startsWith("/") ? decoded.substring(1) : decoded;

        // 逐段 URL 编码：保持 / 分隔符，对每段路径做 percent-encoding
        // 解决全角空格（U+3000）等非法 URI 字符导致 Sardine/HttpClient 报错
        String encodedPath = encodePathSegments(normalized);

        return base + encodedPath;
    }

    /**
     * 对路径逐段编码 — 保留 / 分隔符，对每段做 URLEncoder 编码。
     * <p>
     * WebDAV 服务器（Apache）要求路径中所有非 ASCII 字符都 percent-encoded。
     * 例如 "蓝汐/梦里花开　作者：蓝汐.txt" 会变成
     * "%E8%93%9D%E6%B1%90/%E6%A2%A6%E9%87%8C%E8%8A%B1%E5%BC%80%E3%80%80%E4%BD%9C%E8%80%85%EF%BC%9A%E8%93%9D%E6%B1%90.txt"
     */
    private String encodePathSegments(String path) {
        if (path == null || path.isEmpty()) return path;
        String[] segments = path.split("/", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) sb.append('/');
            String seg = segments[i];
            if (seg.isEmpty()) continue;
            // 逐字符编码：只编码不合法的 URI 字符
            sb.append(encodeUriSegment(seg));
        }
        return sb.toString();
    }

    /**
     * 对 URI 路径段做百分号编码。
     * <p>
     * WebDAV 服务器（Apache）要求路径中的所有非 ASCII 字符和特殊字符
     * 都必须 percent-encoded（包括中文、全角空格等）。
     * 同时，全角空格（U+3000）和全角冒号（U+FF1A）等字符在
     * java.net.URI 的严格模式（URI.create）中是非法的，
     * Apache HttpClient 的 HttpGet 构造函数会直接抛 URISyntaxException。
     * <p>
     * 因此，对所有路径段统一使用 URLEncoder 编码，
     * 确保传给 Sardine 的 URL 是合法的 percent-encoded 形式。
     */
    private String encodeUriSegment(String segment) {
        try {
            String encoded = java.net.URLEncoder.encode(segment, java.nio.charset.StandardCharsets.UTF_8);
            // URLEncoder 把空格编码为 +，但 URI 规范应为 %20
            encoded = encoded.replace("+", "%20");
            return encoded;
        } catch (Exception e) {
            log.warn("[WebDAVStorageAdapter] Failed to encode URI segment: {}", segment);
            return segment;
        }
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

                // 计算相对路径 — href 可能是完整 URL 或服务器相对路径，
                // 且编码形式可能不同（大小写 %E8 vs %e8、URL编码 vs Unicode）
                String baseUrl = resolveBaseUrl(node);
                String href = res.getHref().toString();
                String relativePath = resolveRelativePath(href, baseUrl, name);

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
     * 从 WebDAV href 计算相对于 baseUrl 的路径。
     * <p>
     * href 可能是以下形式：
     * 1. 完整 URL: "https://webdav.example.com/books/蓝汐/file.txt"
     * 2. 服务器相对路径: "/books/蓝汐/file.txt"
     * 3. URL 编码（大小写不一）: "/books/%e8%93%9d%e6%b1%90/file.txt"
     *
     * 统一 URL 解码后再比较，确保编码差异不影响路径提取。
     */
    private String resolveRelativePath(String href, String baseUrl, String fallbackName) {
        // 提取 baseUrl 的路径部分（用于服务器相对路径的匹配）
        String basePathPrefix;
        try {
            java.net.URI baseUri = new java.net.URI(baseUrl);
            basePathPrefix = baseUri.getPath(); // e.g., "/book/unfinished/"
        } catch (Exception e) {
            basePathPrefix = baseUrl;
        }

        // 统一解码 href 和两种前缀形式
        String decodedHref = urlDecode(href);
        String decodedBaseUrl = urlDecode(baseUrl);
        String decodedBasePathPrefix = urlDecode(basePathPrefix);

        // 优先尝试完整 URL 匹配
        if (decodedHref.startsWith(decodedBaseUrl)) {
            return decodedHref.substring(decodedBaseUrl.length());
        }
        // 其次尝试服务器相对路径匹配
        if (decodedHref.startsWith(decodedBasePathPrefix)) {
            return decodedHref.substring(decodedBasePathPrefix.length());
        }
        // 最后：原始 href 可能以 URL 形式匹配（未解码）
        if (href.startsWith(baseUrl)) {
            String raw = href.substring(baseUrl.length());
            return urlDecode(raw);
        }
        if (href.startsWith(basePathPrefix)) {
            String raw = href.substring(basePathPrefix.length());
            return urlDecode(raw);
        }

        // 都匹配不上，记录警告并使用 name 作为兜底
        log.warn("[WebDAV] Cannot extract relativePath from href. href={}, baseUrl={}, basePathPrefix={}, using name={}",
                href, baseUrl, basePathPrefix, fallbackName);
        return fallbackName;
    }

    private String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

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

    // ═══════════════════════════════════════
    //  连通性测试
    // ═══════════════════════════════════════

    @Override
    public ConnectionTestResult testConnection(StorageNode node) {
        try {
            Sardine sardine = buildClient(node);
            String baseUrl = resolveBaseUrl(node);
            // 确保 URL 以 / 结尾
            if (!baseUrl.endsWith("/")) baseUrl = baseUrl + "/";

            // 方式一：尝试 exists
            try {
                boolean exists = sardine.exists(baseUrl);
                if (exists) {
                    log.info("[WebDAVStorageAdapter] testConnection OK: {}", baseUrl);
                    return ConnectionTestResult.ok("连接成功，路径可访问");
                }
            } catch (Exception ignored) {
                // exists 失败，尝试方式二
            }

            // 方式二：尝试 listFiles（某些 WebDAV 服务器不支持 HEAD/PROPFIND 根路径）
            try {
                List<DavResource> resources = sardine.list(baseUrl);
                log.info("[WebDAVStorageAdapter] testConnection OK (via list): {}", baseUrl);
                return ConnectionTestResult.ok("连接成功，路径可访问（" + resources.size() + " 个资源）");
            } catch (Exception e) {
                log.error("[WebDAVStorageAdapter] testConnection failed for {}", baseUrl, e);
                return ConnectionTestResult.fail("连接失败: " + e.getMessage());
            }
        } catch (Exception e) {
            log.error("[WebDAVStorageAdapter] testConnection failed (config error)", e);
            return ConnectionTestResult.fail("配置错误: " + e.getMessage());
        }
    }
}
