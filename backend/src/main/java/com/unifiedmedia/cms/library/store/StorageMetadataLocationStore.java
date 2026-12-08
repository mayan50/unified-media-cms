package com.unifiedmedia.cms.library.store;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Metadata IO over the same storage adapters as file management; no separate cloud client. */
public final class StorageMetadataLocationStore implements MetadataLocationStore {
    private static final long MAX_METADATA_BYTES=32L*1024*1024;
    private final StorageNode node;
    private final StorageAdapter adapter;
    private final String root;
    public StorageMetadataLocationStore(StorageNode node,StorageAdapter adapter,String root) {
        this.node=node;this.adapter=adapter;this.root=StoragePaths.directory(node,root);
    }
    @Override public String kind(){return "storage-"+node.getProviderType().toLowerCase(Locale.ROOT);}
    @Override public boolean isAvailable(){return adapter.exists(node,root);}
    private String[] parts(String relative) {
        if(relative==null||relative.startsWith("/")||relative.contains("\\")||relative.contains("://"))throw new IllegalArgumentException("资料相对路径无效");
        if(relative.isEmpty())return new String[0];
        String[] parts=relative.split("/",-1);
        for(String part:parts)if(part.isBlank()||part.equals(".")||part.equals("..")||part.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException("资料相对路径越界");
        return parts;
    }
    /** Resolve names against the current directory; exported manifests never need old remote IDs. */
    public Optional<VfsFile> locate(String relative) {
        String current=root;VfsFile found=null;String[] parts=parts(relative);
        for(int i=0;i<parts.length;i++) {
            String segment=parts[i];
            var matches=adapter.listFiles(node,current).stream().filter(f->segment.equals(f.getFileName())
                    ||f.getRemotePath().substring(f.getRemotePath().lastIndexOf('/')+1).equals(segment)).toList();
            if(matches.isEmpty())return Optional.empty();
            if(matches.size()!=1)throw new IllegalStateException("目录中存在同名冲突，无法确定资料: "+relative);
            found=matches.get(0);if(i<parts.length-1&&!found.isDirectory())return Optional.empty();current=found.getRemotePath();
        }
        return Optional.ofNullable(found);
    }
    /** Convert an adapter locator to names relative to this current root (including remote ID paths). */
    public String relativePath(String address) {
        String canonicalRoot=adapter.canonicalPath(node,root).replaceAll("/+$","");
        if(!address.startsWith(canonicalRoot+"/"))throw new IllegalArgumentException("文件不在所选库目录内");
        String suffix=address.substring(canonicalRoot.length()+1);
        if("LOCAL".equalsIgnoreCase(node.getProviderType())){parts(suffix);return suffix;}
        String current=canonicalRoot;var names=new ArrayList<String>();
        for(String segment:suffix.split("/")) {
            var matches=adapter.listFiles(node,current).stream().filter(file->segment.equals(file.getFileName())
                    ||segment.equals(file.getRemotePath().substring(file.getRemotePath().lastIndexOf('/')+1))).toList();
            if(matches.size()!=1)throw new IllegalStateException("文件定位缺失或存在同名冲突");
            var match=matches.get(0);names.add(match.getFileName());current=match.getRemotePath();
        }
        String relative=String.join("/",names);parts(relative);return relative;
    }
    @Override public boolean exists(String relative){return locate(relative).filter(f->!f.isDirectory()).isPresent();}
    @Override public byte[] read(String relative) {
        var file=locate(relative).filter(f->!f.isDirectory()).orElseThrow(()->new IllegalArgumentException("资料文件不存在: "+relative));
        if(file.getSize()!=null&&file.getSize()>MAX_METADATA_BYTES)throw new IllegalArgumentException("资料文件超过32MiB");
        Path local=adapter.downloadToSandbox(node,file,"library-metadata");
        // Adapter downloads may be shared, managed cache entries; their lifetime remains with that cache.
        try{if(Files.size(local)>MAX_METADATA_BYTES)throw new IllegalArgumentException("资料文件超过32MiB");return Files.readAllBytes(local);}
        catch(IOException error){throw new UncheckedIOException("资料读取失败",error);}
    }
    private void writable(){if(Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException("资料存储只读或正在维护");}
    @Override public void write(String relative,byte[] bytes) {
        writable();parts(relative);if(bytes.length>MAX_METADATA_BYTES)throw new IllegalArgumentException("资料文件超过32MiB");
        Path temporary=null;
        try{temporary=Files.createTempFile("umc-metadata-",".tmp");Files.write(temporary,bytes);
            adapter.publishFromSandbox(node,temporary,StoragePaths.join(node,root,relative),relative.substring(relative.lastIndexOf('/')+1));
        }catch(com.unifiedmedia.cms.storage.spi.StorageProviderException error){
            System.getLogger(StorageMetadataLocationStore.class.getName()).log(System.Logger.Level.WARNING,
                    "Metadata publish stopped: provider={0}, file={1}, code={2}, operation={3}",
                    node.getProviderType(),relative.substring(relative.lastIndexOf('/')+1),error.code(),error.operation());
            throw error;
        }catch(IOException error){throw new UncheckedIOException("资料写入失败",error);}
        finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(IOException error){throw new UncheckedIOException("资料临时文件清理失败",error);}}
    }
    @Override public void delete(String relative){writable();locate(relative).ifPresent(f->adapter.delete(node,f.getRemotePath()));}
    @Override public List<String> list(String prefix) {
        parts(prefix);String start=root;
        if(!prefix.isEmpty()){var found=locate(prefix);if(found.isEmpty())return List.of();if(!found.get().isDirectory())return List.of(prefix);start=found.get().getRemotePath();}
        record Directory(String path,String relative){}
        var pending=new ArrayDeque<Directory>();pending.add(new Directory(start,prefix));var visited=new HashSet<String>();var result=new ArrayList<String>();
        while(!pending.isEmpty()){
            var directory=pending.removeFirst();if(!visited.add(directory.path()))continue;
            for(var file:adapter.listFiles(node,directory.path())){
                String relative=directory.relative().isEmpty()?file.getFileName():directory.relative()+"/"+file.getFileName();parts(relative);
                if(file.isDirectory())pending.addLast(new Directory(file.getRemotePath(),relative));else result.add(relative);
            }
        }
        result.sort(String::compareTo);return result;
    }
}
