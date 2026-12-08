package com.unifiedmedia.cms.library.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 受控“远端”资料位置：物理上落在隔离临时目录，但语义上模拟远端存储——
 * 可切换离线、可注入写失败，并保留独立的失败计数。首包 A 用它证明仅缓存语义，
 * 绝不作为真实网盘验收；真实 115/夸克链路在工作包 B 单独验收。
 */
public class ControlledRemoteMetadataStore implements MetadataLocationStore {

    private final Path remoteRoot;
    private final AtomicBoolean online = new AtomicBoolean(true);
    private final AtomicInteger failNextWrites = new AtomicInteger(0);
    private final AtomicBoolean writeProbeFails = new AtomicBoolean(false);
    private volatile int writeFailuresObserved = 0;

    public ControlledRemoteMetadataStore(Path remoteRoot) {
        this.remoteRoot = Objects.requireNonNull(remoteRoot).toAbsolutePath().normalize();
    }

    @Override public String kind() { return "controlled-remote"; }

    public void setOnline(boolean value) { online.set(value); }
    public boolean isOnline() { return online.get(); }
    public void failNextWrites(int count) { failNextWrites.set(Math.max(0, count)); }
    public void setWriteProbeFails(boolean value) { writeProbeFails.set(value); }
    public int writeFailuresObserved() { return writeFailuresObserved; }
    public Path remoteRoot() { return remoteRoot; }

    @Override public boolean isAvailable() { return online.get() && Files.isDirectory(remoteRoot); }

    private Path resolve(String relativePath) {
        Path target = remoteRoot.resolve(relativePath).toAbsolutePath().normalize();
        if (!target.startsWith(remoteRoot)) {
            throw new IllegalArgumentException("远端资料相对路径越界: " + relativePath);
        }
        return target;
    }

    @Override public boolean exists(String relativePath) {
        if (!isAvailable()) throw new IllegalStateException("远端当前不可用（受控离线注入）");
        return Files.isRegularFile(resolve(relativePath));
    }

    @Override public byte[] read(String relativePath) {
        if (!isAvailable()) throw new IllegalStateException("远端当前不可用（受控离线注入）");
        try { return Files.readAllBytes(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("远端资料读取失败: " + relativePath, e); }
    }

    @Override public void write(String relativePath, byte[] content) {
        if (!isAvailable()) {
            writeFailuresObserved++;
            throw new IllegalStateException("远端当前不可用（受控离线注入），写入已拒绝");
        }
        if (failNextWrites.get() > 0) {
            failNextWrites.decrementAndGet();
            writeFailuresObserved++;
            throw new IllegalStateException("受控远端写失败注入");
        }
        Path target = resolve(relativePath);
        SafeAtomicFiles.writeAtomic(target, content);
    }

    @Override public void delete(String relativePath) {
        if (!isAvailable()) throw new IllegalStateException("远端当前不可用（受控离线注入）");
        try { Files.deleteIfExists(resolve(relativePath)); }
        catch (IOException e) { throw new UncheckedIOException("远端资料删除失败: " + relativePath, e); }
    }

    @Override public java.util.List<String> list(String prefix) {
        if (!isAvailable()) throw new IllegalStateException("远端当前不可用（受控离线注入）");
        Path base = prefix == null || prefix.isBlank() ? remoteRoot : resolve(prefix);
        if (!Files.isDirectory(base)) return java.util.List.of();
        java.util.List<String> out = new java.util.ArrayList<>();
        try (var stream = Files.walk(base)) {
            stream.filter(Files::isRegularFile).forEach(p ->
                    out.add(remoteRoot.relativize(p).toString().replace('\\', '/')));
        } catch (IOException e) {
            throw new UncheckedIOException("远端资料列表失败", e);
        }
        return out;
    }

    @Override public void probeWritable() {
        if (writeProbeFails.get() || !isAvailable()) {
            throw new IllegalStateException("受控远端正式位置探测失败注入");
        }
        MetadataLocationStore.super.probeWritable();
    }
}
