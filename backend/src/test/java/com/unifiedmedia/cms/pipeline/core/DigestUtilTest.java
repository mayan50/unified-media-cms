package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DigestUtil 单元测试 — 验证完整字节 SHA-256，不接受采样盲区。
 */
class DigestUtilTest {

    @TempDir
    Path tempDir;

    @Test
    void nullPath_returnsNull() {
        assertNull(DigestUtil.computeContentHash(null));
    }

    @Test
    void nonExistentFile_returnsNull() {
        assertNull(DigestUtil.computeContentHash(Path.of("/nonexistent/file.txt")));
    }

    @Test
    void emptyFile_returnsConsistentHash() throws IOException {
        Path file = tempDir.resolve("empty.txt");
        Files.writeString(file, "");
        String hash = DigestUtil.computeContentHash(file);
        assertNotNull(hash);
        assertEquals(64, hash.length());
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hash);
        assertEquals(hash, DigestUtil.computeContentHash(file));
    }

    @Test
    void smallFile_returnsConsistentSha256() throws IOException {
        Path file = tempDir.resolve("small.txt");
        Files.writeString(file, "Hello, World!");
        String hash = DigestUtil.computeContentHash(file);
        assertNotNull(hash);
        assertEquals(64, hash.length());
        // 同内容应得到相同结果
        assertEquals(hash, DigestUtil.computeContentHash(file));
    }

    @Test
    void sameContent_sameHash() throws IOException {
        Path file1 = tempDir.resolve("file1.txt");
        Path file2 = tempDir.resolve("file2.txt");
        String content = "This is test content for deduplication check.";
        Files.writeString(file1, content);
        Files.writeString(file2, content);
        assertEquals(DigestUtil.computeContentHash(file1), DigestUtil.computeContentHash(file2));
    }

    @Test
    void differentContent_differentHash() throws IOException {
        Path file1 = tempDir.resolve("file1.txt");
        Path file2 = tempDir.resolve("file2.txt");
        Files.writeString(file1, "Content A");
        Files.writeString(file2, "Content B");
        assertNotEquals(DigestUtil.computeContentHash(file1), DigestUtil.computeContentHash(file2));
    }

    @Test
    void largeFile_fullHash() throws IOException {
        // 大于旧采样阈值仍读取所有字节。
        Path file = tempDir.resolve("large.bin");
        byte[] chunk = new byte[1024];
        for (int i = 0; i < chunk.length; i++) chunk[i] = (byte) (i & 0xFF);
        try (var os = Files.newOutputStream(file)) {
            for (int i = 0; i < 17 * 1024; i++) { // 17MB
                os.write(chunk);
            }
        }
        String hash = DigestUtil.computeContentHash(file);
        assertNotNull(hash);
        assertEquals(64, hash.length());
        assertEquals(hash, DigestUtil.computeContentHash(file));
    }

    @Test
    void largeFile_differentContent_differentHash() throws IOException {
        Path file1 = tempDir.resolve("large1.bin");
        Path file2 = tempDir.resolve("large2.bin");
        byte[] chunk1 = new byte[1024];
        byte[] chunk2 = new byte[1024];
        for (int i = 0; i < chunk1.length; i++) {
            chunk1[i] = (byte) (i & 0xFF);
            chunk2[i] = (byte) ((i + 1) & 0xFF);
        }
        try (var os = Files.newOutputStream(file1)) {
            for (int i = 0; i < 17 * 1024; i++) os.write(chunk1);
        }
        try (var os = Files.newOutputStream(file2)) {
            for (int i = 0; i < 17 * 1024; i++) os.write(chunk2);
        }
        assertNotEquals(DigestUtil.computeContentHash(file1), DigestUtil.computeContentHash(file2));
    }

    @Test
    void largeFile_sameSizeDifferentContent_differentHash() throws IOException {
        Path file1 = tempDir.resolve("same1.bin");
        Path file2 = tempDir.resolve("same2.bin");
        byte[] chunk = new byte[1024];
        for (int i = 0; i < chunk.length; i++) chunk[i] = (byte) (i & 0xFF);
        try (var os = Files.newOutputStream(file1)) {
            for (int i = 0; i < 17 * 1024; i++) os.write(chunk);
        }
        try (var os = Files.newOutputStream(file2)) {
            for (int i = 0; i < 8 * 1024; i++) os.write(chunk);
            for (int i = 0; i < 9 * 1024; i++) {
                byte[] rev = new byte[1024];
                for (int j = 0; j < rev.length; j++) rev[j] = chunk[1023 - j];
                os.write(rev);
            }
        }
        assertEquals(Files.size(file1), Files.size(file2));
        assertNotEquals(DigestUtil.computeContentHash(file1), DigestUtil.computeContentHash(file2));
    }

    @Test
    void changeOutsideOldSamplingWindowsChangesIdentity() throws IOException {
        Path file = tempDir.resolve("updated-novel.txt");
        try (var channel = java.nio.channels.FileChannel.open(file,
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(17L * 1024 * 1024 - 1);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));
        }
        String before = DigestUtil.computeContentHash(file);
        try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(1024 * 1024);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{1}));
        }
        assertNotEquals(before, DigestUtil.computeContentHash(file));
    }
}
