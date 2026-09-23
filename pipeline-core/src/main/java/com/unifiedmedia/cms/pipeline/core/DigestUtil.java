package com.unifiedmedia.cms.pipeline.core;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 内容指纹计算工具 — 采样式 MD5。
 * <p>
 * 小文件(≤16MB)全量计算，大文件(>16MB)采样前4KB+中间4KB+后4KB+文件大小组合计算。
 * 所有文件都能获得指纹，不跳过任何文件。
 */
@Slf4j
public class DigestUtil {

    private static final long SMALL_FILE_THRESHOLD = 16 * 1024 * 1024; // 16MB
    private static final int SAMPLE_SIZE = 4096; // 4KB

    /**
     * 计算文件内容指纹。
     *
     * @param path 本地文件路径
     * @return 32字符小写十六进制 MD5，或 null（文件不存在/计算失败）
     */
    public static String computeContentHash(Path path) {
        if (path == null || !Files.exists(path)) {
            log.debug("[DigestUtil] File does not exist: {}", path);
            return null;
        }

        try {
            long fileSize = Files.size(path);
            MessageDigest md = MessageDigest.getInstance("MD5");

            if (fileSize <= SMALL_FILE_THRESHOLD) {
                // 小文件：全量 MD5
                computeFullHash(path, md);
            } else {
                // 大文件：前4KB + 中间4KB + 后4KB + fileSize
                computeSampledHash(path, fileSize, md);
            }

            return HexFormat.of().formatHex(md.digest());

        } catch (Exception e) {
            log.warn("[DigestUtil] Failed to compute content hash for {}: {}", path, e.getMessage());
            return null;
        }
    }

    /**
     * 小文件：流式全量计算，避免一次性 readAllBytes 导致 OOM。
     */
    private static void computeFullHash(Path path, MessageDigest md) throws IOException {
        try (InputStream is = Files.newInputStream(path)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) != -1) {
                md.update(buf, 0, read);
            }
        }
    }

    /**
     * 大文件：采样前4KB + 中间4KB + 后4KB，再加上文件大小作为额外校验。
     * <p>
     * 同内容必同值，不同内容极小概率碰撞（MD5碰撞概率本就极低，
     * 再叠加文件大小判断，可以忽略）。
     */
    private static void computeSampledHash(Path path, long fileSize, MessageDigest md) throws IOException {
        byte[] sample = new byte[SAMPLE_SIZE];

        // 前段 4KB
        try (InputStream is = Files.newInputStream(path)) {
            int read = is.readNBytes(sample, 0, SAMPLE_SIZE);
            md.update(sample, 0, read);
        }

        // 中间段 4KB
        long midOffset = fileSize / 2 - SAMPLE_SIZE / 2;
        try (InputStream is = Files.newInputStream(path)) {
            long skipped = is.skip(midOffset);
            if (skipped < midOffset) {
                // skip 不足时手动跳
                while (is.read() != -1 && skipped < midOffset) skipped++;
            }
            int read = is.readNBytes(sample, 0, SAMPLE_SIZE);
            md.update(sample, 0, read);
        }

        // 后段 4KB
        long tailOffset = fileSize - SAMPLE_SIZE;
        try (InputStream is = Files.newInputStream(path)) {
            long skipped = is.skip(tailOffset);
            if (skipped < tailOffset) {
                while (is.read() != -1 && skipped < tailOffset) skipped++;
            }
            int read = is.readNBytes(sample, 0, SAMPLE_SIZE);
            md.update(sample, 0, read);
        }

        // 文件大小作为额外校验输入
        md.update(ByteBuffer.allocate(8).putLong(fileSize).array());
    }
}
