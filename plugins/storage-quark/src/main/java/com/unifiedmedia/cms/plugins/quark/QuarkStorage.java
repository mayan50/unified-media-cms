package com.unifiedmedia.cms.plugins.quark;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.*;
import org.pf4j.Extension;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

@Extension
public final class QuarkStorage implements StorageProviderPlugin {
    static final String TYPE="QUARK";
    private final QuarkRuntime runtime;private final QuarkDownload.Downloader downloads;
    public QuarkStorage(){this(new QuarkRuntime(),new QuarkDownload.Network());}
    QuarkStorage(QuarkRuntime runtime,QuarkDownload.Downloader downloads){this.runtime=runtime;this.downloads=downloads;}
    public StorageProviderDefinition definition(){return new StorageProviderDefinition(TYPE,"夸克网盘","mdi-cloud-outline",
            new PluginConfigurationSpec(List.of(ConfigFieldDef.text("accountId","账号",""),ConfigFieldDef.secret("cookie","Cookie")),Set.of("accountId","cookie")),Set.of("accountId"),
            Set.of(LIST,READ,WRITE,DELETE,RENAME,SOURCE_MUTATION,CAPACITY),new StorageLoginDefinition(Set.of("qr","cookie"),Set.of("accountId","cookie"),"使用夸克手机App扫码确认。"));}
    public void validateConfiguration(Map<String,Object> ordinary,Set<String> secrets){if(!(ordinary.get("accountId") instanceof String account)||!account.matches("[a-zA-Z0-9_-]{1,100}"))throw new IllegalArgumentException("请先登录夸克账号");}
    public StorageLoginFlow beginLogin(String method,char[] input){return new QuarkLogin(runtime,method,input);}
    public StorageAdapter createAdapter(StoragePluginServices services){return new Adapter(services);}
    private record Location(QuarkRuntime.Entry entry,String path,List<StorageAdapter.DirectoryBreadcrumb> crumbs){String id(){return entry==null?"0":entry.id();}}
    private static List<String> segments(String path){
        if(path==null||!path.startsWith("/")||path.length()>8192||path.contains("\\")||path.contains(":")||path.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException("文件地址无效");
        var parts=Arrays.stream(path.split("/")).filter(s->!s.isEmpty()).toList();for(String part:parts)name(part);return parts;
    }
    private static void name(String value){if(value.isBlank()||value.length()>255||value.contains("/")||value.contains("\\")||Set.of(".","..").contains(value)||value.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException("文件名无效");}
    private Location resolve(QuarkRuntime.Session session,String path,boolean fresh) {
        var parts=segments(path);QuarkRuntime.Entry entry=null;String canonical="";var crumbs=new ArrayList<StorageAdapter.DirectoryBreadcrumb>();
        for(String part:parts) {
            if(entry!=null&&!entry.directory())throw new StorageProviderException(NOT_FOUND);
            String parent=entry==null?"0":entry.id();
            if(part.matches("[0-9a-fA-F]{32}")) {
                entry=session.info(part,parent,fresh);canonical+="/"+entry.id();
                if(entry.directory())crumbs.add(new StorageAdapter.DirectoryBreadcrumb(canonical,entry.name()));
                continue;
            }
            var rows=session.list(parent,fresh);
            var matches=rows.stream().filter(e->e.id().equals(part)).toList();if(matches.isEmpty())matches=rows.stream().filter(e->e.name().equals(part)).toList();
            if(matches.size()>1)throw new StorageProviderException(CONFLICT);if(matches.isEmpty())throw new StorageProviderException(NOT_FOUND);
            entry=matches.get(0);canonical+="/"+entry.id();if(entry.directory())crumbs.add(new StorageAdapter.DirectoryBreadcrumb(canonical,entry.name()));
        }
        return new Location(entry,canonical.isEmpty()?"/":canonical,List.copyOf(crumbs));
    }
    private QuarkRuntime.Entry fresh(QuarkRuntime.Session session,QuarkRuntime.Entry old){return session.info(old.id(),old.parent(),true);}
    private VfsFile file(StorageConnection node,QuarkRuntime.Entry entry,String path){return VfsFile.builder().storageNodeId(node.getId()).providerType(TYPE).remotePath(path).fileName(entry.name()).format(MediaFormat.fromExtension(entry.name())).isDirectory(entry.directory()).size(entry.size()).lastModifiedTime(entry.modified()).build();}
    private final class Adapter implements StorageAdapter {
        private final StoragePluginServices services;
        Adapter(StoragePluginServices services){this.services=services;}
        public String supports(){return TYPE;}
        public ListingSample listFiles(StorageConnection node,String path,long maxEntries){return runtime.session(node,services,s->{var location=resolve(s,path,false);if(location.entry()!=null&&!location.entry().directory())return ListingSample.complete(List.of(file(node,location.entry(),location.path())));var sample=s.list(location.id(),false,maxEntries);return new ListingSample(sample.entries().stream().map(e->file(node,e,(location.path().equals("/")?"":location.path())+"/"+e.id())).toList(),sample.total(),null,sample.truncated());});}
        public List<DirectoryBreadcrumb> directoryBreadcrumbs(StorageConnection node,String path){return runtime.session(node,services,s->resolve(s,path,false).crumbs());}
        public void refreshDirectory(StorageConnection node,String path){runtime.invalidate((String)node.getConfig().get("accountId"));}
        public String canonicalPath(StorageConnection node,String path){return runtime.session(node,services,s->{try{return resolve(s,path,false).path();}catch(StorageProviderException missing){if(missing.code()==NOT_FOUND)return path;throw missing;}});}
        public boolean exists(StorageConnection node,String path){return runtime.session(node,services,s->{try{resolve(s,path,true);return true;}catch(StorageProviderException missing){if(missing.code()==NOT_FOUND)return false;throw missing;}});}
        public ConnectionTestResult testConnection(StorageConnection node){return runtime.session(node,services,s->{s.verifyAccount();s.list("0",true);return ConnectionTestResult.ok("连接正常");});}
        public StorageMetrics getStorageMetrics(StorageConnection node){return runtime.session(node,services,s->s.cached("capacity",Duration.ofSeconds(60),()->{var data=s.api("/member","GET",Map.of("fetch_subscribe","false","_ch","home","fetch_identity","false"),null).path("data");long total=QuarkClient.number(data,"total_capacity"),used=QuarkClient.number(data,"use_capacity");if(total<0||used<0||used>total)throw new StorageProviderException(INVALID_RESPONSE);return new StorageMetrics(total,used,total-used);}));}
        public Path downloadToSandbox(StorageConnection node,VfsFile input,String task){return runtime.session(node,services,s->{
            var location=resolve(s,input.getRemotePath(),false);var entry=location.entry();if(entry==null||entry.directory())throw new StorageProviderException(NOT_FOUND);
            return borrowVerified(s,fresh(s,entry));
        });}
        /** 受限整件下载（FIX-01 复核七轮组1）：按权威 fresh 大小在取票与建暂存前原子取得
         *  共享暂存额度（覆盖已知大小、大小未知、扫描值偏小及并发竞争）；恰一份登记暂存直接
         *  落盘（不经文件缓存底本）；取消与失败（含部分写入）即清理，清理未完全成功经
         *  {@code cleanupDebtSink} 上报欠账。 */
        @Override public Path downloadExclusive(StorageConnection node,VfsFile input,String task,
                java.util.function.LongPredicate reserveBytes,
                java.util.function.Consumer<Path> cleanupDebtSink,
                Runnable cancellation){
            Runnable checkCancelled=cancellation==null?()->{}:cancellation;
            checkCancelled.run();
            return runtime.session(node,services,s->{
                checkCancelled.run();
                var location=resolve(s,input.getRemotePath(),false);var entry=location.entry();
                if(entry==null||entry.directory())throw new StorageProviderException(NOT_FOUND);
                var current=fresh(s,entry);
                if(reserveBytes!=null&&!reserveBytes.test(current.size()))throw new StorageProviderException(FILE_TOO_LARGE,
                        "夸克文件 "+current.size()+" 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                checkCancelled.run();
                Path staging=services.temporaryFiles().createStagingFile();
                try{
                    readVerified(s,current,staging,checkCancelled);
                    checkCancelled.run();
                    return staging;
                }catch(Exception failure){
                    releaseExclusive(staging,cleanupDebtSink);
                    if(failure instanceof RuntimeException runtimeEx)throw runtimeEx;
                    throw new StorageProviderException(UNAVAILABLE);
                }
            });
        }
        private void releaseExclusive(Path staging,java.util.function.Consumer<Path> cleanupDebtSink){
            try{
                if(!services.temporaryFiles().releaseFile(staging).complete()&&cleanupDebtSink!=null)
                    cleanupDebtSink.accept(staging);
            }catch(RuntimeException cleanupFailure){
                if(cleanupDebtSink!=null)cleanupDebtSink.accept(staging);
            }
        }
        private Path borrowVerified(QuarkRuntime.Session session,QuarkRuntime.Entry entry) {
            String identity=TYPE+":"+session.accountId+":"+entry.revision();
            return services.fileCache().acquire(new FileContentCache.ContentIdentity(QuarkClient.hash(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8),"SHA-256"),entry.name()),target->readVerified(session,entry,target,null));
        }
        private QuarkUpload.Fingerprint readVerified(QuarkRuntime.Session s,QuarkRuntime.Entry current,Path target,Runnable cancellation) {
            var reply=s.api("/file/download","POST",Map.of(),Map.of("fids",List.of(current.id()))).path("data");
            if(!reply.isArray()||reply.size()!=1)throw new StorageProviderException(INVALID_RESPONSE);
            var ticket=reply.get(0);String fid=QuarkClient.text(ticket,"fid");if(!fid.isBlank()&&!fid.equals(current.id()))throw new StorageProviderException(INVALID_RESPONSE);
            downloads.download(QuarkClient.downloadUri(QuarkClient.text(ticket,"download_url")),s.cookie,target,current.size(),cancellation);
            var hash=QuarkUpload.fingerprint(target);if(hash.size()!=current.size()||!current.sha1().isBlank()&&!hash.sha1().equalsIgnoreCase(current.sha1())||!current.md5().isBlank()&&!hash.md5().equalsIgnoreCase(current.md5()))throw new StorageProviderException(CONFLICT);
            if(!fresh(s,current).revision().equals(current.revision()))throw new StorageProviderException(CONFLICT);
            return hash;
        }
        public void uploadFromSandbox(StorageConnection node,Path input,String path){publishFromSandbox(node,input,path);}
        public String publishFromSandbox(StorageConnection node,Path input,String path){return publishFromSandbox(node,input,path,null);}
        public String publishFromSandbox(StorageConnection node,Path input,String path,String displayName){return runtime.session(node,services,s->{
            runtime.invalidate(s.accountId);
            try{
                var parts=segments(path);if(parts.isEmpty())throw new StorageProviderException(CONFLICT);
                String leaf=parts.get(parts.size()-1);Location parent=ensureParent(s,parts.subList(0,parts.size()-1));
                var before=s.list(parent.id(),true);var matches=before.stream().filter(e->e.id().equals(leaf)||e.name().equals(leaf)).toList();
                if(matches.size()>1||matches.size()==1&&matches.get(0).directory())throw new StorageProviderException(CONFLICT);
                var old=matches.isEmpty()?null:matches.get(0);String filename=old!=null?old.name():displayName==null?leaf:displayName;name(filename);
                var hash=QuarkUpload.fingerprint(input);
                if(old!=null&&old.size()==hash.size()&&(!old.sha1().isBlank()&&old.sha1().equalsIgnoreCase(hash.sha1())||!old.md5().isBlank()&&old.md5().equalsIgnoreCase(hash.md5())))return child(parent,old.id());
                String uploadId=QuarkUpload.upload(s,runtime.client,input,parent.id(),filename,hash);
                var previous=before.stream().map(QuarkRuntime.Entry::id).collect(java.util.stream.Collectors.toSet());
                var uploaded=s.list(parent.id(),true).stream().filter(e->!e.directory()&&!previous.contains(e.id())&&e.id().equals(uploadId)&&e.size()==hash.size()).toList();
                if(uploaded.size()!=1)throw new StorageProviderException(CONFLICT);
                var confirmed=uploaded.get(0);
                if(!confirmed.sha1().isBlank()&&!confirmed.sha1().equalsIgnoreCase(hash.sha1())||!confirmed.md5().isBlank()&&!confirmed.md5().equalsIgnoreCase(hash.md5()))throw new StorageProviderException(CONFLICT);
                // Quark listings may omit both hashes. Read back before accepting or replacing anything.
                if(confirmed.sha1().isBlank()&&confirmed.md5().isBlank()) {
                    Path verification=borrowVerified(s,confirmed);
                    try{if(!QuarkUpload.fingerprint(verification).equals(hash))throw new StorageProviderException(CONFLICT);}
                    finally{services.temporaryFiles().releaseFile(verification);}
                }
                if(old!=null&&!fresh(s,old).revision().equals(old.revision()))throw new StorageProviderException(CONFLICT);
                if(!confirmed.name().equals(filename)) {
                    // Quark rejects duplicate rename targets. Keep the verified old object until placement succeeds.
                    try {
                        if(old!=null)s.api("/file/rename","POST",Map.of(),Map.of("fid",old.id(),"file_name","UMC-"+UUID.randomUUID()+".bak"));
                        s.api("/file/rename","POST",Map.of(),Map.of("fid",confirmed.id(),"file_name",filename));
                        if(!fresh(s,confirmed).name().equals(filename))throw new StorageProviderException(CONFLICT);
                    } catch(RuntimeException placement) {
                        // A lost response may still have committed. Inspect once before restoring the old name.
                        QuarkRuntime.Entry observed;
                        try{observed=fresh(s,confirmed);}catch(RuntimeException recovery){placement.addSuppressed(recovery);throw placement;}
                        if(!observed.name().equals(filename)) {
                            if(old!=null)try{s.api("/file/rename","POST",Map.of(),Map.of("fid",old.id(),"file_name",old.name()));}
                            catch(RuntimeException recovery){placement.addSuppressed(recovery);}
                            throw placement;
                        }
                    }
                }
                if(old!=null)remove(s,old.id());
                return child(parent,uploaded.get(0).id());
            }finally{runtime.invalidate(s.accountId);}
        });}
        private Location ensureParent(QuarkRuntime.Session s,List<String> parts) {
            Location parent=new Location(null,"/",List.of());
            for(String segment:parts){
                var rows=s.list(parent.id(),false);var matches=rows.stream().filter(e->e.id().equals(segment)||e.name().equals(segment)).toList();
                if(matches.size()>1||matches.size()==1&&!matches.get(0).directory())throw new StorageProviderException(CONFLICT);
                if(matches.isEmpty()){
                    var created=s.api("/file","POST",Map.of(),Map.of("dir_init_lock",false,"dir_path","","file_name",segment,"pdir_fid",parent.id())).path("data");runtime.invalidate(s.accountId);
                    String id=QuarkClient.text(created,"fid");if(!id.matches("[a-zA-Z0-9_-]{1,100}"))throw new StorageProviderException(INVALID_RESPONSE);
                    var confirmed=s.info(id,parent.id(),true);
                    if(!confirmed.directory()||!confirmed.name().equals(segment))throw new StorageProviderException(CONFLICT);
                    matches=List.of(confirmed);
                }
                var entry=matches.get(0);var crumbs=new ArrayList<>(parent.crumbs());String next=child(parent,entry.id());crumbs.add(new DirectoryBreadcrumb(next,entry.name()));parent=new Location(entry,next,List.copyOf(crumbs));
            }
            return parent;
        }
        private String child(Location parent,String id){return (parent.path().equals("/")?"":parent.path())+"/"+id;}
        public boolean supportsSourceMutation(){return true;}
        public SourceRevision sourceRevision(StorageConnection node,String path){return runtime.session(node,services,s->{var entry=resolve(s,path,false).entry();if(entry==null||entry.directory())throw new StorageProviderException(NOT_FOUND);return new SourceRevision(fresh(s,entry).revision());});}
        public void deleteSource(StorageConnection node,String path,SourceRevision revision){mutate(node,path,null,revision);}
        public void renameSource(StorageConnection node,String path,String destination,SourceRevision revision){mutate(node,path,destination,revision);}
        public String renameSourceAndGetPath(StorageConnection node,String path,String destination,SourceRevision revision){return mutate(node,path,destination,revision);}
        public void delete(StorageConnection node,String path){runtime.session(node,services,s->{
            var entry=resolve(s,path,false).entry();if(entry==null)throw new StorageProviderException(NOT_FOUND);
            fresh(s,entry);
            try{remove(s,entry.id());return null;}finally{runtime.invalidate(s.accountId);}
        });}
        public void rename(StorageConnection node,String path,String newName){name(newName);var parts=segments(path);if(parts.isEmpty())throw new StorageProviderException(CONFLICT);mutate(node,path,(parts.size()==1?"":"/"+String.join("/",parts.subList(0,parts.size()-1)))+"/"+newName,null);}
        private String mutate(StorageConnection node,String path,String destination,SourceRevision revision){return runtime.session(node,services,s->{
            var location=resolve(s,path,false);var initial=location.entry();if(initial==null||initial.directory())throw new StorageProviderException(NOT_FOUND);
            var current=fresh(s,initial);if(revision!=null&&!revision.identity().equals(current.revision()))throw new StorageProviderException(CONFLICT);
            try{
                if(destination==null)remove(s,current.id());
                else {
                    var parts=segments(destination);if(parts.isEmpty())throw new StorageProviderException(CONFLICT);String filename=parts.get(parts.size()-1);
                    var parent=resolve(s,parts.size()==1?"/":"/"+String.join("/",parts.subList(0,parts.size()-1)),false);
                    if(!parent.id().equals(current.parent()))throw new StorageProviderException(CONFLICT);
                    if(s.list(parent.id(),true).stream().anyMatch(e->!e.id().equals(current.id())&&e.name().equals(filename)))throw new StorageProviderException(CONFLICT);
                    s.api("/file/rename","POST",Map.of(),Map.of("fid",current.id(),"file_name",filename));
                }
                return location.path();
            }finally{runtime.invalidate(s.accountId);}
        });}
        private void remove(QuarkRuntime.Session s,String id){s.api("/file/delete","POST",Map.of(),Map.of("action_type",1,"exclude_fids",List.of(),"filelist",List.of(id)));}
    }
}
