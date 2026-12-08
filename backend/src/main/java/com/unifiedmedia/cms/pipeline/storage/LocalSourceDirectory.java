package com.unifiedmedia.cms.pipeline.storage;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** A bounded, immutable membership/revision manifest for explicitly confirmed local directory operations. */
public final class LocalSourceDirectory {
    private LocalSourceDirectory() {}
    public record Entry(String path,String name,boolean directory,Long size,String revision) {}
    public record Snapshot(List<Entry> entries) {
        public Snapshot { entries=List.copyOf(entries); }
    }

    public static Snapshot inspect(String address) {
        Path root=StoragePaths.local(address);
        var entries=new ArrayList<Entry>();
        try {
            if(Files.isSymbolicLink(root)||!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("仅支持普通目录，不操作符号链接");
            Files.walkFileTree(root,new SimpleFileVisitor<>() {
                private void add(Path path,BasicFileAttributes attrs) throws IOException {
                    if(entries.size()>=10_000)throw new IllegalArgumentException("目录超过10000项，请缩小范围");
                    if(attrs.isSymbolicLink()||(!attrs.isDirectory()&&!attrs.isRegularFile())||attrs.fileKey()==null||!Files.isReadable(path))
                        throw new IllegalArgumentException("目录包含符号链接、特殊文件或不可读取的项目，不能操作");
                    entries.add(new Entry(path.toString(),path.getFileName().toString(),attrs.isDirectory(),attrs.isDirectory()?null:attrs.size(),
                            revision(path,attrs)));
                }
                @Override public FileVisitResult preVisitDirectory(Path path,BasicFileAttributes attrs) throws IOException {add(path,attrs);return FileVisitResult.CONTINUE;}
                @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs) throws IOException {add(path,attrs);return FileVisitResult.CONTINUE;}
                @Override public FileVisitResult visitFileFailed(Path path,IOException failure) throws IOException {throw failure;}
            });
        } catch(IOException failure) {throw new IllegalArgumentException("目录范围无法完整读取，请检查权限后重新预览",failure);}
        entries.sort(Comparator.comparing(Entry::path));
        return new Snapshot(entries);
    }

    public static void requireUnchanged(String root,Snapshot expected) {
        if(!inspect(root).equals(expected))throw new IllegalArgumentException("目录内容或文件身份已变化，请重新预览并确认");
    }

    public static void delete(String root,Snapshot expected) {
        requireUnchanged(root,expected);
        var bottomUp=new ArrayList<>(expected.entries());
        bottomUp.sort(Comparator.comparingInt((Entry entry)->StoragePaths.local(entry.path()).getNameCount()).reversed());
        try {
            for(var entry:bottomUp) {
                Path path=StoragePaths.local(entry.path());
                var attrs=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                // Child deletion changes directory times; its identity must still match the captured inode.
                String current=revision(path,attrs);
                boolean same=entry.directory()?current.split("\\|",2)[0].equals(entry.revision().split("\\|",2)[0]):current.equals(entry.revision());
                if(!same||attrs.isSymbolicLink()||attrs.isDirectory()!=entry.directory())throw new IllegalArgumentException("目录内容已变化，可能已删除部分项目，操作已停止，请刷新核对");
                Files.delete(path); // A late-added child makes its parent nonempty; it is never selected for deletion.
            }
        } catch(IOException failure) {throw new IllegalStateException("目录删除未全部完成，请刷新核对；新增文件不会被递归删除",failure);}
    }

    public static void rename(String root,String destination,Snapshot expected) {
        Path from=StoragePaths.local(root),to=StoragePaths.local(destination);
        if(!Objects.equals(from.getParent(),to.getParent()))throw new IllegalArgumentException("重命名不能改变目录");
        requireUnchanged(root,expected);
        try {Files.move(from,to);}
        catch(FileAlreadyExistsException collision){throw new IllegalArgumentException("同名文件或目录已存在，不能覆盖",collision);}
        catch(IOException failure){throw new IllegalStateException("目录重命名未完成，请刷新核对",failure);}
    }

    private static String revision(Path path,BasicFileAttributes attrs) throws IOException {
        return path.getParent().toRealPath()+":"+attrs.fileKey()+":"+attrs.creationTime()+"|"+attrs.size()+"|"+attrs.lastModifiedTime();
    }
}
