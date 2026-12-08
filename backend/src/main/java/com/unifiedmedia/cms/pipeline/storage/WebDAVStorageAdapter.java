package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.security.resolve.ResolvedSecret;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;

import com.github.sardine.Sardine;
import com.github.sardine.DavResource;
import com.github.sardine.impl.SardineException;

import lombok.extern.slf4j.Slf4j;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * WebDAV 存储适配器。
 * <p>
 * connectionConfig 格式：
 * <pre>{
 *   "url": "https://dav.example.com/path",   // 必填，WebDAV 服务根 URL
 *   "username": "user",                       // 可选
 *   "password": {"$secretRef":"managed:<uuid>"} // 可选；运行时解析
 * }</pre>
 * 资源地址相对于配置的 WebDAV 服务入口，不叠加节点根目录。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebDAVStorageAdapter implements StorageAdapter {

    private final SecretConfigValueResolver secretConfigValueResolver;
    private final StorageCredentialPolicy storageCredentialPolicy;
    private final WebDavClientFactory clientFactory;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles;
    private final com.unifiedmedia.cms.pipeline.spi.FileContentCache fileCache;

    @Override
    public String supports() {
        return StorageProviderType.WEBDAV.name();
    }

    @Override
    public boolean isCloudStorage() {
        return false;
    }

    @Override
    public WatchCapabilities watchCapabilities() {
        return new WatchCapabilities(
                List.of("POLL"),
                600,
                300,
                "WebDAV 仅支持轮询模式。建议间隔不低于 5 分钟以避免风控。"
                        + "如为 115 云盘等第三方服务，建议设为 30 分钟。",
                false,
                null);
    }

    @Override public boolean supportsSourceMutation(){return true;}
    @Override public SourceRevision sourceRevision(StorageConnection node,String address) {
        StoragePaths.requireFile(node,address);Sardine client=buildClient(node);
        try {
            var resources=client.list(resolveUrl(node,address),0);
            if(resources.size()!=1||resources.get(0).isDirectory())throw new IllegalArgumentException("请选择单个普通文件，不操作目录");
            String etag=resources.get(0).getEtag();
            if(etag==null||!etag.startsWith("\"")||!etag.endsWith("\"")||etag.chars().anyMatch(c->c<32||c==127))
                throw new IllegalStateException("该服务未提供可靠文件版本标识，不能安全修改原件");
            return new SourceRevision(etag);
        }catch(IOException failure){
            if (failure instanceof SardineException response && response.getStatusCode() == 404)
                throw new StorageProviderException(StorageProviderException.Code.NOT_FOUND);
            throw new IllegalStateException("文件版本无法核对，请刷新目录或检查连接");
        }
        finally{try{client.shutdown();}catch(IOException ignored){}}
    }
    @Override public void deleteSource(StorageConnection node,String address,SourceRevision expected) {
        requireWritable(node);StoragePaths.requireFile(node,address);Sardine client=buildClient(node);
        try{client.delete(resolveUrl(node,address),Map.of("If-Match",expected.identity()));}
        catch(IOException failure){throw new IllegalStateException("删除未完成，文件可能已变化或服务拒绝操作，请刷新目录");}
        finally{try{client.shutdown();}catch(IOException ignored){}}
    }
    @Override public void renameSource(StorageConnection node,String address,String destination,SourceRevision expected) {
        requireWritable(node);StoragePaths.requireFile(node,address);StoragePaths.requireFile(node,destination);Sardine client=buildClient(node);
        try{client.move(resolveUrl(node,address),resolveUrl(node,destination),false,Map.of("If-Match",expected.identity()));}
        catch(IOException failure){throw new IllegalStateException("重命名未完成，可能有同名文件、文件已变化或服务拒绝操作；未请求覆盖");}
        finally{try{client.shutdown();}catch(IOException ignored){}}
    }

    // ═══════════════════════════════════════
    //  Sardine Client 构建
    // ═══════════════════════════════════════

    private Sardine buildClient(StorageConnection node) {
        return buildClient(node,false);
    }
    private Sardine buildClient(StorageConnection node,boolean metadata) {
        Map<String, Object> cfg = node.getConfig();
        String username = (String) cfg.get("username");
        if (username != null && !username.isBlank()) {
            storageCredentialPolicy.validateCredentialField(node.getProviderType(), "password");
            try (ResolvedSecret secret = secretConfigValueResolver.resolveSensitiveValue(cfg.get("password"))
                    .orElseThrow(() -> new IllegalStateException("WebDAV 密码未配置"))) {
                byte[] bytes = secret.copyBytes();
                try {
                    String password = new String(bytes, StandardCharsets.UTF_8);
                    // Sardine/Apache HttpClient 最终要求 String；生命周期只能做到 JVM best effort。
                    return metadata?clientFactory.create(username,password,true):clientFactory.create(username,password);
                } finally {
                    Arrays.fill(bytes, (byte) 0);
                }
            }
        }
        return metadata?clientFactory.create(null,null,true):clientFactory.create(null,null);
    }

    /**
     * 解析 WebDAV 基础 URL。
     * WebDAV 服务入口，保证以 / 结尾。
     */
    private String resolveBaseUrl(StorageConnection node) {
        Map<String, Object> cfg = node.getConfig();
        String url = (String) cfg.get("url");
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("WebDAV url is required in connectionConfig");
        }
        java.net.URI uri;
        try { uri = java.net.URI.create(url); } catch (Exception e) { throw new IllegalArgumentException("WebDAV 服务地址不合法"); }
        if (!java.util.Set.of("http","https").contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
            throw new IllegalArgumentException("WebDAV 服务地址不合法");
        return url.endsWith("/") ? url : url + "/";

    }

    /**
     * 解析完整的远程 URL。
     * <p>
     * 文件地址使用未编码的服务内路径；只在 HTTP 边界编码一次。
     * 百分号、加号和中文均作为文件名字符处理，不猜测它们是否已编码。
     */
    private String resolveUrl(StorageConnection node, String relativePath) {
        String base = resolveBaseUrl(node);
        if (relativePath == null || relativePath.isBlank() || "/".equals(relativePath)) {
            return base;
        }
        String path = StoragePaths.remote(relativePath);
        try {
            return base + new java.net.URI(null, null, path, null).getRawPath();
        } catch (java.net.URISyntaxException e) { throw new IllegalArgumentException("WebDAV 文件路径不合法"); }

    }

    // ═══════════════════════════════════════
    //  StorageAdapter 接口实现
    // ═══════════════════════════════════════

    @Override
    public ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries) {
        if (targetPath == null || targetPath.isBlank()) targetPath = "/";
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
                String relativePath = resolveRelativePath(href, baseUrl);

                if (StoragePaths.remote(targetPath).equals(relativePath)) continue;
                // FIX-01 复核四轮：部分 WebDAV 服务不回 getcontentlength——Sardine
                // 此时给 -1。负值不得进入 VfsFile.size（下游把「未知」当「已知 -1
                // 字节」：预算按 -1 计入把可用额度越推越大、下载前预检恒通过）。
                // 边界转 null＝未知大小走正常路径；显式 0 保留＝正常零字节文件。
                Long contentLength=res.getContentLength();
                result.add(VfsFile.builder()
                        .storageNodeId(node.getId())
                        .providerType(StorageProviderType.WEBDAV.name())
                        .remotePath("/" + relativePath)
                        .localPath(null)
                        .fileName(name)
                        .size(contentLength!=null&&contentLength>=0?contentLength:null)
                        .isDirectory(res.isDirectory())
                        .lastModifiedTime(res.getModified() != null ? res.getModified().getTime() : null)
                        .build());
            }
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 WebDAV 目录，请检查连接与权限");
        } finally {
            try { sardine.shutdown(); } catch (IOException ignored) { }
        }
        // PROPFIND depth-1 一次往返即全量，总数免费已知；超预算只截断条目，不追加请求。
        if (maxEntries < 0) return ListingSample.complete(result);
        boolean truncated = result.size() > maxEntries;
        var visible = truncated ? List.copyOf(result.subList(0, (int) Math.min(maxEntries, result.size()))) : List.copyOf(result);
        return new ListingSample(visible, (long) result.size(), null, truncated);
    }

    @Override
    public Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId) {
        String url = resolveUrl(node, file.getRemotePath());
        Path localFile = null;
        Sardine sardine = null;
        try {
            sardine = buildClient(node);
            Sardine downloadClient = sardine;
            String etag = fileCache.isEnabled() ? currentStrongEtag(sardine, url) : null;
            if (etag != null && node.getId() != null) {
                var identity = com.unifiedmedia.cms.resources.SourceFileCacheIdentity.forVersion(
                        node, file.getRemotePath(), etag, file.getFileName());
                localFile = fileCache.acquire(identity, destination -> {
                    // 版本在查验和 GET 之间变动时拒绝，不能把新内容标为旧版本。
                    try (InputStream is = downloadClient.get(url, Map.of("If-Match", etag))) {
                        Files.copy(is, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                });
            } else {
                localFile = temporaryFiles.createStagingFile();
                try (InputStream is = sardine.get(url)) {
                    Files.copy(is, localFile, StandardCopyOption.REPLACE_EXISTING);
                }
            }

            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (Exception e) {
            temporaryFiles.releaseFile(localFile);
            throw new RuntimeException("WebDAV 下载失败，请检查连接与路径配置");
        } finally {
            if (sardine != null) {
                try { sardine.shutdown(); } catch (IOException e) { log.warn("WebDAV 下载客户端释放失败"); }
            }
        }
    }

    /** 元数据不支持或没有强 ETag 就普通下载；不能从旧扫描时间猜版本。 */
    private String currentStrongEtag(Sardine sardine, String url) {
        try {
            List<DavResource> resources = sardine.list(url, 0);
            if (resources != null && resources.size() == 1 && !resources.get(0).isDirectory()) {
                String etag = resources.get(0).getEtag();
                if (com.unifiedmedia.cms.resources.SourceFileCacheIdentity.isStrongEtag(etag)) return etag;
            }
        } catch (IOException ignored) { /* 普通 GET 仍独立验证访问权限 */ }
        return null;
    }

    /**
     * 受限整件下载（FIX-01 复核六轮组2，宿主整理暂存共享预算下的固化输入专用）：
     * 写入前按 PROPFIND 的 content-length 通过 {@code reserveBytes} 原子取得共享暂存额度
     * （取不到即零 GET、零写盘拒绝）；元数据缺失或实际字节超过已预留量时，在把新数据写入
     * 磁盘之前原子核对并预留共享额度，拒绝时绝不落盘超额字节。
     * 恰一份登记暂存文件直接落盘（受限路径不经文件缓存）；有强 ETag 时 GET 带 If-Match。
     * 写入前后及流中核对 {@code cancellation}；失败（含部分写入与取消）即尝试清理，
     * 清理未完全成功经 {@code cleanupDebtSink} 交回宿主登记欠账。
     */
    @Override
    public Path downloadExclusive(StorageConnection node, VfsFile file, String taskId,
            java.util.function.LongPredicate reserveBytes,
            java.util.function.Consumer<Path> cleanupDebtSink,
            Runnable cancellation) {
        String url = resolveUrl(node, file.getRemotePath());
        Path localFile = null;
        Sardine sardine = null;
        RuntimeException[] cancelThrown = new RuntimeException[1];
        Runnable checkCancelled = () -> {
            if (cancellation == null) return;
            try { cancellation.run(); }
            catch (RuntimeException ex) { cancelThrown[0] = ex; throw ex; }
        };
        try {
            checkCancelled.run();
            sardine = buildClient(node);
            String etag = null;
            Long declaredLength = null;
            try {
                List<DavResource> resources = sardine.list(url, 0);
                if (resources != null && resources.size() == 1 && !resources.get(0).isDirectory()) {
                    String candidate = resources.get(0).getEtag();
                    if (com.unifiedmedia.cms.resources.SourceFileCacheIdentity.isStrongEtag(candidate)) etag = candidate;
                    Long length = resources.get(0).getContentLength();
                    if (length != null && length >= 0) declaredLength = length;
                }
            } catch (IOException ignored) { /* 普通 GET 仍独立验证访问权限 */ }
            checkCancelled.run();
            long reserved = 0L;
            if (declaredLength != null) {
                if (reserveBytes != null && !reserveBytes.test(declaredLength))
                    throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                            com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                            "WebDAV 文件 " + declaredLength + " 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                reserved = declaredLength;
            }
            localFile = temporaryFiles.createStagingFile();
            try (InputStream is = etag != null ? sardine.get(url, Map.of("If-Match", etag)) : sardine.get(url);
                 OutputStream out = Files.newOutputStream(localFile)) {
                byte[] buffer = new byte[64 * 1024];
                long written = 0;
                int count;
                while ((count = is.read(buffer)) != -1) {
                    checkCancelled.run();
                    long nextTotal = written + count;
                    // 元数据缺失或实际大于声明量：落盘前原子取得共享额度，取不到即拒（不写超额字节）。
                    if (nextTotal > reserved) {
                        if (reserveBytes != null && !reserveBytes.test(nextTotal))
                            throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                    com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                                    "WebDAV 文件实际读取到 " + nextTotal + " 字节时无法取得整理暂存共享预算，已写入部分随失败清理；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                        reserved = nextTotal;
                    }
                    out.write(buffer, 0, count);
                    written = nextTotal;
                }
            }
            checkCancelled.run();
            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (Exception e) {
            // 失败即清理是硬契约：无论欠账上报器是否在场都先尝试清理；
            // 未完全清理或清理自身故障、且上报器在场时才登记欠账。
            if (localFile != null) {
                try {
                    if (!temporaryFiles.releaseFile(localFile).complete() && cleanupDebtSink != null)
                        cleanupDebtSink.accept(localFile);
                } catch (Exception cleanupFailure) {
                    if (cleanupDebtSink != null) cleanupDebtSink.accept(localFile);
                }
            }
            if (cancelThrown[0] != null && e == cancelThrown[0]) throw cancelThrown[0];
            if (e instanceof com.unifiedmedia.cms.pipeline.run.PipelineCancellationException cancelled) throw cancelled;
            if (e instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
            if (e instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException provider) throw provider;
            throw new RuntimeException("WebDAV 下载失败，请检查连接与路径配置");
        } finally {
            if (sardine != null) {
                try { sardine.shutdown(); } catch (IOException e) { log.warn("WebDAV 下载客户端释放失败"); }
            }
        }
    }

    @Override
    public void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath) {
        requireWritable(node);
        StoragePaths.requireFile(node, targetRemotePath);
        String url = resolveUrl(node, targetRemotePath);

        Sardine sardine = buildClient(node);
        try {
            // 确保父目录存在
            String parentUrl = url.substring(0, url.lastIndexOf('/') + 1);
            ensureDirectoryExists(sardine, parentUrl, resolveBaseUrl(node));

            log.debug("[WebDAVStorageAdapter] Uploading {} → endpoint={}", localSandboxFile, safeEndpoint(url));
            try (InputStream is = Files.newInputStream(localSandboxFile)) {
                sardine.put(url, is, "application/octet-stream");
            }
            log.info("[WebDAVStorageAdapter] Upload completed: endpoint={}", safeEndpoint(url));
        } catch (IOException e) {
            throw new RuntimeException("WebDAV 上传失败，请检查连接与路径配置");
        }
    }

    @Override
    public void delete(StorageConnection node, String remotePath) {
        requireWritable(node);
        StoragePaths.requireFile(node, remotePath);
        String url = resolveUrl(node, remotePath);

        Sardine sardine = buildClient(node);
        try {
            sardine.delete(url);
            log.info("[WebDAVStorageAdapter] Deleted resource: endpoint={}", safeEndpoint(url));
        } catch (IOException e) {
            throw new RuntimeException("WebDAV 删除失败，请检查连接与路径配置");
        }
    }

    @Override
    public void copyTo(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        StoragePaths.requireFile(node, sourcePath);
        StoragePaths.requireFile(node, targetPath);
        String srcUrl = resolveUrl(node, sourcePath);
        String tgtUrl = resolveUrl(node, targetPath);

        Sardine sardine = buildClient(node);
        try {
            // 确保目标父目录存在
            String parentUrl = tgtUrl.substring(0, tgtUrl.lastIndexOf('/') + 1);
            ensureDirectoryExists(sardine, parentUrl, resolveBaseUrl(node));

            sardine.copy(srcUrl, tgtUrl);
            log.info("[WebDAVStorageAdapter] Copied resource: endpoint={}", safeEndpoint(tgtUrl));
        } catch (IOException e) {
            throw new IllegalStateException("WebDAV 复制失败，请检查连接与权限");
        }
    }

    @Override
    public void rename(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        StoragePaths.requireFile(node, sourcePath);
        StoragePaths.requireFile(node, targetPath);
        String sourceUrl = resolveUrl(node, sourcePath);
        String targetUrl = resolveUrl(node, targetPath);
        if (sourceUrl.equals(targetUrl)) return;
        Sardine sardine = buildClient(node);
        try {
            ensureDirectoryExists(sardine, targetUrl.substring(0, targetUrl.lastIndexOf('/') + 1), resolveBaseUrl(node));
            sardine.move(sourceUrl, targetUrl);
        } catch (IOException e) {
            throw new IllegalStateException("WebDAV 移动失败，请检查连接与权限");
        }
    }

    @Override
    public boolean exists(StorageConnection node, String relativePath) {
        StoragePaths.requireFile(node, relativePath);
        String url = resolveUrl(node, relativePath);

        Sardine sardine = buildClient(node);
        try {
            return sardine.exists(url);
        } catch (IOException e) {
            throw new IllegalStateException("无法确认 WebDAV 文件是否存在，请检查连接与权限");
        }
    }

    @Override
    public StorageMetrics getStorageMetrics(StorageConnection node) {
        return getStorageMetrics(node,"/");
    }

    @Override public StorageMetrics getStorageMetrics(StorageConnection node,String directory) {
        Sardine client=buildClient(node,true);
        try {
            var quota=client.getQuota(resolveUrl(node,directory));
            long available=quota.getQuotaAvailableBytes(),used=quota.getQuotaUsedBytes();
            // Sardine substitutes Long.MAX_VALUE when quota-available-bytes is absent.
            if(available==Long.MAX_VALUE)return new StorageMetrics(-1,used>0?used:-1,-1);
            long total=available>=0&&used>=0?Math.addExact(available,used):-1;
            return new StorageMetrics(total,used,available);
        }catch(com.github.sardine.impl.SardineException response){
            if(Set.of(405,501).contains(response.getStatusCode()))return new StorageMetrics(-1,-1,-1);
            throw new IllegalStateException("容量查询失败，请检查连接和权限");
        }catch(IOException|ArithmeticException failed){throw new IllegalStateException("容量查询失败，请检查连接和权限");}
        finally{try{client.shutdown();}catch(IOException ignored){}}
    }

    /** 目录浏览器「新建文件夹」：复用写入路径的逐级 MKCOL 逻辑，幂等（已存在即成功）。 */
    @Override public void createDirectory(StorageConnection node,String directory) {
        requireWritable(node);
        Sardine client=buildClient(node,true);
        try{ensureDirectoryExists(client,resolveUrl(node,directory),resolveBaseUrl(node));}
        catch(IOException failure){throw new IllegalStateException("目录未能创建，请检查连接和权限",failure);}
        finally{try{client.shutdown();}catch(IOException ignored){}}
    }

    private void requireWritable(StorageConnection node) {
        if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining()))
            throw new IllegalStateException("存储节点只读或正在维护，不能修改文件");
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
    private String resolveRelativePath(String href, String baseUrl) {
        try {
            java.net.URI base = java.net.URI.create(baseUrl);
            java.net.URI location = base.resolve(java.net.URI.create(href));
            if (!base.getScheme().equalsIgnoreCase(location.getScheme())
                    || !base.getRawAuthority().equalsIgnoreCase(location.getRawAuthority())
                    || location.getUserInfo() != null || location.getQuery() != null || location.getFragment() != null)
                throw new IllegalArgumentException();
            // URI.getPath() decodes percent encoding, but preserves literal '+' unlike URLDecoder.
            String prefix = base.getPath();
            String path = location.getPath();
            if (!path.startsWith(prefix)) throw new IllegalArgumentException();
            return StoragePaths.remote("/" + path.substring(prefix.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("WebDAV 返回的文件位置不属于配置的服务入口");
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
            log.debug("[WebDAVStorageAdapter] Created directory: endpoint={}", safeEndpoint(dirUrl));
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
    public ConnectionTestResult testConnection(StorageConnection node) {
        try {
            Sardine sardine = buildClient(node);
            String baseUrl = resolveBaseUrl(node);
            // 确保 URL 以 / 结尾
            if (!baseUrl.endsWith("/")) baseUrl = baseUrl + "/";

            // 方式一：尝试 exists
            try {
                boolean exists = sardine.exists(baseUrl);
                if (exists) {
                    log.info("[WebDAVStorageAdapter] testConnection OK: endpoint={}", safeEndpoint(baseUrl));
                    return ConnectionTestResult.ok("连接成功，路径可访问");
                }
            } catch (Exception ignored) {
                // exists 失败，尝试方式二
            }

            // 方式二：尝试 listFiles（某些 WebDAV 服务器不支持 HEAD/PROPFIND 根路径）
            try {
                List<DavResource> resources = sardine.list(baseUrl);
                log.info("[WebDAVStorageAdapter] testConnection OK (via list): endpoint={}", safeEndpoint(baseUrl));
                return ConnectionTestResult.ok("连接成功，路径可访问（" + resources.size() + " 个资源）");
            } catch (Exception e) {
                log.warn("[WebDAVStorageAdapter] testConnection failed: endpoint={}", safeEndpoint(baseUrl));
                return ConnectionTestResult.fail("连接失败，请检查凭据与网络配置");
            }
        } catch (Exception e) {
            log.warn("[WebDAVStorageAdapter] testConnection failed (config error)");
            return ConnectionTestResult.fail("配置错误，请检查 WebDAV 地址与凭据");
        }
    }

    private static String safeEndpoint(String raw) {
        if (raw == null || raw.isBlank()) return "<invalid-endpoint>";
        try {
            URI uri = URI.create(raw);
            if (uri.getScheme() == null || uri.getHost() == null) return "<invalid-endpoint>";
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port >= 0 ? ":" + port : "");
        } catch (IllegalArgumentException e) {
            return "<invalid-endpoint>";
        }
    }

}
