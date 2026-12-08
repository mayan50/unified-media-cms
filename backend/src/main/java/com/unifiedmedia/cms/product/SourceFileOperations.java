package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Explicit file-manager operations. References are protection checks, never deletion targets. */
@Service
public class SourceFileOperations {
    public enum Action { RENAME, DELETE }
    public record Request(UUID storageNodeId,String directory,List<String> paths,Action action,String newName) {}
    public record DirectoryEntry(String path,String name,boolean directory,Long size) {}
    public record Item(String path,String name,String destination,boolean allowed,String reason,boolean directory,
                       Integer fileCount,Integer directoryCount,List<DirectoryEntry> entries) {
        public Item(String path,String name,String destination,boolean allowed,String reason) {this(path,name,destination,allowed,reason,false,null,null,List.of());}
    }
    public record Preview(String token,Action action,List<Item> items) {}
    public record Outcome(String path,boolean completed,String reason,String destination,String name) {
        public Outcome(String path,boolean completed,String reason){this(path,completed,reason,null,null);}
    }
    public record Result(List<Outcome> items) {}
    private record FilePlan(Item item,StorageAdapter.SourceRevision revision,LocalSourceDirectory.Snapshot tree) {
        FilePlan(Item item,StorageAdapter.SourceRevision revision) {this(item,revision,null);}
    }
    private record Plan(UUID nodeId,String connection,Action action,List<FilePlan> files,Instant expires) {
        @Override public String toString(){return "SourceFilePlan{connection=***, files=***}";}
    }
    private record Reference(UUID nodeId,String address) {}
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final JdbcTemplate jdbc;
    private final PublicationTargetLock publication;
    private final TransactionTemplate transaction;
    private final Path contentRoot,temporaryRoot,secretRoot;
    private final Map<String,Plan> plans=new ConcurrentHashMap<>();
    public SourceFileOperations(StorageNodeRepository nodes,StorageAdapterRegistry adapters,JdbcTemplate jdbc,
            PublicationTargetLock publication,PlatformTransactionManager manager,
            @Value("${cms.content.root:${cms.data-root}/content}") String contentRoot,
            @Value("${cms.resources.temporary-root:${cms.data-root}/resources}") String temporaryRoot,
            @Value("${cms.security.secrets.key-file:${cms.data-root}/local-secrets/master.key}") String keyFile) {
        this.nodes=nodes;this.adapters=adapters;this.jdbc=jdbc;this.publication=publication;
        this.transaction=new TransactionTemplate(manager);
        this.contentRoot=Path.of(contentRoot).toAbsolutePath().normalize();
        this.temporaryRoot=Path.of(temporaryRoot).toAbsolutePath().normalize();
        this.secretRoot=keyFile==null||keyFile.isBlank()?Path.of("data/local-secrets").toAbsolutePath().normalize():Path.of(keyFile).toAbsolutePath().normalize().getParent();
    }
    public Result submit(Request request){return execute(prepare(request,false).token());}
    public Preview preview(Request request){return prepare(request,true);}
    private Preview prepare(Request request,boolean inspect) {
        if(request==null||request.storageNodeId()==null||request.action()==null||request.paths()==null||request.paths().isEmpty()||request.paths().size()>200)
            throw bad("请选择1至200个文件");
        if(request.action()==Action.RENAME&&request.paths().size()!=1)throw bad("重命名仅支持单个文件");
        StorageNode node=node(request.storageNodeId(),false);requireWritable(node);
        var adapter=adapters.getAdapter(node.getProviderType());
        if(!adapter.supportsSourceMutation())throw bad("当前存储暂不支持安全的原件重命名和删除");
        String directory=StoragePaths.directory(node,request.directory());
        String newName=request.action()==Action.RENAME?name(request.newName()):null;
        var files=new ArrayList<FilePlan>();var seen=new HashSet<String>();
        for(String raw:request.paths()) {
            String path=StoragePaths.resource(node,raw);StoragePaths.requireFile(node,path);
            String parent=path.substring(0,path.lastIndexOf('/'));
            if(parent.isEmpty())parent="/";
            if(!StoragePaths.directory(node,parent).equals(directory)||!seen.add(path))throw bad("仅可操作当前目录中明确选中的不同文件");
            String leaf=path.substring(path.lastIndexOf('/')+1);
            String destination=newName==null?null:StoragePaths.join(node,directory,newName);
            if(path.equals(destination))throw bad("新名称与当前名称相同");
            boolean isDirectory="LOCAL".equals(node.getProviderType())&&Files.isDirectory(Path.of(path),LinkOption.NOFOLLOW_LINKS);
            if(isDirectory&&!inspect)throw bad("文件夹操作须先预览完整范围并明确确认");
            if(isDirectory) {
                LocalSourceDirectory.Snapshot tree=null;
                try {
                    tree=LocalSourceDirectory.inspect(path);
                    var guards=protections();
                    protect(node,path,true,guards);
                    for(var entry:tree.entries())protect(node,entry.path(),entry.directory(),guards);
                    if(destination!=null){protect(node,destination,true,guards);if(Files.exists(Path.of(destination),LinkOption.NOFOLLOW_LINKS))throw bad("同名文件或目录已存在，不能覆盖");}
                    files.add(new FilePlan(directoryItem(path,leaf,destination,true,null,tree),null,tree));
                }catch(RuntimeException unavailable){files.add(new FilePlan(directoryItem(path,leaf,destination,false,safeReason(unavailable),tree),null,tree));}
                continue;
            }
            if(!inspect){files.add(new FilePlan(new Item(path,leaf,destination,true,null),null));continue;}
            try {
                protect(node,path);
                if(destination!=null){protect(node,destination);if(adapter.exists(node,destination))throw bad("同名文件已存在，不能覆盖");}
                files.add(new FilePlan(new Item(path,leaf,destination,true,null),adapter.sourceRevision(node,path)));
            }catch(RuntimeException unavailable){files.add(new FilePlan(new Item(path,leaf,destination,false,safeReason(unavailable)),null));}
        }
        plans.entrySet().removeIf(entry->!entry.getValue().expires().isAfter(Instant.now()));
        if(plans.size()>=128)throw bad("待确认操作过多，请关闭旧窗口后稍后重试");
        String token=UUID.randomUUID().toString();
        plans.put(token,new Plan(node.getId(),connection(node),request.action(),List.copyOf(files),Instant.now().plusSeconds(600)));
        return new Preview(token,request.action(),files.stream().map(FilePlan::item).toList());
    }
    public Result execute(String token) {
        var plan=token==null?null:plans.remove(token);
        if(plan==null||!plan.expires().isAfter(Instant.now()))throw bad("确认已失效或已使用，请重新选择文件");
        var outcomes=new ArrayList<Outcome>();
        for(var file:plan.files()) {
            if(!file.item().allowed()){outcomes.add(new Outcome(file.item().path(),false,file.item().reason()));continue;}
            try {
                var before=node(plan.nodeId(),false);String[] destination={null};
                publication.run(before,file.item().path(),()->{
                    Runnable apply=()->transaction.executeWithoutResult(status->{
                        StorageNode current=node(plan.nodeId(),true);requireWritable(current);
                        if(!connection(current).equals(plan.connection()))throw bad("存储连接已变化，请重新确认");
                        if(file.tree()!=null) {
                            var guards=protections();
                            protect(current,file.item().path(),true,guards);
                            for(var entry:file.tree().entries())protect(current,entry.path(),entry.directory(),guards);
                            if(plan.action()==Action.DELETE)LocalSourceDirectory.delete(file.item().path(),file.tree());
                            else {
                                protect(current,file.item().destination(),true,guards);
                                if(Files.exists(Path.of(file.item().destination()),LinkOption.NOFOLLOW_LINKS))throw bad("同名文件或目录已存在，不能覆盖");
                                LocalSourceDirectory.rename(file.item().path(),file.item().destination(),file.tree());
                                destination[0]=file.item().destination();
                            }
                            return;
                        }
                        protect(current,file.item().path());
                        var adapter=adapters.getAdapter(current.getProviderType());
                        var revision=file.revision()==null?adapter.sourceRevision(current,file.item().path()):file.revision();
                        if(plan.action()==Action.DELETE)adapter.deleteSource(current,file.item().path(),revision);
                        else {
                            protect(current,file.item().destination());
                            if(adapter.exists(current,file.item().destination()))throw bad("同名文件已存在，不能覆盖");
                            destination[0]=adapter.renameSourceAndGetPath(current,file.item().path(),file.item().destination(),revision);
                        }
                    });
                    if(file.item().destination()==null)apply.run();
                    else publication.run(before,file.item().destination(),apply);
                });
                outcomes.add(new Outcome(file.item().path(),true,null,destination[0],destination[0]==null?null:file.item().destination().substring(file.item().destination().lastIndexOf('/')+1)));
            }catch(RuntimeException failure){outcomes.add(new Outcome(file.item().path(),false,safeReason(failure)));}
        }
        return new Result(List.copyOf(outcomes));
    }
    private StorageNode node(UUID id,boolean lock){return (lock?nodes.lockResourceConnection(id):nodes.findById(id)).orElseThrow(()->bad("存储连接不存在"));}
    private static String connection(StorageNode node){return node.getProviderType()+"\n"+node.getConnectionConfig();}
    private static void requireWritable(StorageNode node){if(Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))throw bad("存储连接只读或正在维护，不能修改原件");}
    private static Item directoryItem(String path,String name,String destination,boolean allowed,String reason,LocalSourceDirectory.Snapshot tree) {
        var entries=tree==null?List.<DirectoryEntry>of():tree.entries().stream().map(e->new DirectoryEntry(e.path(),e.name(),e.directory(),e.size())).toList();
        return new Item(path,name,destination,allowed,reason,true,(int)entries.stream().filter(e->!e.directory()).count(),
                (int)entries.stream().filter(DirectoryEntry::directory).count(),entries);
    }
    private void protect(StorageNode node,String address) {protect(node,address,false);}
    private record Protections(List<Reference> references,List<Reference> active) {}
    private Protections protections() {
        var references=jdbc.query("""
            SELECT storage_node_id,remote_path AS address FROM asset_files
            UNION SELECT storage_node_id,relative_path FROM asset_attachments
            UNION SELECT storage_node_id,resource_address FROM cover_background_resources
            UNION SELECT storage_node_id,file_path FROM trash_files WHERE status IN ('PENDING','STAGED')
            UNION SELECT CAST(setting_value->>'storageNodeId' AS uuid),setting_value->>'path' FROM app_settings WHERE setting_key='managed_resource_location'
            """,(rs,n)->new Reference(rs.getObject(1,UUID.class),rs.getString(2)));
        var active=jdbc.query("SELECT r.input_storage_node_id_snapshot,t.file_path FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id WHERE t.status IN ('QUEUED','PENDING','RUNNING','PENDING_ARBITRATION') AND r.input_storage_node_id_snapshot IS NOT NULL",
                (rs,n)->new Reference(rs.getObject(1,UUID.class),rs.getString(2)));
        active.addAll(jdbc.query("SELECT input_storage_node_id_snapshot,input_path_snapshot FROM pipeline_runs WHERE status IN ('QUEUED','RUNNING','CANCELLING','PENDING_ARBITRATION') AND input_storage_node_id_snapshot IS NOT NULL AND input_path_snapshot IS NOT NULL",
                (rs,n)->new Reference(rs.getObject(1,UUID.class),rs.getString(2))));
        return new Protections(references,active);
    }
    private void protect(StorageNode node,String address,boolean directory) {protect(node,address,directory,protections());}
    private void protect(StorageNode node,String address,boolean directory,Protections protection) {
        if("LOCAL".equals(node.getProviderType()))for(Path root:List.of(contentRoot,temporaryRoot,secretRoot))
            if(localPath(address).startsWith(localPath(root.toString()))||directory&&localPath(root.toString()).startsWith(localPath(address)))throw bad("这是系统受管位置，不能从原件入口修改");
        for(var ref:protection.references()) {
            var owner=nodes.findById(ref.nodeId()).orElseThrow(()->bad("资源引用无法核对，未修改文件"));
            boolean local="LOCAL".equals(node.getProviderType())&&"LOCAL".equals(owner.getProviderType());
            boolean remote=!"LOCAL".equals(node.getProviderType())&&!"LOCAL".equals(owner.getProviderType());
            boolean equal=local?localPath(address).equals(localPath(ref.address())):remote&&StoragePaths.remote(address).equals(StoragePaths.remote(ref.address()));
            // Existing file aliases include hard links. Missing resources still protect their address.
            if(local&&!equal)try{equal=Files.exists(Path.of(address))&&Files.exists(Path.of(ref.address()))&&Files.isSameFile(Path.of(address),Path.of(ref.address()));}
                catch(Exception unavailable){throw bad("文件引用无法核对，未修改文件");}
            if(directory&&local&&localPath(ref.address()).startsWith(localPath(address)))throw bad("目录包含受管资源，不能从原件入口修改");
            if(equal)throw bad("该文件与受管成果共用地址或实体，不能从原件入口修改");
            if(local&&localPath(address).startsWith(localPath(ref.address()))&&Files.isDirectory(Path.of(ref.address())))throw bad("这是系统受管位置，不能从原件入口修改");
            if(remote&&adapters.sameRemoteConnection(node,owner)&&StoragePaths.remote(address).startsWith(StoragePaths.remote(ref.address())+"/"))throw bad("这是系统受管位置，不能从原件入口修改");
        }
        // Protect in-flight inputs, including their local aliases, without modifying their records.
        for(var ref:protection.active()){var owner=nodes.findById(ref.nodeId()).orElseThrow(()->bad("活动任务输入无法核对"));
            boolean local="LOCAL".equals(node.getProviderType())&&"LOCAL".equals(owner.getProviderType());
            boolean same=local?localPath(address).startsWith(localPath(ref.address())):
                !"LOCAL".equals(node.getProviderType())&&!"LOCAL".equals(owner.getProviderType())&&(StoragePaths.remote(address).equals(StoragePaths.remote(ref.address()))||StoragePaths.remote(address).startsWith(StoragePaths.remote(ref.address())+"/"));
            if(!same&&directory&&local)same=localPath(ref.address()).startsWith(localPath(address));
            if(!same&&local&&Files.exists(Path.of(address))&&Files.exists(Path.of(ref.address())))same=adapters.sameResource(node,address,owner,ref.address());
            if(same)throw bad("文件仍被未结束的任务使用，请先结束任务");}
    }
    private static Path localPath(String value){try{Path path=Path.of(value).toAbsolutePath().normalize();
        if(Files.exists(path))return path.toRealPath();
        if(path.getParent()!=null&&Files.exists(path.getParent()))return path.getParent().toRealPath().resolve(path.getFileName());
        return path;
    }catch(Exception failure){throw bad("本地文件位置无法核对");}}
    private static String name(String value){if(value==null||value.isBlank()||value.length()>255||value.equals(".")||value.equals("..")||value.contains("/")||value.contains("\\")||value.chars().anyMatch(c->c<32||c==127))throw bad("请输入有效文件名，不含目录或换行");return value;}
    private static String safeReason(RuntimeException failure){
        if(failure instanceof ResponseStatusException safe)return safe.getReason();
        // Adapter messages are fixed local strings; never echo transport/vendor exceptions.
        if(failure.getClass()==IllegalArgumentException.class||failure.getClass()==IllegalStateException.class)return failure.getMessage();
        return "操作未完成，请刷新目录核对文件与权限";
    }
    private static ResponseStatusException bad(String reason){return new ResponseStatusException(HttpStatus.CONFLICT,reason);}
}
