package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;

import java.io.IOException;
import java.net.URI;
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
 *   "accessKey": "xxx",                           // 必填
 *   "secretKey": "xxx"                            // 必填
 * }</pre>
 * basePath 作为 S3 的 key 前缀使用（如 "books/" → 所有操作在 books/ 下）。
 */
@Slf4j
@Component
public class S3StorageAdapter implements StorageAdapter {

    private static final String SANDBOX_DIR = System.getProperty("java.io.tmpdir") + "/umcms-s3-sandbox";

    @Override
    public String supports() {
        // 同时支持 S3 和 MINIO（MinIO 兼容 S3 API）
        return StorageProviderType.S3.name();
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

    private S3Client buildClient(StorageNode node) {
        Map<String, Object> cfg = node.getConfig();
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of((String) cfg.getOrDefault("region", "us-east-1")))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(
                                (String) cfg.getOrDefault("accessKey", ""),
                                (String) cfg.getOrDefault("secretKey", "")
                        )
                ));

        String endpoint = (String) cfg.get("endpoint");
        if (endpoint != null && !endpoint.isBlank()) {
            // MinIO 或其他 S3 兼容服务需要指定 endpoint + pathStyleAccess
            builder.endpointOverride(URI.create(endpoint))
                    .forcePathStyle(true);
        }
        return builder.build();
    }

    private String getBucket(StorageNode node) {
        Map<String, Object> cfg = node.getConfig();
        String bucket = (String) cfg.get("bucket");
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("S3 bucket is required in connectionConfig");
        }
        return bucket;
    }

    /**
     * basePath 作为 S3 key 前缀。例如 basePath="books/" → 列出 books/ 下的对象。
     * 保证返回的前缀以 / 结尾（非空时）。
     */
    private String resolvePrefix(StorageNode node) {
        String base = node.getBasePath();
        if (base == null || base.isBlank() || "/".equals(base)) return "";
        return base.endsWith("/") ? base : base + "/";
    }

    // ═══════════════════════════════════════
    //  StorageAdapter 接口实现
    // ═══════════════════════════════════════

    @Override
    public List<VfsFile> listFiles(StorageNode node, String targetPath) {
        String bucket = getBucket(node);
        String prefix = resolvePrefix(node);
        if (targetPath != null && !targetPath.isBlank() && !"/".equals(targetPath)) {
            prefix = prefix + (targetPath.startsWith("/") ? targetPath.substring(1) : targetPath);
            if (!prefix.endsWith("/")) prefix = prefix + "/";
        }

        List<VfsFile> result = new ArrayList<>();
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
            } while (continuationToken != null);

        } catch (Exception e) {
            log.error("[S3StorageAdapter] Failed to list files: bucket={}, prefix={}", bucket, prefix, e);
        }
        return result;
    }

    @Override
    public Path downloadToSandbox(StorageNode node, VfsFile file, String taskId) {
        String bucket = getBucket(node);
        String key = file.getRemotePath();
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("VfsFile.remotePath (S3 key) is required");
        }

        try {
            Path sandboxDir = Path.of(SANDBOX_DIR, taskId != null ? taskId : "default");
            Files.createDirectories(sandboxDir);
            Path localFile = sandboxDir.resolve(file.getFileName() != null ? file.getFileName() : key.replace("/", "_"));

            try (S3Client s3 = buildClient(node)) {
                log.debug("[S3StorageAdapter] Downloading s3://{}/{} → {}", bucket, key, localFile);
                try (var stream = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build())) {
                    Files.copy(stream, localFile, StandardCopyOption.REPLACE_EXISTING);
                }
            }

            file.setLocalPath(localFile.toString());
            return localFile;
        } catch (Exception e) {
            throw new RuntimeException("Failed to download S3 object: s3://" + bucket + "/" + key, e);
        }
    }

    @Override
    public void uploadFromSandbox(StorageNode node, Path localSandboxFile, String targetRemotePath) {
        String bucket = getBucket(node);
        String key = resolvePrefix(node) + (targetRemotePath.startsWith("/") ? targetRemotePath.substring(1) : targetRemotePath);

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
    public void delete(StorageNode node, String remotePath) {
        String bucket = getBucket(node);
        String key = remotePath.startsWith("/") ? resolvePrefix(node) + remotePath.substring(1) : remotePath;

        try (S3Client s3 = buildClient(node)) {
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
            log.info("[S3StorageAdapter] Deleted s3://{}/{}", bucket, key);
        } catch (Exception e) {
            throw new RuntimeException("Failed to delete S3 object: s3://" + bucket + "/" + key, e);
        }
    }

    @Override
    public void copyTo(StorageNode node, String sourcePath, String targetPath) {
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
    public boolean exists(StorageNode node, String relativePath) {
        String bucket = getBucket(node);
        String key = resolveKey(node, relativePath);

        try (S3Client s3 = buildClient(node)) {
            s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (Exception e) {
            log.error("[S3StorageAdapter] Failed to check existence: s3://{}/{}", bucket, key, e);
            return false;
        }
    }

    @Override
    public StorageMetrics getStorageMetrics(StorageNode node) {
        // S3 原生没有容量概念（无限），通过 ListObjectsV2 累加估算
        // 大量文件时较慢，但作为兜底实现
        String bucket = getBucket(node);
        String prefix = resolvePrefix(node);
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
    public ConnectionTestResult testConnection(StorageNode node) {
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
            log.error("[S3StorageAdapter] testConnection failed", e);
            return ConnectionTestResult.fail("连接失败: " + e.getMessage());
        }
    }

    @Override
    public boolean ensureBucket(StorageNode node) {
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
            log.error("[S3StorageAdapter] ensureBucket failed for bucket={}", bucket, e);
            throw new RuntimeException("创建桶失败: " + bucket + " - " + e.getMessage(), e);
        }
    }

    private String resolveKey(StorageNode node, String path) {
        if (path.startsWith("s3://")) {
            // 已经是完整 S3 URI，提取 key 部分
            int idx = path.indexOf('/', 5);
            return idx >= 0 ? path.substring(idx + 1) : path.substring(5);
        }
        String prefix = resolvePrefix(node);
        String normalized = path.startsWith("/") ? path.substring(1) : path;
        return prefix + normalized;
    }
}
