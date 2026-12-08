package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.security.resolve.ResolvedSecret;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * S3 存储适配器 — 兼容 Amazon S3 和 MinIO。
 * <p>
 * connectionConfig 格式：
 * <pre>{
 *   "endpoint": "https://s3.amazonaws.com",       // 可选，MinIO 必填
 *   "region": "us-east-1",                        // 可选，默认 us-east-1
 *   "bucket": "my-bucket",                        // 必填
 *   "accessKey": {"$secretRef":"managed:<uuid>"}, // 必填；运行时解析
 *   "secretKey": {"$secretRef":"managed:<uuid>"}  // 必填；运行时解析
 * }</pre>
 * 资源地址是桶内完整对象 key；浏览前缀不改变已有资源地址。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class S3StorageAdapter implements StorageAdapter {

    private final SecretConfigValueResolver secretConfigValueResolver;
    private final StorageCredentialPolicy storageCredentialPolicy;
    private final S3ClientFactory clientFactory;
    private final com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles;
    private final com.unifiedmedia.cms.pipeline.spi.FileContentCache fileCache;

    @Override
    public String supports() {
        // 同时支持 S3 和 MINIO（MinIO 兼容 S3 API）
        return StorageProviderType.S3.name();
    }

    @Override
    public WatchCapabilities watchCapabilities() {
        return new WatchCapabilities(
                List.of("POLL", "WEBHOOK"),
                300,
                60,
                "S3/MinIO 支持 Webhook 事件驱动，新文件上传时主动推送，无需轮询。"
                        + "当前使用轮询模式，如需更高实时性，请参考 MinIO Bucket Notification 配置文档或 AWS S3 Event Notifications 配置指南，"
                        + "配置完成后将 watchMode 切换为 WEBHOOK。",
                true,
                "https://docs.aws.amazon.com/AmazonS3/latest/userguide/NotificationHowTo.html");
    }

    /**
     * 判断是否由本适配器处理。S3 和 MINIO 类型都走此适配器。
     */
    @Override
    public boolean canHandle(String providerType) {
        return StorageProviderType.S3.name().equalsIgnoreCase(providerType)
                || StorageProviderType.MINIO.name().equalsIgnoreCase(providerType);
    }

    // ═══════════════════════════════════════
    //  S3 Client 构建
    // ═══════════════════════════════════════

    private S3Client buildClient(StorageConnection node) {
        Map<String, Object> cfg = node.getConfig();
        storageCredentialPolicy.validateCredentialField(node.getProviderType(), "accessKey");
        storageCredentialPolicy.validateCredentialField(node.getProviderType(), "secretKey");
        try (ResolvedSecret access = secretConfigValueResolver.resolveSensitiveValue(cfg.get("accessKey"))
                     .orElseThrow(() -> new IllegalStateException("S3 accessKey 未配置"));
             ResolvedSecret secret = secretConfigValueResolver.resolveSensitiveValue(cfg.get("secretKey"))
                     .orElseThrow(() -> new IllegalStateException("S3 secretKey 未配置"))) {
            byte[] accessBytes = access.copyBytes();
            byte[] secretBytes = secret.copyBytes();
            try {
                String accessKey = new String(accessBytes, StandardCharsets.UTF_8);
                String secretKey = new String(secretBytes, StandardCharsets.UTF_8);
                String endpoint = (String) cfg.get("endpoint");
                return clientFactory.create(
                        endpoint,
                        (String) cfg.getOrDefault("region", "us-east-1"),
                        accessKey,
                        secretKey);
            } finally {
                Arrays.fill(accessBytes, (byte) 0);
                Arrays.fill(secretBytes, (byte) 0);
            }
        }
    }

    private String getBucket(StorageConnection node) {
        Map<String, Object> cfg = node.getConfig();
        String bucket = (String) cfg.get("bucket");
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("S3 bucket is required in connectionConfig");
        }
        return bucket;
    }

    /**
     * targetPath 仅决定本次浏览前缀；后续读写都使用完整 key。
     * 保证返回的前缀以 / 结尾（非空时）。
     */

    // ═══════════════════════════════════════
    //  StorageAdapter 接口实现
    // ═══════════════════════════════════════

    @Override
    public ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries) {
        String bucket = getBucket(node);
        String prefix = targetPath == null || targetPath.isBlank() ? "" : StoragePaths.remote(targetPath);
        if (!prefix.isEmpty() && !prefix.endsWith("/")) prefix += "/";

        List<VfsFile> result = new ArrayList<>();
        // S3 协议没有"查总数"接口：翻页既拿条目也顺带知道规模——未截断即准数，满页截断即下限（如 1000+）。
        // 采样模式翻到够 maxEntries 即停，绝不为凑准数继续翻页。
        boolean morePages = false;
        try (S3Client s3 = buildClient(node)) {
            String continuationToken = null;
            do {
                ListObjectsV2Request.Builder req = ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(prefix)
                        .delimiter("/");      // 只列一级，用 delimiter 模拟目录

                if (continuationToken != null) {
                    req.continuationToken(continuationToken);
                }

                ListObjectsV2Response resp = s3.listObjectsV2(req.build());

                // 文件对象
                for (S3Object obj : resp.contents()) {
                    // 跳过 prefix 本身（size=0 的目录标记对象）
                    if (obj.key().equals(prefix)) continue;
                    String fileName = obj.key().substring(prefix.length());
                    if (fileName.isBlank()) continue;

                    result.add(VfsFile.builder()
                            .storageNodeId(node.getId())
                            .providerType(node.getProviderType())
                            .remotePath(obj.key())
                            .localPath(null)
                            .fileName(fileName)
                            .size(obj.size())
                            .isDirectory(false)
                            .lastModifiedTime(obj.lastModified() != null ? obj.lastModified().toEpochMilli() : null)
                            .build());
                }

                // "目录"（CommonPrefixes）
                for (CommonPrefix cp : resp.commonPrefixes()) {
                    String dirName = cp.prefix().substring(prefix.length());
                    if (dirName.isBlank()) continue;
                    // 去掉末尾斜杠
                    dirName = dirName.endsWith("/") ? dirName.substring(0, dirName.length() - 1) : dirName;

                    result.add(VfsFile.builder()
                            .storageNodeId(node.getId())
                            .providerType(node.getProviderType())
                            .remotePath(cp.prefix())
                            .localPath(null)
                            .fileName(dirName)
                            .size(0L)
                            .isDirectory(true)
                            .build());
                }

                continuationToken = resp.isTruncated() ? resp.nextContinuationToken() : null;
                morePages = continuationToken != null;
            } while (morePages && (maxEntries < 0 || result.size() < maxEntries));

        } catch (Exception e) {
            throw new IllegalStateException("无法读取对象存储目录，请检查连接与权限");
        }
        if (morePages) {
            // 没翻完就到了采样预算：只知道"至少这么多"，如实报下限，界面显示"N+"。
            return new ListingSample(List.copyOf(result), null, (long) result.size(), true);
        }
        return ListingSample.complete(result);
    }

    @Override
    public Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId) {
        String bucket = getBucket(node);
        String key = StoragePaths.resource(node, file.getRemotePath());
        StoragePaths.requireFile(node, key);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("VfsFile.remotePath (S3 key) is required");
        }

        Path localFile = null;
        try {
            try (S3Client s3 = buildClient(node)) {
                HeadObjectResponse metadata = null;
                if (fileCache.isEnabled()) {
                    try { metadata = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()); }
                    catch (software.amazon.awssdk.core.exception.SdkException ignored) { /* 无 HEAD 能力不复用缓存 */ }
                }
                String etag = metadata == null ? null : metadata.eTag();
                String version = metadata == null ? null : metadata.versionId();
                boolean versioned = version != null && !version.isBlank() && !"null".equals(version);
                boolean strong = com.unifiedmedia.cms.resources.SourceFileCacheIdentity.isStrongEtag(etag);
                var request = GetObjectRequest.builder().bucket(bucket).key(key);
                if (versioned) request.versionId(version);
                else if (strong) request.ifMatch(etag);
                GetObjectRequest downloadRequest = request.build();
                if (node.getId() != null && (versioned || strong)) {
                    var identity = com.unifiedmedia.cms.resources.SourceFileCacheIdentity.forVersion(
                            node, bucket + "/" + key, versioned ? "version:" + version : "etag:" + etag, file.getFileName());
                    localFile = fileCache.acquire(identity, destination -> {
                        try (var stream = s3.getObject(downloadRequest)) {
                            Files.copy(stream, destination, StandardCopyOption.REPLACE_EXISTING);
                        }
                    });
                } else {
                    localFile = temporaryFiles.createStagingFile();
                    try (var stream = s3.getObject(downloadRequest)) {
                        Files.copy(stream, localFile, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }

            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (Exception e) {
            temporaryFiles.releaseFile(localFile);
            throw new RuntimeException("S3 下载失败，请检查连接与路径配置");
        }
    }

    /**
     * 受限整件下载（FIX-01 复核七轮组1，宿主整理暂存共享预算下的固化输入专用）：
     * 写入前按 HEAD（及 GET 响应）的 contentLength 通过 {@code reserveBytes} 原子取得共享
     * 暂存额度；元数据缺失或实际字节超过已预留量时，在把新数据落盘之前原子核对并预留共享
     * 额度，取不到即零写盘/不写超额字节拒绝（FILE_TOO_LARGE）。恰一份登记暂存文件直接落盘
     * （不经文件缓存底本）；有强 ETag 或 versionId 时 GET 携带条件保持一致性。写入前后及
     * 流中核对 {@code cancellation}；失败（含部分写入与取消）即清理，清理未完全成功经
     * {@code cleanupDebtSink} 交回宿主登记欠账。
     */
    @Override
    public Path downloadExclusive(StorageConnection node, VfsFile file, String taskId,
            java.util.function.LongPredicate reserveBytes,
            java.util.function.Consumer<Path> cleanupDebtSink,
            Runnable cancellation) {
        String bucket = getBucket(node);
        String key = StoragePaths.resource(node, file.getRemotePath());
        StoragePaths.requireFile(node, key);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("VfsFile.remotePath (S3 key) is required");
        }
        Path localFile = null;
        RuntimeException[] cancelThrown = new RuntimeException[1];
        Runnable checkCancelled = () -> {
            if (cancellation == null) return;
            try { cancellation.run(); }
            catch (RuntimeException ex) { cancelThrown[0] = ex; throw ex; }
        };
        try {
            checkCancelled.run();
            try (S3Client s3 = buildClient(node)) {
                HeadObjectResponse metadata = null;
                try { metadata = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()); }
                catch (software.amazon.awssdk.core.exception.SdkException ignored) { /* 无 HEAD 能力时改走 GET 流内预留 */ }
                checkCancelled.run();
                String etag = metadata == null ? null : metadata.eTag();
                String version = metadata == null ? null : metadata.versionId();
                boolean versioned = version != null && !version.isBlank() && !"null".equals(version);
                boolean strong = com.unifiedmedia.cms.resources.SourceFileCacheIdentity.isStrongEtag(etag);
                Long declaredLength = metadata != null && metadata.contentLength() != null && metadata.contentLength() >= 0
                        ? metadata.contentLength() : null;
                long reserved = 0L;
                if (declaredLength != null) {
                    if (reserveBytes != null && !reserveBytes.test(declaredLength)) {
                        throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                                "S3 对象 " + declaredLength + " 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                    }
                    reserved = declaredLength;
                }
                var request = GetObjectRequest.builder().bucket(bucket).key(key);
                if (versioned) request.versionId(version);
                else if (strong) request.ifMatch(etag);
                try (var stream = s3.getObject(request.build())) {
                    Long responseLength = stream.response() != null ? stream.response().contentLength() : null;
                    if (responseLength != null && responseLength > reserved) {
                        if (reserveBytes != null && !reserveBytes.test(responseLength)) {
                            throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                    com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                                    "S3 对象 " + responseLength + " 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                        }
                        reserved = responseLength;
                    }
                    checkCancelled.run();
                    localFile = temporaryFiles.createStagingFile();
                    try (var out = Files.newOutputStream(localFile)) {
                        byte[] buffer = new byte[64 * 1024];
                        long written = 0;
                        int count;
                        while ((count = stream.read(buffer)) != -1) {
                            checkCancelled.run();
                            long nextTotal = written + count;
                            if (nextTotal > reserved) {
                                if (reserveBytes != null && !reserveBytes.test(nextTotal)) {
                                    throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                            com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                                            "S3 对象实际读取到 " + nextTotal + " 字节时无法取得整理暂存共享预算，已写入部分随失败清理；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                                }
                                reserved = nextTotal;
                            }
                            out.write(buffer, 0, count);
                            written = nextTotal;
                        }
                    }
                }
            }
            checkCancelled.run();
            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (Exception e) {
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
            throw new RuntimeException("S3 下载失败，请检查连接与路径配置");
        }
    }

    @Override
    public void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath) {
        requireWritable(node);
        String bucket = getBucket(node);
        String key = StoragePaths.resource(node, targetRemotePath);
        StoragePaths.requireFile(node, key);

        try (S3Client s3 = buildClient(node)) {
            log.debug("[S3StorageAdapter] Uploading {} → s3://{}/{}", localSandboxFile, bucket, key);
            s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).build(),
                    RequestBody.fromFile(localSandboxFile));
            log.info("[S3StorageAdapter] Uploaded to s3://{}/{}", bucket, key);
        } catch (Exception e) {
            throw new RuntimeException("Failed to upload to S3: s3://" + bucket + "/" + key, e);
        }
    }

    @Override
    public void delete(StorageConnection node, String remotePath) {
        requireWritable(node);
        String bucket = getBucket(node);
        String key = StoragePaths.resource(node, remotePath);
        StoragePaths.requireFile(node, key);

        try (S3Client s3 = buildClient(node)) {
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
            log.info("[S3StorageAdapter] Deleted s3://{}/{}", bucket, key);
        } catch (Exception e) {
            throw new RuntimeException("Failed to delete S3 object: s3://" + bucket + "/" + key, e);
        }
    }

    @Override
    public void copyTo(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        String bucket = getBucket(node);
        String srcKey = resolveKey(node, sourcePath);
        String tgtKey = resolveKey(node, targetPath);

        try (S3Client s3 = buildClient(node)) {
            s3.copyObject(CopyObjectRequest.builder()
                    .sourceBucket(bucket)
                    .sourceKey(srcKey)
                    .destinationBucket(bucket)
                    .destinationKey(tgtKey)
                    .build());
            log.info("[S3StorageAdapter] Copied s3://{}/{} → s3://{}/{}", bucket, srcKey, bucket, tgtKey);
        } catch (Exception e) {
            throw new RuntimeException("Failed to copy S3 object", e);
        }
    }

    @Override
    public boolean exists(StorageConnection node, String relativePath) {
        String bucket = getBucket(node);
        String key = resolveKey(node, relativePath);

        try (S3Client s3 = buildClient(node)) {
            s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) return false;
            throw new IllegalStateException("无法确认对象文件是否存在，请检查连接与权限");
        } catch (Exception e) {
            throw new IllegalStateException("无法确认对象文件是否存在，请检查连接与权限");
        }
    }

    @Override
    public StorageMetrics getStorageMetrics(StorageConnection node) {
        // S3 原生没有容量概念（无限），通过 ListObjectsV2 累加估算
        // 大量文件时较慢，但作为兜底实现
        String bucket = getBucket(node);
        String prefix = "";
        long totalSize = 0;
        long fileCount = 0;

        try (S3Client s3 = buildClient(node)) {
            String continuationToken = null;
            do {
                ListObjectsV2Request.Builder req = ListObjectsV2Request.builder()
                        .bucket(bucket)
                        .prefix(prefix);

                if (continuationToken != null) {
                    req.continuationToken(continuationToken);
                }

                ListObjectsV2Response resp = s3.listObjectsV2(req.build());
                for (S3Object obj : resp.contents()) {
                    totalSize += obj.size();
                    fileCount++;
                }

                continuationToken = resp.isTruncated() ? resp.nextContinuationToken() : null;
            } while (continuationToken != null && fileCount < 100000); // 安全上限
        } catch (Exception e) {
            log.error("[S3StorageAdapter] Failed to get storage metrics", e);
        }

        // S3 无容量限制，返回虚拟值（已用=实际，可用=无穷）
        return new StorageMetrics(Long.MAX_VALUE, totalSize, Long.MAX_VALUE - totalSize);
    }

    // ═══════════════════════════════════════
    //  辅助方法
    // ═══════════════════════════════════════

    // ═══════════════════════════════════════
    //  连通性测试与桶管理
    // ═══════════════════════════════════════

    @Override
    public ConnectionTestResult testConnection(StorageConnection node) {
        try (S3Client s3 = buildClient(node)) {
            String bucket = getBucket(node);
            boolean exists = s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build()) != null;
            if (exists) {
                log.info("[S3StorageAdapter] testConnection OK: bucket={}", bucket);
                return ConnectionTestResult.ok("连接成功，桶 " + bucket + " 已存在", true);
            }
            // headBucket 不抛异常就表示桶存在
            return ConnectionTestResult.ok("连接成功，桶 " + bucket + " 已存在", true);
        } catch (NoSuchBucketException e) {
            String bucket = getBucket(node);
            log.warn("[S3StorageAdapter] testConnection: bucket {} does not exist", bucket);
            return ConnectionTestResult.fail("桶 " + bucket + " 不存在，请勾选'自动创建桶'或手动创建", false);
        } catch (Exception e) {
            log.warn("[S3StorageAdapter] testConnection failed");
            return ConnectionTestResult.fail("连接失败，请检查凭据与网络配置");
        }
    }

    @Override
    public boolean ensureBucket(StorageConnection node) {
        String bucket = getBucket(node);
        try (S3Client s3 = buildClient(node)) {
            // 先检查桶是否存在
            try {
                s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
                log.info("[S3StorageAdapter] Bucket already exists: {}", bucket);
                return false; // 已存在，未新创建
            } catch (NoSuchBucketException e) {
                // 桶不存在，创建它
                s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
                log.info("[S3StorageAdapter] Bucket created: {}", bucket);
                return true; // 新创建
            }
        } catch (Exception e) {
            log.warn("[S3StorageAdapter] ensureBucket failed for bucket={}", bucket);
            throw new RuntimeException("创建桶失败，请检查凭据与存储配置");
        }
    }

    private void requireWritable(StorageConnection node) {
        if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining()))
            throw new IllegalStateException("存储节点只读或正在维护，不能修改文件");
    }

    private String resolveKey(StorageConnection node, String path) {
        StoragePaths.requireFile(node, path);
        return StoragePaths.resource(node, path);
    }
}
