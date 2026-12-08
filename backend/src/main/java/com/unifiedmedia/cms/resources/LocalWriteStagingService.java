package com.unifiedmedia.cms.resources;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import static java.nio.file.StandardOpenOption.*;

/** Adjacent local write files, not backups. Durable exact locators; a per-write OS lock protects
 * active writers even when another process scans the same ledger. Never scans output directories.
 * File keys protect replacement at the locator; external filesystem races/power loss are not
 * claimed atomic with this ledger. The tiny create-before-key window is retained, not guessed away.
 */
@Service
public class LocalWriteStagingService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(LocalWriteStagingService.class);
    private final Path configuredRoot;
    private final Set<Stage> active = new HashSet<>();
    private Path root;
    private boolean closed;

    public LocalWriteStagingService(@Value("${cms.resources.temporary-root:${cms.data-root}/resources}") String base) {
        configuredRoot = Path.of(base).toAbsolutePath().normalize().resolve("local-write-ledger");
    }

    public final class Stage implements AutoCloseable {
        private final UUID id;
        private final Path path;
        private final FileChannel channel;
        private final FileLock lock;
        private boolean released;
        private Stage(UUID id, Path path, FileChannel channel, FileLock lock) {
            this.id=id; this.path=path; this.channel=channel; this.lock=lock;
        }
        public Path path() { return path; }
        @Override public void close() { release(this, true); }
        @Override public String toString() { return "LocalWriteStage{location=***}"; }
    }

    private synchronized Path ledger() throws IOException {
        if (closed) throw new IOException("暂存服务已关闭");
        if (root == null) { Files.createDirectories(configuredRoot); root=configuredRoot.toRealPath(); }
        return root;
    }

    public synchronized Stage create(Path directory) throws IOException {
        ledger();
        UUID id=UUID.randomUUID();
        Path path=directory.toRealPath().resolve(".cms-write-"+id+".pending");
        FileChannel channel=FileChannel.open(lockPath(id), CREATE_NEW, WRITE);
        FileLock lock=null;
        Stage stage=null;
        try {
            lock=channel.lock();
            stage=new Stage(id,path,channel,lock); active.add(stage);
            persist(id,path,"",""); // locator exists before any bytes/file are created
            Files.createFile(path);
            var attributes=attributes(path);
            Object key=attributes.fileKey();
            if (key==null) throw new IOException("文件身份不可验证");
            persist(id,path,key.toString(),attributes.creationTime().toString());
            return stage;
        } catch (IOException | RuntimeException failure) {
            if (stage!=null) release(stage,true);
            else { if(lock!=null) lock.release(); channel.close(); }
            throw new IOException("无法登记本地写入暂存");
        }
    }

    private Path recordPath(UUID id) { return root.resolve(id+".properties"); }
    private Path lockPath(UUID id) { return root.resolve(id+".lock"); }
    private BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
    }
    private void persist(UUID id,Path path,String key,String created) throws IOException {
        Properties p=new Properties(); p.setProperty("version","1"); p.setProperty("path",path.toString());
        p.setProperty("fileKey",key); p.setProperty("creationTime",created);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(); p.store(bytes,null);
        Path next=root.resolve(id+".next");
        try {
            try(var out=FileChannel.open(next,CREATE,TRUNCATE_EXISTING,WRITE)) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes.toByteArray()); while(buffer.hasRemaining()) out.write(buffer); out.force(true);
            }
            Files.move(next,recordPath(id),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(next); }
    }

    private boolean cleanup(UUID id) throws IOException {
        Path record=recordPath(id);
        if (!Files.exists(record,LinkOption.NOFOLLOW_LINKS)) return true;
        if (!attributes(record).isRegularFile() || Files.size(record)>16384) return false;
        Properties p=new Properties();
        try(var in=Files.newInputStream(record,LinkOption.NOFOLLOW_LINKS)) { p.load(in); }
        if (!"1".equals(p.getProperty("version"))) return false;
        Path path=Path.of(p.getProperty("path", "")).normalize();
        if (!path.isAbsolute() || path.getParent()==null
                || !path.getFileName().toString().equals(".cms-write-"+id+".pending")) return false;
        if (Files.exists(path,LinkOption.NOFOLLOW_LINKS)) {
            var a=attributes(path); String key=p.getProperty("fileKey", "");
            if (!a.isRegularFile() || key.isBlank() || a.fileKey()==null || !key.equals(a.fileKey().toString())
                    || !a.creationTime().toString().equals(p.getProperty("creationTime"))) return false;
            Files.delete(path); // exact allocated directory entry; never follows a link
        }
        Files.deleteIfExists(record); Files.deleteIfExists(root.resolve(id+".next"));
        return true;
    }

    private synchronized void release(Stage stage,boolean clean) {
        if(stage.released) return;
        stage.released=true; active.remove(stage);
        boolean complete=false;
        try {
            if(clean) {
                complete=cleanup(stage.id);
                if(!complete) log.warn("本地写入暂存身份无法确认，保留登记待核对");
            }
        }
        catch(IOException | RuntimeException failure) { log.warn("本地写入暂存清理失败，保留登记待重试"); }
        finally {
            try {
                try { stage.lock.release(); } finally { stage.channel.close(); }
                if(complete) Files.deleteIfExists(lockPath(stage.id));
            }
            catch(IOException failure) { log.warn("本地写入暂存登记待重试"); }
        }
    }

    /** Startup/weekly retry use exactly the same ownership check. Locked or unverified files stay. */
    public synchronized RecoveryResult recover() {
        int deleted=0,retained=0;
        try {
            ledger();
            List<Path> entries;
            try(var list=Files.list(root)) { entries=list.filter(p->p.getFileName().toString().endsWith(".lock")).toList(); }
            for(Path entry:entries) {
                UUID id;
                try { id=UUID.fromString(entry.getFileName().toString().replace(".lock","")); }
                catch(IllegalArgumentException invalid) { retained++; continue; }
                if(!entry.getFileName().toString().equals(id+".lock")) { retained++; continue; }
                boolean done=false;
                try(var channel=FileChannel.open(entry,WRITE,LinkOption.NOFOLLOW_LINKS)) {
                    FileLock lock;
                    try { lock=channel.tryLock(); } catch(OverlappingFileLockException busy) { retained++; continue; }
                    if(lock==null) { retained++; continue; }
                    try(lock) { done=cleanup(id); }
                } catch(IOException | RuntimeException failure) { retained++; continue; }
                if(done) { Files.deleteIfExists(entry); deleted++; } else retained++;
            }
        } catch(IOException | RuntimeException failure) { throw new IllegalStateException("本地写入暂存恢复失败，保留登记"); }
        return new RecoveryResult(deleted,retained);
    }
    public record RecoveryResult(int deleted,int retained) {}
    @PreDestroy @Override public synchronized void close() {
        for(Stage stage:new ArrayList<>(active)) release(stage,false);
        closed=true;
    }
}
