package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地磁盘存储适配器 — 零拷贝优化。
 * <p>
 * 本地文件无需下载到沙箱，直接返回原始路径供下游只读使用。
 */
@Slf4j
@Component
public class LocalStorageAdapter implements StorageAdapter {
    private final com.unifiedmedia.cms.resources.LocalWriteStagingService writes;

    public LocalStorageAdapter(com.unifiedmedia.cms.resources.LocalWriteStagingService writes) {
        this.writes = java.util.Objects.requireNonNull(writes);
    }

    @Override
    public String supports() { return StorageProviderType.LOCAL.name(); }

    @Override
    public boolean isLocalZeroCopy() { return true; }

    @Override
    public WatchCapabilities watchCapabilities() {
        return new WatchCapabilities(
                List.of("POLL"),
                30,
                10,
                "本地存储使用轮询模式。V2 版本将支持原生文件系统监控（WatchService），实现毫秒级响应。",
                false,
                null);
    }

    @Override public boolean supportsSourceMutation(){return true;}
    @Override public java.util.Optional<ExistingTargetInfo> inspectExistingTarget(StorageConnection node,String address,Path sameInput) {
        try {
            Path target=resolveAbsolutePath(node,address);
            if(!Files.isRegularFile(target))return java.util.Optional.empty();
            long targetSize=Files.size(target);
            java.time.Instant modified=Files.getLastModifiedTime(target).toInstant();
            Boolean same;
            if(sameInput==null||!Files.isRegularFile(sameInput)) same=null;
            else if(targetSize!=Files.size(sameInput)) same=Boolean.FALSE;
            else {
                String a=DigestUtil.computeContentHash(target),b=DigestUtil.computeContentHash(sameInput);
                same=(a!=null&&a.equals(b));
            }
            return java.util.Optional.of(new ExistingTargetInfo(targetSize,modified,same));
        }catch(IOException failure){return java.util.Optional.empty();}
    }
    /** 目录浏览器「新建文件夹」：幂等建目录，绝不在写入路径上静默发生。 */
    @Override public void createDirectory(StorageConnection node,String path) {
        requireWritable(node);
        var target=java.nio.file.Path.of(StoragePaths.directory(node,path));
        if(Files.isDirectory(target))return;
        try{Files.createDirectories(target);}
        catch(IOException failure){throw new IllegalStateException("目录未能创建，请检查路径与权限");}
    }
    @Override public SourceRevision sourceRevision(StorageConnection node,String address) {
        StoragePaths.requireFile(node,address);
        try {
            Path path=StoragePaths.local(address);
            var attrs=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!attrs.isRegularFile()||attrs.fileKey()==null)throw new IllegalArgumentException("仅支持身份可核对的普通文件，不操作目录或符号链接");
            return new SourceRevision(path.getParent().toRealPath()+"|"+attrs.fileKey()+"|"+attrs.size()+"|"+attrs.lastModifiedTime()+"|"+attrs.creationTime());
        }catch(IOException failure){throw new IllegalStateException("文件已移动或不可读取，请刷新目录");}
    }
    @Override public void deleteSource(StorageConnection node,String address,SourceRevision expected) {
        requireWritable(node);
        if(!sourceRevision(node,address).equals(expected))throw new IllegalStateException("文件已变化，请重新确认");
        try{Files.delete(StoragePaths.local(address));}
        catch(IOException failure){throw new IllegalStateException("文件未能删除，请检查权限后刷新目录");}
    }
    @Override public void renameSource(StorageConnection node,String address,String destination,SourceRevision expected) {
        requireWritable(node);StoragePaths.requireFile(node,destination);
        Path from=StoragePaths.local(address),to=StoragePaths.local(destination);
        if(!from.getParent().equals(to.getParent()))throw new IllegalArgumentException("重命名不能改变目录");
        if(!sourceRevision(node,address).equals(expected))throw new IllegalStateException("文件已变化，请重新确认");
        boolean linked=false;
        try {
            // CREATE_NEW hard-link is atomic and cannot overwrite a concurrently created target.
            // No copy fallback: a filesystem without this guarantee refuses the operation.
            Files.createLink(to,from);linked=true;
            if(!sourceRevision(node,address).equals(expected)||!Files.isSameFile(from,to))throw new IOException();
            Files.delete(from);
        }catch(FileAlreadyExistsException collision){throw new IllegalStateException("同名文件已存在，未覆盖任何文件");}
        catch(IOException|UnsupportedOperationException failure){
            if(linked)try{if(Files.exists(from)&&Files.isSameFile(from,to))Files.delete(to);}catch(IOException ignored){/* Keep both entries rather than delete an unverified file. */}
            throw new IllegalStateException("重命名未完成，请刷新目录核对；没有覆盖同名文件");
        }
    }

    @Override public boolean supportsDirectoryWatch() { return true; }
    @Override public Path directoryWatchPath(StorageConnection node,String path) {
        try {
            Path directory=resolveAbsolutePath(node,path).toRealPath();
            if(!Files.isDirectory(directory)||!Files.isReadable(directory))throw new IllegalArgumentException("监听目录不存在或不可读取");
            return directory;
        } catch(java.io.IOException failure) { throw new IllegalArgumentException("监听目录无法访问"); }
    }

    @Override
    public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries) {
        Path target = resolveAbsolutePath(node, targetPath == null || targetPath.isBlank() ? "/" : targetPath);

        // 目录不存在与「存在但读不了」必须分开：前者可以安全回退到根目录，
        // 后者（权限/连接问题）必须保留用户当前目录并如实报原因。
        if (Files.notExists(target)) throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.NOT_FOUND, "所选本地路径不存在");
        if (!Files.exists(target)) throw new IllegalStateException("所选本地路径无法访问，请检查权限后重试");

        // 单文件：包装成单元素列表返回
        if (Files.isRegularFile(target)) {
            return com.unifiedmedia.cms.pipeline.core.ListingSample.complete(List.of(buildVfsFile(node, target, false)));
        }

        // 目录：遍历（只列一级内容，跳过无权限）。本地一次遍历即可免费拿到准确总数。
        List<VfsFile> entries = new ArrayList<>();
        try {
            final Path scanRoot = target;
            Files.walkFileTree(scanRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    appendReadableEntry(entries, node, file, Files.isDirectory(file));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    if (file.equals(scanRoot)) throw new IllegalStateException("无法读取所选本地目录，请检查权限");
                    return FileVisitResult.CONTINUE; // 跳过无权限/损坏的文件
                }

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(scanRoot)) return FileVisitResult.CONTINUE; // 根目录继续
                    appendReadableEntry(entries, node, dir, true); // 子目录加入列表（但不递归）
                    return FileVisitResult.SKIP_SUBTREE;
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("无法读取所选本地目录");
        }
        if (maxEntries < 0) return com.unifiedmedia.cms.pipeline.core.ListingSample.complete(entries);
        boolean truncated = entries.size() > maxEntries;
        var visible = truncated ? List.copyOf(entries.subList(0, (int) Math.min(maxEntries, entries.size()))) : List.copyOf(entries);
        // 截断不影响准数：本地遍历是同一次 readdir，完整总数免费已知。
        return new com.unifiedmedia.cms.pipeline.core.ListingSample(visible, (long) entries.size(), null, truncated);
    }

    private void appendReadableEntry(List<VfsFile> entries, StorageConnection node, Path path, boolean directory) {
        try {
            entries.add(buildVfsFile(node, path, directory));
        } catch (UncheckedIOException ignored) {
            // Broken links, disappearing children or unreadable metadata must not hide all siblings.
            // Failure to open the selected directory itself is handled by visitFileFailed above.
        }
    }

    private VfsFile buildVfsFile(StorageConnection node, Path file, boolean isDirectory) {
        try {
            String absPath = resolveAbsolutePath(node, file.toString()).toRealPath().toString();
            return VfsFile.builder()
                    .storageNodeId(node.getId())
                    .providerType(StorageProviderType.LOCAL.name())
                    .remotePath(absPath)
                    .localPath(absPath)
                    .fileName(file.getFileName().toString())
                    .size(isDirectory ? 0L : Files.size(file))
                    .isDirectory(isDirectory)
                    .creationTime(Files.getLastModifiedTime(file).toMillis())
                    .lastModifiedTime(Files.getLastModifiedTime(file).toMillis())
                    .build();
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取本地文件信息", e);
        }
    }

    @Override
    public Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId) {
        // 本地文件零拷贝：localPath 就是 remotePath，不需要下载
        Path local = resolveAbsolutePath(node,
                file.getRemotePath());
        if (!Files.isRegularFile(local)) throw new IllegalStateException("本地源文件不存在或不可读取");
        file.setLocalPath(local.toString());
        return local;
    }

    @Override
    public void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath) {
        requireWritable(node);
        StoragePaths.requireFile(node, targetRemotePath);
        Path targetPath = resolveAbsolutePath(node, targetRemotePath);

        try {
            copyAtomically(localSandboxFile, targetPath);
            log.info("[LocalStorageAdapter] 文件写入完成");
        } catch (IOException e) {
            throw new IllegalStateException("本地文件写入失败，未完成目标切换");
        }
    }

    @Override
    public void delete(StorageConnection node, String path) {
        requireWritable(node);
        StoragePaths.requireFile(node, path);
        Path target = StoragePaths.local(path);
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("文件删除不能作用于目录");
        try { Files.deleteIfExists(target); }
        catch (IOException e) { throw new IllegalStateException("无法删除指定文件"); }
    }

    /**
     * 本地文件重命名/移动 — 操作系统级 mv，零拷贝。
     */
    @Override
    public void rename(StorageConnection node, String oldPath, String newName) {
        requireWritable(node);
        StoragePaths.requireFile(node, oldPath);
        StoragePaths.requireFile(node, newName);
        Path oldFilePath = resolveAbsolutePath(node, oldPath);
        Path newFilePath = resolveAbsolutePath(node, newName);

        try {
            ensureParentDir(newFilePath);
            Files.move(oldFilePath, newFilePath, StandardCopyOption.REPLACE_EXISTING);
            log.info("[LocalStorageAdapter] Renamed: {} -> {}", oldFilePath, newFilePath);
        } catch (IOException e) {
            throw new RuntimeException("Failed to rename " + oldFilePath + " to " + newFilePath, e);
        }
    }

    /**
     * 本地文件复制 — 保留源文件，目标路径多一份副本。
     */
    @Override
    public void copyTo(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        StoragePaths.requireFile(node, sourcePath);
        StoragePaths.requireFile(node, targetPath);
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            copyAtomically(src, tgt);
            log.info("[LocalStorageAdapter] 文件复制完成");
        } catch (IOException e) {
            throw new IllegalStateException("本地文件复制失败，未完成目标切换");
        }
    }

    /**
     * 本地硬链接 — 同文件系统零额外空间。
     */
    @Override
    public void hardlink(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        StoragePaths.requireFile(node, sourcePath);
        StoragePaths.requireFile(node, targetPath);
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            if (sameFile(src, tgt)) return;
            ensureParentDir(tgt);
            if (!Files.getFileStore(src).equals(Files.getFileStore(tgt.getParent()))) {
                copyAtomically(src, tgt);
                log.info("[LocalStorageAdapter] 不同文件系统不支持硬链接，已复制");
            } else replaceLink(src, tgt, false);
            log.info("[LocalStorageAdapter] Hardlinked: {} -> {}", src, tgt);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create hardlink " + src + " -> " + tgt
                    + "（可能不在同一文件系统）", e);
        }
    }

    /**
     * 本地软链接 — 跨文件系统零额外空间。
     */
    @Override
    public void symlink(StorageConnection node, String sourcePath, String targetPath) {
        requireWritable(node);
        StoragePaths.requireFile(node, sourcePath);
        StoragePaths.requireFile(node, targetPath);
        Path src = resolveAbsolutePath(node, sourcePath);
        Path tgt = resolveAbsolutePath(node, targetPath);

        try {
            if (sameFile(src, tgt)) return;
            ensureParentDir(tgt);
            replaceLink(src, tgt, true);
            log.info("[LocalStorageAdapter] Symlinked: {} -> {}", src, tgt);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create symlink " + src + " -> " + tgt, e);
        }
    }

    // ═══════════════════════════════════════
    //  路径解析与目录创建 — rename/copyTo/hardlink/symlink 共用
    // ═══════════════════════════════════════

    /**
     * 实际绝对路径是唯一地址；访问权限由操作系统或容器挂载控制。
     */
    private Path resolveAbsolutePath(StorageConnection node, String path) {
        return StoragePaths.local(path);
    }

    private void requireWritable(StorageConnection node) {
        if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining())) {
            throw new IllegalStateException("存储节点只读或正在维护，不能修改文件");
        }
    }

    private boolean sameFile(Path source, Path target) throws IOException {
        if (!Files.isRegularFile(source)) throw new IOException("链接来源不存在或不是有效文件");
        return source.equals(target) || (Files.exists(source) && Files.exists(target) && Files.isSameFile(source, target));
    }

    /** 先创建新链接再替换，创建失败保留已有目标，且不能删除源文件本身。 */
    private void replaceLink(Path source, Path target, boolean symbolic) throws IOException {
        if (!Files.isRegularFile(source)) throw new IOException("链接来源不存在或不是有效文件");
        Path pending = target.resolveSibling(".link-" + java.util.UUID.randomUUID());
        boolean created = false;
        try {
            if (symbolic) Files.createSymbolicLink(pending, source);
            else Files.createLink(pending, source);
            created = true;
            Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if (created) Files.deleteIfExists(pending);
        }
    }

    private void ensureParentDir(Path filePath) throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) Files.createDirectories(parent);
    }

    /**
     * Replace a directory entry, never truncate its inode (which may belong to a user hardlink).
     * The pending file lives on the destination filesystem; lack of atomic rename is a failure,
     * not permission to fall back to destructive copying. This is an I/O primitive, NOT a
     * database/publication rollback journal. Publication ownership is checked by its caller.
     */
    private void copyAtomically(Path source, Path target) throws IOException {
        if (!Files.isRegularFile(source)) throw new IOException("文件来源不可读取");
        if (Files.exists(target) && Files.isSameFile(source, target)) return;
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("目标不是文件");
        String expected = DigestUtil.computeContentHash(source);
        if (expected == null) throw new IOException("来源身份不可验证");
        ensureParentDir(target);
        try (var stage = writes.create(target.getParent())) {
            Path pending=stage.path();
            // Keep the allocated inode: deleting/recreating it would invalidate recovery ownership.
            try (var in=Files.newInputStream(source);
                 var out=Files.newOutputStream(pending,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS)) {
                in.transferTo(out);
            }
            if (!expected.equals(DigestUtil.computeContentHash(pending))
                    || !expected.equals(DigestUtil.computeContentHash(source)))
                throw new IOException("复制内容校验失败");
            try (FileChannel channel = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 本地磁盘容量探针 — 毫秒级 OS 系统调用，零 DB I/O。
     */
    @Override
    public StorageMetrics getStorageMetrics(StorageConnection node) {
        // A rootless local connection may span several volumes; no single node-level capacity exists.
        return new StorageMetrics(-1, -1, -1);
    }

    @Override
    public StorageMetrics getStorageMetrics(StorageConnection node, String directory) {
        try {
            Path root = StoragePaths.local(directory);
            while (!Files.exists(root) && root.getParent() != null) root = root.getParent();
            FileStore store = Files.getFileStore(root);
            long total = store.getTotalSpace();
            long usable = store.getUsableSpace();
            return new StorageMetrics(total, total - usable, usable);
        } catch (IOException e) {
            log.error("[LocalStorageAdapter] Failed to get storage metrics for node {}", node.getName(), e);
            throw new IllegalStateException("无法检测所选输出目录的容量");
        }
    }

    /**
     * 检查文件是否存在于本地存储节点上。
     * 使用实际绝对地址，不根据节点配置重新解释。
     * 严格区分「确认不存在（NoSuchFileException → false）」与「目录/文件不可访问（权限或挂载异常 → 抛错）」，
     * 避免将无权限读取误判为文件已删除。
     */
    @Override
    public boolean exists(StorageConnection node, String relativePath) {
        Path target = resolveAbsolutePath(node, relativePath);
        try {
            BasicFileAttributes attrs = Files.readAttributes(target, BasicFileAttributes.class);
            return attrs.isRegularFile();
        } catch (NoSuchFileException missing) {
            return false;
        } catch (AccessDeniedException denied) {
            throw new IllegalStateException("无法确认本地文件是否存在，目录或文件无访问权限");
        } catch (IOException inaccessible) {
            throw new IllegalStateException("无法确认本地文件是否存在，请检查磁盘与挂载状态");
        }
    }

    // ═══════════════════════════════════════
    //  连通性测试
    // ═══════════════════════════════════════

    @Override
    public ConnectionTestResult testConnection(StorageConnection node) {
        return ConnectionTestResult.ok("本地连接可用，请在任务中选择服务端实际目录");
    }
}
