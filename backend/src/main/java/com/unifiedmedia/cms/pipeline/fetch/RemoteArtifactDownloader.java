package com.unifiedmedia.cms.pipeline.fetch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.URI;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.core5.util.Timeout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/**
 * 远程资产下载器（REMOTE-01）— 下载边界集中在唯一组件：
 * <ul>
 *   <li>每一跳（首跳 + 每次重定向目标）都经 {@link RemoteArtifactFetchPolicy} 完整校验
 *       （URI 结构 + DNS/IP + 可信名单独立判定）；</li>
 *   <li>HTTP 客户端禁用自动重定向，301/302/303/307/308
 *       手工跳转（支持相对 Location），不转发任何跨主机敏感头（本实现不带认证头，
 *       只带固定 User-Agent）；</li>
 *   <li>大小上限双保险：Content-Length 已知且超限 → 读 body 前拒绝；
 *       Content-Length 缺失/虚假 → 流式复制边读边计数，超限立即中止；</li>
 *   <li>临时文件：随机名（不含 URL 任何成分），限制在应用受控目录内；
 *       成功 / 失败 / 超限 / 超时 / 重定向失败一律 finally 删除，只删本次自建文件；</li>
 *   <li>只接受最终 2xx；失败响应 body 不落盘、不回显日志；不自动重试。</li>
 * </ul>
 * <p>每跳使用固定的已核验 IP 集合建连，保持原始主机名的 TLS 证书校验，不走代理或共享连接池。
 */
@Component
public class RemoteArtifactDownloader {

    private static final Logger log = LoggerFactory.getLogger(RemoteArtifactDownloader.class);
    private static final Set<String> REDIRECT_STATUSES = Set.of("301", "302", "303", "307", "308");
    private final RemoteFetchProperties properties;
    private final RemoteArtifactFetchPolicy policy;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles;

    public RemoteArtifactDownloader(RemoteFetchProperties properties, RemoteArtifactFetchPolicy policy,
            com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles) {
        this.properties = properties;
        this.policy = policy;
        this.temporaryFiles = temporaryFiles;
    }

    /** 一次成功下载的产物（临时文件由调用方消费后删除；失败场景本组件自行清理）。 */
    public record DownloadedArtifact(Path tempFile, long sizeBytes, String detectedContentType, String finalUrl) {
        public DownloadedArtifact(Path tempFile,long sizeBytes,String detectedContentType){this(tempFile,sizeBytes,detectedContentType,null);}
        @Override public String toString(){return "DownloadedArtifact{sizeBytes="+sizeBytes+",contentType="+detectedContentType+"}";}
    }

    /**
     * 校验 → 下载（含手工重定向）→ 受控临时文件。
     * 所有失败路径（含校验、超限、超时、上传前的任何异常）都保证临时文件被删除。
     *
     * @param rawUrl 完整 URL（仅运行时使用；日志/异常一律脱敏）
     */
    public DownloadedArtifact download(String rawUrl) {
        return download(rawUrl,properties.maxBytes(),properties.requestTimeoutSeconds());
    }

    /** A source-owned public page origin, sent only on the initial image request. */
    public DownloadedArtifact downloadWithReferrer(String rawUrl, URI referrer) {
        return download(rawUrl,properties.maxBytes(),properties.requestTimeoutSeconds(),referrer);
    }

    /** Callers may tighten, never relax, the shared download limits. */
    public DownloadedArtifact download(String rawUrl,long byteLimit,int seconds) {
        return download(rawUrl,byteLimit,seconds,null);
    }

