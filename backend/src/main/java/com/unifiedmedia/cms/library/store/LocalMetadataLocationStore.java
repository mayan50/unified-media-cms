package com.unifiedmedia.cms.library.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 本地正式资料位置：真实磁盘 IO，临时文件＋原子 move 落盘，失败不留半文件。
 */
public class LocalMetadataLocationStore implements MetadataLocationStore {

    private final Path root;

    public LocalMetadataLocationStore(Path root) {
        this.root = Objects.requireNonNull(root).toAbsolutePath().normalize();
    }

    public Path root() { return root; }

    @Override public String kind() { return "local"; }

    @Override public boolean isAvailable() { return Files.isDirectory(root); }

    private Path resolve(String relativePath) {
        Path target = root.resolve(relativePath).toAbsolutePath().normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("资料相对路径越界: " + relativePath);
        }
        return target;
    }

    @Override public boolean exists(String relativePath) {
        return Files.isRegularFile(resolve(relativePath));
    }

    @Override public byte[] read(String relativePath) {
        try { return Files.readAllBytes(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("正式资料读取失败: " + relativePath, e); }
    }

    @Override public void write(String relativePath, byte[] content) {
        Path target = resolve(relativePath);
        // 统一走安全写法：短写/中断只留临时残文件并抛错，旧正式文件保持不变。
        SafeAtomicFiles.writeAtomic(target, content);
    }

    @Override public void delete(String relativePath) {
        try { Files.deleteIfExists(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("正式资料删除失败: " + relativePath, e); }
    }

    @Override public java.util.List<String> list(String prefix) {
        Path base = prefix == null || prefix.isBlank() ? root : resolve(prefix);
        if (!Files.isDirectory(base)) return java.util.List.of();
        java.util.List<String> out = new java.util.ArrayList<>();
        try (var stream = Files.walk(base)) {
            stream.filter(Files::isRegularFile).forEach(p -> out.add(root.relativize(p).toString().replace('\\', '/')));
        } catch (IOException e) {
            throw new UncheckedIOException("正式资料列表失败", e);
        }
        return out;
    }
}
