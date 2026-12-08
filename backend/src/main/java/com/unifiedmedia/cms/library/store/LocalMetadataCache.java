package com.unifiedmedia.cms.library.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 本地资料缓存：与正式位置分开管理，可整体/逐项淘汰。
 * 淘汰只删缓存副本，绝不删正式位置文件；调用方负责先核对未同步保护。
 * 位置由系统缓存策略决定（见 {@link LibraryStoreFactory#cache}），旧库历史目录仅兼容读取。
 */
public class LocalMetadataCache {

    /** 一个缓存文件的可观察描述：相对路径、字节数、最后使用时间。 */
    public record Entry(String relativePath, long bytes, long lastModified) {}

    private final Path cacheRoot;

    public LocalMetadataCache(Path cacheRoot) {
        this.cacheRoot = Objects.requireNonNull(cacheRoot).toAbsolutePath().normalize();
    }

    public Path cacheRoot() { return cacheRoot; }

    private Path resolve(String relativePath) {
        Path target = cacheRoot.resolve(relativePath).toAbsolutePath().normalize();
        if (!target.startsWith(cacheRoot)) {
            throw new IllegalArgumentException("缓存相对路径越界: " + relativePath);
        }
        return target;
    }

    public boolean isCached(String relativePath) {
        return Files.isRegularFile(resolve(relativePath));
    }

    public byte[] read(String relativePath) {
        try { return Files.readAllBytes(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("缓存读取失败: " + relativePath, e); }
    }

    public Path put(String relativePath, byte[] content) {
        Path target = resolve(relativePath);
        SafeAtomicFiles.writeAtomic(target, content);
        return target;
    }

    public boolean evict(String relativePath) {
        try { return Files.deleteIfExists(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("缓存淘汰失败: " + relativePath, e); }
    }

    /**
     * 当前副本字节数；文件不存在返回 0，读取失败抛 {@link UncheckedIOException}。
     * 供回收在异常路径重算「同一相对路径多份副本取最大值」口径下实际还留在磁盘的占用。
     */
    public long size(String relativePath) {
        Path target = resolve(relativePath);
        try { return Files.isRegularFile(target) ? Files.size(target) : 0L; }
        catch (IOException e) { throw new UncheckedIOException("缓存大小读取失败: " + relativePath, e); }
    }

    /** 记录一次真实使用（读命中或写入），供容量回收按最近使用排序；失败不影响读写结论。 */
    public void touch(String relativePath) {
        try { Files.setLastModifiedTime(resolve(relativePath), FileTime.fromMillis(System.currentTimeMillis())); }
        catch (IOException ignored) { /* 只影响回收顺序，不影响资料可用性。 */ }
    }

    /** 列出当前缓存文件；目录不存在或不是目录时返回空列表，不跟随符号链接。 */
    public List<Entry> files() {
        // 缓存根被替换成符号链接时不遍历：避免把链接目标（可能是正式资料区）当成缓存统计或清理。
        if (Files.isSymbolicLink(cacheRoot)) return List.of();
        if (!Files.isDirectory(cacheRoot)) return List.of();
        List<Entry> out = new ArrayList<>();
        try (var stream = Files.walk(cacheRoot)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                try {
                    out.add(new Entry(cacheRoot.relativize(path).toString().replace('\\', '/'),
                            Files.size(path), Files.getLastModifiedTime(path).toMillis()));
                } catch (IOException ignored) { /* 遍历期间被并发删除：不计入本次统计。 */ }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("缓存目录读取失败: " + cacheRoot, e);
        }
        return out;
    }
}