    private DownloadedArtifact download(String rawUrl,long byteLimit,int seconds,URI referrer) {
        if(byteLimit<1||seconds<1)throw new IllegalArgumentException("下载范围无效");
        long maxBytes=Math.min(byteLimit,properties.maxBytes());
        int timeout=Math.min(seconds,properties.requestTimeoutSeconds());
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(timeout);
        URI current = policy.validate(rawUrl);
        Path tempFile = null;
        try {
            for (int hop = 0; ; hop++) {
                checkDownloadBudget(deadline);
                var addresses=policy.verifiedAddresses(current).toArray(java.net.InetAddress[]::new);
                String expectedHost=RemoteFetchProperties.normalizeHost(current.getHost());
                var resolver=new org.apache.hc.client5.http.DnsResolver(){
                    @Override public java.net.InetAddress[] resolve(String host) throws java.net.UnknownHostException {
                        if(!expectedHost.equals(RemoteFetchProperties.normalizeHost(host)))throw new java.net.UnknownHostException("未核验的连接目标");
                        return addresses.clone();
                    }
                    @Override public String resolveCanonicalHostname(String host) throws java.net.UnknownHostException {
                        resolve(host);return host;
                    }
                };
                var manager=PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(resolver)
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(properties.connectTimeoutSeconds()))
                                .setSocketTimeout(Timeout.ofSeconds(timeout)).build()).build();
                try(var client=HttpClients.custom().setConnectionManager(manager).disableRedirectHandling().disableAutomaticRetries()
                        .disableCookieManagement().disableAuthCaching().disableContentCompression()
                        .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(timeout)).build()).build()) {
                var request=new HttpGet(current);request.setHeader("User-Agent","unified-media-cms-remote-fetch/1");request.setHeader("Accept","*/*");
                if(hop==0 && referrer!=null)request.setHeader("Referer",referrer.toASCIIString());
                try(var response=client.executeOpen(null,request,null)) {
                int status = response.getCode();
                if (REDIRECT_STATUSES.contains(String.valueOf(status))) {
                    request.cancel(); // Do not drain an untrusted redirect body while closing.
                    // 重定向：消费并关闭旧 body（不落盘不回显），Location 重新走完整策略
                    // hop=0 是首个请求；达到上限后不再解析、记录或跟随下一目标。
                    if (hop >= properties.maxRedirects()) {
                        throw new RemoteFetchException(RemoteFetchException.Code.TOO_MANY_REDIRECTS,
                                "重定向跳数超过上限 " + properties.maxRedirects());
                    }
                    var locationHeader=response.getFirstHeader("Location");
                    String location=locationHeader==null?null:locationHeader.getValue();
                    current = policy.validateRedirect(current.toString(), location);
                    log.info("[RemoteFetch] redirect hop={} -> {}",
                            hop + 1, RemoteArtifactFetchPolicy.safeHostPort(current));
                    continue;
                }
                if (status < 200 || status > 299) {
                    request.cancel();
                    throw new RemoteFetchException(RemoteFetchException.Code.HTTP_STATUS,
                            "远程响应状态非 2xx: " + status);
                }
                long declaredLength=response.getEntity()==null?0:response.getEntity().getContentLength();
                if (declaredLength > maxBytes) {
                    request.cancel();
                    throw new RemoteFetchException(RemoteFetchException.Code.RESPONSE_TOO_LARGE,
                            "响应超过大小上限（Content-Length）");
                }
                // body 的关闭范围覆盖临时文件创建：即使文件系统失败，也不泄漏 HTTP 连接。
                long size;
                try (InputStream body = response.getEntity()==null?InputStream.nullInputStream():response.getEntity().getContent()) {
                    try {tempFile = createTempFile();size = streamToTempFile(body, tempFile, deadline,maxBytes);}
                    finally {request.cancel();}
                }
                var contentHeader=response.getFirstHeader("Content-Type");String contentType=contentHeader==null?null:contentHeader.getValue();
                // Content-Type 由远端完全控制，不写日志；产物对象保留原值供调用方判断。
                log.info("[RemoteFetch] downloaded from {} bytes={}",
                        RemoteArtifactFetchPolicy.safeHostPort(current), size);
                return new DownloadedArtifact(tempFile, size, contentType, current.toString());
                }
                }
            }
        } catch (RemoteFetchException e) {
            deleteQuietly(tempFile);
            throw e;
        } catch (java.net.SocketTimeoutException e) {
            deleteQuietly(tempFile);
            throw new RemoteFetchException(RemoteFetchException.Code.TIMEOUT, "远程下载超时");
        } catch (java.net.ConnectException | java.net.UnknownHostException e) {
            deleteQuietly(tempFile);
            throw new RemoteFetchException(RemoteFetchException.Code.DOWNLOAD_FAILED,
                    "远程连接失败（网络或 DNS）");
        } catch (Exception e) {
            // 不把底层 message/cause 带出去 —— 可能包含完整 URL 或本机路径
            deleteQuietly(tempFile);
            throw new RemoteFetchException(RemoteFetchException.Code.DOWNLOAD_FAILED,
                    "远程下载失败（" + e.getClass().getSimpleName() + "）");
        }
    }

    /** 流式上限（边复制边计数），防御缺失或虚假的 Content-Length。 */
    private long streamToTempFile(InputStream body, Path tempFile, long deadline,long maxBytes) throws Exception {
        long total = 0;
        try (var out = Files.newOutputStream(tempFile)) {
            byte[] buffer = new byte[8192];
            int read;
            while (true) {
                checkDownloadBudget(deadline);
                read = body.read(buffer);
                checkDownloadBudget(deadline);
                if (read == -1) break;
                total += read;
                if (total > maxBytes) {
                    // Content-Length 缺失/虚假时的真实流上限 —— 立即中止
                    throw new RemoteFetchException(RemoteFetchException.Code.RESPONSE_TOO_LARGE,
                            "响应超过大小上限（流式读取）");
                }
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

    private static void checkDownloadBudget(long deadline) {
        if (Thread.currentThread().isInterrupted()) {
            throw new RemoteFetchException(RemoteFetchException.Code.DOWNLOAD_FAILED, "远程下载已中止");
        }
        if (deadline != Long.MAX_VALUE && System.nanoTime() - deadline >= 0) {
            throw new RemoteFetchException(RemoteFetchException.Code.TIMEOUT, "远程下载超时");
        }
    }

    /**
     * 随机临时文件名（不含 URL 任何成分 —— query/token/路径片段不会进入文件名），
     * 固定在受控目录内，防路径穿越。
     */
    private Path createTempFile() throws Exception {
        return temporaryFiles.createStagingFile();
    }

    /** 只删除本次调用自建的文件；不递归、不删除目录。 */
    private void deleteQuietly(Path file) {
        if (file == null) return;
        if (!temporaryFiles.releaseFile(file).complete()) log.warn("[RemoteFetch] 临时文件清理失败，保留登记待重试");
    }

    /** 供调用方在成功消费后显式删除临时文件（幂等）。 */
    public void deleteTempFile(Path tempFile) {
        deleteQuietly(tempFile);
    }

}
