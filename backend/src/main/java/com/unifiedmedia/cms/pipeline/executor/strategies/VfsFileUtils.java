package com.unifiedmedia.cms.pipeline.executor.strategies;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import java.util.Locale;

/**
 * 无状态策略辅助 — 路径解析、文件名提取、VfsFile 构建；不管理资源生命周期。
 * <p>
 * 三个策略（Vfs/Http/Sandbox）共用这些方法，避免重复代码。
 */
@Slf4j
public final class VfsFileUtils {

    private VfsFileUtils() {}

    /**
     * 本地资源保留实际绝对路径；远端不虚构本地路径。
     */
    public static String resolveLocalPath(StorageConnection node, String path) {
        return "LOCAL".equals(node.getProviderType()) ? com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(node, path) : null;
    }

    /**
     * 仅接收明确的本地绝对路径。
     */
    public static Path resolveAbsolutePath(StorageConnection node, String path) {
        return com.unifiedmedia.cms.pipeline.storage.StoragePaths.local(path);
    }

    /**
     * 确保父目录存在。
     */
    public static void ensureParentDir(Path filePath) {
        try {
            Path parent = filePath.getParent();
            if (parent != null) Files.createDirectories(parent);
        } catch (Exception e) {
            throw new RuntimeException("创建目标目录失败: " + filePath.getParent(), e);
        }
    }

    /**
     * 提取文件名 — 取路径最后一段。
     */
    public static String extractFileName(String path) {
        if (path == null) return null;
        // 去掉 query string（HTTP URL）
        String clean = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        int lastSlash = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        return lastSlash >= 0 ? clean.substring(lastSlash + 1) : clean;
    }

    /**
     * 生成图片附件的标准化文件名。
     * <p>
     * 格式：{role小写}-{8位随机hex}.{ext}
     * 例如：cover-a3f7b2c1.png、backdrop-9e1d4f08.jpg
     * <p>
     * 不再从 URL 提取文件名，避免 .php/.asp 等动态接口后缀问题。
     * 真实后缀由 HttpTransferStrategy 下载后通过 Tika 推断填入。
     *
     * @param role 附件角色（如 COVER、BACKDROP）
     * @param ext  文件后缀（如 png、jpg），可以为 null
     * @return 标准化文件名
     */
    public static String generateAttachmentFileName(String role, String ext) {
        String roleLower = role != null ? role.toLowerCase(Locale.ROOT) : "file";
        String hex = Integer.toHexString(ThreadLocalRandom.current().nextInt() & 0xFFFFFF).toLowerCase(Locale.ROOT);
        // 补齐8位
        while (hex.length() < 6) hex = "0" + hex;
        String base = roleLower + "-" + hex;
        if (ext != null && !ext.isBlank()) {
            return base + "." + ext.toLowerCase(Locale.ROOT);
        }
        return base;
    }

    /**
     * 构建落盘结果 VfsFile。
     */
    public static VfsFile buildResult(StorageConnection node, String relativePath,
                                       String fileName, String mimeType,
                                       MediaFormat format, Long size) {
        return VfsFile.builder()
                .storageNodeId(node.getId())
                .providerType(node.getProviderType())
                .remotePath(com.unifiedmedia.cms.pipeline.storage.StoragePaths.resource(node, relativePath))
                .localPath(resolveLocalPath(node, relativePath))
                .fileName(fileName)
                .mimeType(mimeType)
                .format(format)
                .size(size)
                .build();
    }
}
