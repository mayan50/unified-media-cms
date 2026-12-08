package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.*;
import org.pf4j.Extension;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.Duration;
import java.net.URI;
import java.util.function.Function;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

@Extension
public final class Cloud115Storage implements StorageProviderPlugin {
    private static final System.Logger LOG=System.getLogger(Cloud115Storage.class.getName());
    private record DownloadTicket(URI uri,String accessCookie){@Override public String toString(){return "115DownloadTicket{***}";}}
    private record UploadIdentity(String userId,String key){@Override public String toString(){return "115UploadIdentity{***}";}}
    static final String TYPE="CLOUD115";
    private final Cloud115Runtime runtime;
    private final Cloud115Download.Downloader downloader;
    private final Cloud115Upload.Uploader uploader;
    public Cloud115Storage(){this(new Cloud115Runtime(),new Cloud115Download.Network());}
    Cloud115Storage(Cloud115Runtime runtime,Cloud115Download.Downloader downloader){this(runtime,downloader,new Cloud115Upload.Network());}
    Cloud115Storage(Cloud115Runtime runtime,Cloud115Download.Downloader downloader,Cloud115Upload.Uploader uploader){this.runtime=runtime;this.downloader=downloader;this.uploader=uploader;}
    public StorageProviderDefinition definition(){
        var fields=new ArrayList<>(List.of(ConfigFieldDef.text("accountId","账号",""),ConfigFieldDef.secret("cookie","Cookie")));
        fields.addAll(AccountRequests.systemSettings().fields());
        return new StorageProviderDefinition(TYPE,"115 云盘","mdi-cloud-outline",
            new PluginConfigurationSpec(fields,Set.of("accountId","cookie")),
            Set.of("accountId"),Set.of(LIST,READ,WRITE,DELETE,RENAME,SOURCE_MUTATION,CAPACITY,HASH_IMPORT,REQUEST_RATE_LIMIT),new StorageLoginDefinition(Set.of("qr","cookie"),Set.of("accountId","cookie"),"使用115手机App扫码确认。此处使用小程序会话，同类型已有登录可能被替换。"));
    }
    public void validateConfiguration(Map<String,Object> ordinary,Set<String> secrets){
        if(!(ordinary.get("accountId") instanceof String id)||!id.matches("[1-9][0-9]{0,24}"))throw new IllegalArgumentException("请先登录115账号");
        StorageRequestRateLimit.from(ordinary,AccountRequests.systemSettings());
    }
    public StorageLoginFlow beginLogin(String method,char[] input){return new Cloud115Login(runtime,method,input);}
    public StorageAdapter createAdapter(StoragePluginServices services){return new Adapter(services);}
    final class Adapter implements StorageAdapter {
        private final StoragePluginServices services;
        Adapter(StoragePluginServices services){this.services=services;}
        public String supports(){return TYPE;}
        @Override public void applyRequestRateLimit(StorageConnection node) {
            var config = node.getConfig();
            if (config.get("accountId") instanceof String account && !account.isBlank()) {
                runtime.requests.applyPolicy(account, node.getId(), runtime.policyFor(config),
                        StorageRequestRateLimit.revisionOf(config));
            }
        }
        /** 同账号多节点共用额度：身份即连接配置中的 115 账号 ID（零网络 IO）。 */
        @Override public String writeQuotaIdentity(StorageConnection node){return quotaIdentity(node);}
        @Override public String readQuotaIdentity(StorageConnection node){return quotaIdentity(node);}
        /** 账号限频冷却中不接受新写入：件留在队列等待，不失败不占线程。 */
        @Override public boolean writeAdmissible(StorageConnection node){
            return !(node.getConfig().get("accountId") instanceof String account)||!runtime.cooling(account);
        }
        /** 冷却解除时刻（无冷却返回 null）：写入闸门据此安排冷却结束后排队写入自行开工。 */
        @Override public java.time.Instant writeBlockedUntil(StorageConnection node){
            return node.getConfig().get("accountId") instanceof String account?runtime.coolingUntil(account):null;
        }
        private String quotaIdentity(StorageConnection node){
            return node.getConfig().get("accountId") instanceof String id&&!id.isBlank()?TYPE+":"+id:null;
        }
        public boolean supportsHashImport(){return true;}
        public boolean supportsHashImportBatch(){return true;}
        public HashImport.Batch openHashImportBatch(StorageConnection node,String directory){return new ImportBatch(node,directory);}
        private final class ImportBatch implements HashImport.Batch {
            private final StorageConnection node;private final String directory;
            private String indexKey="",indexDirectory="";
            private final List<Cloud115Client.Entry> index=new ArrayList<>(),pending=new ArrayList<>();
            ImportBatch(StorageConnection node,String directory){this.node=node;this.directory=directory;}
            public HashImport.Result importByHash(HashImport.Request request){return importHash(node,directory,request,this);}
            public void verify(){if(pending.isEmpty())return;withCookie(node,cookie->runtime.write(cookie,()->{
                for(String pid:pending.stream().map(Cloud115Client.Entry::parent).distinct().toList()){
                    var latest=runtime.list(cookie,pid,true);
                    for(var expected:pending)if(expected.parent().equals(pid)){
                        var matches=latest.stream().filter(e->e.name().equals(expected.name())).toList();
                        if(matches.size()!=1)throw new StorageProviderException(CONFLICT);
                        var actual=matches.get(0);
                        if(actual.directory()||!actual.id().equals(expected.id())||actual.size()!=expected.size()||!actual.sha1().equalsIgnoreCase(expected.sha1()))throw new StorageProviderException(CONFLICT);
                    }
                }
                pending.clear();return null;
            }));}
            public void close(){index.clear();pending.clear();}
        }
        public HashImport.Result importByHash(StorageConnection node,String directory,HashImport.Request request){return importHash(node,directory,request,null);}
        private HashImport.Result importHash(StorageConnection node,String directory,HashImport.Request request,ImportBatch batch){return withCookie(node,cookie->runtime.write(cookie,()->{
            String phase="resolve-directory";long started=System.nanoTime();
            try{
            var base=resolve(cookie,directory);if(base.entry()!=null&&!base.entry().directory())throw new StorageProviderException(NOT_FOUND);
            var parent=base;
            for(String segment:request.directories()){
                String parentId=parent.entry()==null?"0":parent.entry().id();
                var directories=runtime.list(cookie,parentId).stream().filter(e->e.name().equals(segment)).toList();
                if(directories.isEmpty()){
                    phase="create-directory";
                    com.fasterxml.jackson.databind.JsonNode createdReply;
                    try{createdReply=runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/files/add","POST",Map.of("pid",parentId,"cname",segment),cookie));}
                    catch(StorageProviderException e){runtime.changed(cookie,parentId);if(batch!=null&&batch.indexDirectory.equals(parentId))batch.indexDirectory="";throw e;}
                    String createdCid=extractCreatedDirectoryId(createdReply);
                    if(!createdCid.isEmpty()){
                        var createdEntry=new Cloud115Client.Entry(createdCid,parentId,segment,true,0,java.time.Instant.now().getEpochSecond(),"","");
                        runtime.addCachedDirectoryEntry(cookie,parentId,createdEntry);
                        if(batch!=null&&batch.indexDirectory.equals(parentId))batch.index.add(createdEntry);
                        directories=List.of(createdEntry);
                    }else{
                        runtime.changed(cookie,parentId);if(batch!=null&&batch.indexDirectory.equals(parentId))batch.indexDirectory="";
                        directories=runtime.list(cookie,parentId).stream().filter(e->e.name().equals(segment)).toList();
                    }
                }
                if(directories.size()!=1||!directories.get(0).directory())throw new StorageProviderException(CONFLICT);
                var entry=directories.get(0);var breadcrumbs=new ArrayList<>(parent.breadcrumbs());
                breadcrumbs.add(new DirectoryBreadcrumb((parent.path().equals("/")?"":parent.path())+"/"+entry.id(),entry.name()));
                parent=new Location(entry,List.copyOf(breadcrumbs));
            }
            String pid=parent.entry()==null?"0":parent.entry().id();
            phase="check-existing";
            if(batch!=null&&(!batch.indexDirectory.equals(pid)||!batch.indexKey.equals(runtime.key(cookie)))){
                var latest=runtime.list(cookie,pid,true);batch.index.clear();batch.index.addAll(latest);batch.indexDirectory=pid;batch.indexKey=runtime.key(cookie);
            }
            var matches=(batch==null?runtime.list(cookie,pid,true):batch.index).stream().filter(e->e.name().equals(request.name())).toList();
            if(!matches.isEmpty()){
                var same=matches.stream().filter(e->!e.directory()&&e.size()==request.size()&&e.sha1().equalsIgnoreCase(request.sha1())).toList();
                return new HashImport.Result(matches.size()==1&&same.size()==1?HashImport.Status.EXISTS:HashImport.Status.CONFLICT,
                        same.size()==1?(parent.path().equals("/")?"":parent.path())+"/"+same.get(0).id():null);
            }
            phase="upload-info";
            var info=runtime.requests.cached(runtime.key(cookie)+"upload-info",Duration.ofMinutes(5),()->runtime.read(cookie,()->{
                var reply=runtime.client.json("https://proapi.115.com/app/uploadinfo","GET",Map.of(),cookie);
                String uid=Cloud115Client.text(reply,"user_id","userid"),key=Cloud115Client.text(reply,"userkey");
                if(!uid.equals(Cloud115Client.account(cookie))||key.isBlank())throw new StorageProviderException(AUTH_REQUIRED);
                return new UploadIdentity(uid,key);
            }));
            var fields=Map.of("userid",info.userId(),"userkey",info.key(),"filename",request.name(),"filesize",Long.toString(request.size()),"fileid",request.sha1(),"target","U_1_"+pid);
            boolean mayHaveWritten=true;
            try{
                phase="hash-import";
                com.fasterxml.jackson.databind.JsonNode response;
                try{response=runtime.call(cookie,()->runtime.client.hashUpload(cookie,fields));}
                catch(StorageProviderException failure){
                    if(failure.connectionFailure()!=StorageProviderException.ConnectionFailure.NONE||failure.code()!=UNAVAILABLE&&failure.code()!=INVALID_RESPONSE||Thread.currentThread().isInterrupted())throw failure;
                    phase="reconcile-import";
                    var candidates=runtime.list(cookie,pid,true).stream().filter(e->e.name().equals(request.name())).toList();
                    if(candidates.size()==1){var found=candidates.get(0);
                        if(!found.directory()&&found.size()==request.size()&&found.sha1().equalsIgnoreCase(request.sha1())){
                            if(batch!=null)batch.index.add(found);
                            return new HashImport.Result(HashImport.Status.IMPORTED,(parent.path().equals("/")?"":parent.path())+"/"+found.id());
                        }
                    }
                    if(!candidates.isEmpty())throw new StorageProviderException(CONFLICT);
                    throw failure;
                }
                int status=response.path("status").asInt(-1);
                if(status==7){mayHaveWritten=false;return new HashImport.Result(HashImport.Status.NEEDS_SOURCE,null);}
                if(status==1){mayHaveWritten=false;return new HashImport.Result(HashImport.Status.NOT_FOUND,null);}
                if(status!=2){LOG.log(System.Logger.Level.WARNING,"115 hash import rejected: status={0}, statuscode={1}",status,response.path("statuscode").asInt(-1));throw new StorageProviderException(INVALID_RESPONSE);}
                phase="verify-import";
                String pickcode=Cloud115Client.text(response,"pickcode","pick_code");
                String receipt=Cloud115Client.text(response,"file_id","fid");
                if(!receipt.matches("[1-9][0-9]{0,24}"))receipt=Cloud115Client.receiptFileId(pickcode);
                if(!receipt.isEmpty()){
                    if(batch!=null){
                        var expected=new Cloud115Client.Entry(receipt,pid,request.name(),false,request.size(),0,request.sha1().toLowerCase(Locale.ROOT),pickcode);
                        batch.index.add(expected);batch.pending.add(expected);
                        return new HashImport.Result(HashImport.Status.IMPORTED,(parent.path().equals("/")?"":parent.path())+"/"+receipt);
                    }
                    try{
                        var found=runtime.fresh(cookie,new Cloud115Client.Entry(receipt,pid,request.name(),false,request.size(),0,request.sha1().toLowerCase(Locale.ROOT),pickcode));
                        return new HashImport.Result(HashImport.Status.IMPORTED,(parent.path().equals("/")?"":parent.path())+"/"+found.id());
                    }catch(StorageProviderException failure){
                        if(failure.code()!=NOT_FOUND&&failure.code()!=CONFLICT&&failure.code()!=INVALID_RESPONSE)throw failure;
                        LOG.log(System.Logger.Level.WARNING,"115 receipt verification fell back to directory: code={0}",failure.code());
                    }
                }
                var imported=runtime.list(cookie,pid,true).stream().filter(e->!e.directory()&&e.name().equals(request.name())&&e.size()==request.size()&&e.sha1().equalsIgnoreCase(request.sha1())).toList();
                if(imported.size()!=1)throw new StorageProviderException(CONFLICT);
                if(batch!=null)batch.index.add(imported.get(0));
                return new HashImport.Result(HashImport.Status.IMPORTED,(parent.path().equals("/")?"":parent.path())+"/"+imported.get(0).id());
            }finally{if(mayHaveWritten)runtime.changed(cookie,pid);}
            }catch(StorageProviderException failure){
                LOG.log(System.Logger.Level.WARNING,"115 hash import stopped: phase={0}, code={1}, elapsedMs={2}",phase,failure.code(),(System.nanoTime()-started)/1_000_000);
                throw failure;
            }
        }));}
        private <T>T withCookie(StorageConnection node,Function<String,T> operation){
            try(var secret=services.secrets().resolveSensitiveValue(node.getConfig().get("cookie")).orElseThrow(()->new StorageProviderException(AUTH_REQUIRED))){
                byte[] bytes=secret.copyBytes();char[] chars=new String(bytes,StandardCharsets.UTF_8).toCharArray();
                try{String cookie=Cloud115Client.cookie(chars);if(!Cloud115Client.account(cookie).equals(node.getConfig().get("accountId")))throw new StorageProviderException(AUTH_REQUIRED);runtime.key(cookie);return runtime.withNode(node.getId(),node.getConfig(),()->operation.apply(cookie));}
                finally{Arrays.fill(bytes,(byte)0);Arrays.fill(chars,'\0');}
            }
        }
        private List<String> segments(String address){
            if(address==null||address.isBlank()||address.equals("/"))return List.of();
            if(!address.startsWith("/")||address.length()>16384)throw new StorageProviderException(NOT_FOUND);
            var result=Arrays.asList(address.substring(1).split("/",-1));
            if(result.size()>64||result.stream().anyMatch(p->p.isBlank()||p.equals(".")||p.equals("..")||p.contains("\\")||p.codePoints().anyMatch(Character::isISOControl)))throw new StorageProviderException(INVALID_RESPONSE);
            return result;
        }
        private record Location(Cloud115Client.Entry entry,List<DirectoryBreadcrumb> breadcrumbs,boolean leafCreated){
            Location(Cloud115Client.Entry entry,List<DirectoryBreadcrumb> breadcrumbs){this(entry,breadcrumbs,false);}
            String path(){return breadcrumbs.isEmpty()?"/":breadcrumbs.get(breadcrumbs.size()-1).path();}
        }
        private static String extractCreatedDirectoryId(com.fasterxml.jackson.databind.JsonNode reply){
            if(reply==null||!reply.isObject())return "";
            String cid=Cloud115Client.text(reply,"cid","file_id");
            if(cid.isBlank()&&reply.path("data").isObject())cid=Cloud115Client.text(reply.path("data"),"cid","file_id");
            return cid.matches("[1-9][0-9]{0,24}")?cid:"";
        }
        private Location resolve(String cookie,String address){return resolve(cookie,address,false);}
        private Location resolve(String cookie,String address,boolean create){return resolve(cookie,address,create,false);}
        private Location resolve(String cookie,String address,boolean create,boolean browsing){
            var parts=segments(address);String parent="0",path="";Cloud115Client.Entry found=null;var breadcrumbs=new ArrayList<DirectoryBreadcrumb>();
            boolean leafCreated=false;
            for(int i=0;i<parts.size();i++){
                String part=parts.get(i);
                List<Cloud115Client.Entry> entries;
                try{entries=browsing?runtime.browse(cookie,parent):runtime.list(cookie,parent);}
                catch(StorageProviderException e){throw e.withOperation(StorageProviderException.Operation.CHECK_DIRECTORY);}
                var match=entries.stream().filter(e->e.id().equals(part)).toList();
                if(match.isEmpty())match=entries.stream().filter(e->e.name().equals(part)).toList();
                if(match.size()>1)throw new StorageProviderException(CONFLICT).withOperation(StorageProviderException.Operation.CHECK_DIRECTORY);
                boolean createdThis=false;
                if(match.isEmpty()&&create){
                    String currentParent=parent;name(part);
                    com.fasterxml.jackson.databind.JsonNode createdReply;
                    try{createdReply=runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/files/add","POST",Map.of("pid",currentParent,"cname",part),cookie));}
                    catch(StorageProviderException e){runtime.changed(cookie,currentParent);throw e.withOperation(StorageProviderException.Operation.CREATE_DIRECTORY);}
                    String createdCid=extractCreatedDirectoryId(createdReply);
                    if(!createdCid.isEmpty()){
                        var createdEntry=new Cloud115Client.Entry(createdCid,currentParent,part,true,0,java.time.Instant.now().getEpochSecond(),"","");
                        runtime.addCachedDirectoryEntry(cookie,currentParent,createdEntry);
                        match=List.of(createdEntry);
                        createdThis=true;
                    }else{
                        runtime.changed(cookie,currentParent);
                        try{match=runtime.list(cookie,parent).stream().filter(e->e.directory()&&e.name().equals(part)).toList();}
                        catch(StorageProviderException e){throw e.withOperation(StorageProviderException.Operation.CHECK_DIRECTORY);}
                        if(match.size()!=1)throw new StorageProviderException(CONFLICT).withOperation(StorageProviderException.Operation.CREATE_DIRECTORY);
                    }
                }
                if(match.isEmpty())throw new StorageProviderException(NOT_FOUND).withOperation(StorageProviderException.Operation.CHECK_DIRECTORY);found=match.get(0);
                if((create||i<parts.size()-1)&&!found.directory())throw new StorageProviderException(NOT_FOUND).withOperation(StorageProviderException.Operation.CHECK_DIRECTORY);
                parent=found.id();path+="/"+parent;breadcrumbs.add(new DirectoryBreadcrumb(path,found.name()));
                if(i==parts.size()-1)leafCreated=createdThis;
            }
            return new Location(found,List.copyOf(breadcrumbs),leafCreated);
        }
        private void name(String value){if(value.isBlank()||value.getBytes(StandardCharsets.UTF_8).length>255||value.contains("/")||value.contains("\\")||Set.of(".","..").contains(value)||value.codePoints().anyMatch(Character::isISOControl))throw new StorageProviderException(INVALID_RESPONSE);}
        @Override public String canonicalPath(StorageConnection node,String path){return withCookie(node,cookie->{try{return resolve(cookie,path).path();}catch(StorageProviderException e){if(e.code()==NOT_FOUND)return path;throw e;}});}
        private VfsFile file(StorageConnection node,Cloud115Client.Entry entry,String path){return VfsFile.builder().storageNodeId(node.getId()).providerType(TYPE).fileName(entry.name()).remotePath(path).isDirectory(entry.directory()).size(entry.size()).lastModifiedTime(entry.modified()*1000).build();}
        public ListingSample listFiles(StorageConnection node,String path,long maxEntries){return withCookie(node,cookie->{
            var location=resolve(cookie,path,false,true);var entry=location.entry();
            if(entry!=null&&!entry.directory())return ListingSample.complete(List.of(file(node,entry,location.path())));
            String base=entry==null?"":location.path();
            // 采样列举：count 第一页免费可得并如实上报；超预算只取前缀样本，不逐页拉全量，避免无谓消耗账号限流额度。
            var sample=runtime.browse(cookie,entry==null?"0":entry.id(),maxEntries);
            return new ListingSample(sample.entries().stream().map(e->file(node,e,base+"/"+e.id())).toList(),sample.total(),null,sample.truncated());
        });}
        public List<DirectoryBreadcrumb> directoryBreadcrumbs(StorageConnection node,String path){return withCookie(node,cookie->resolve(cookie,path,false,true).breadcrumbs());}
        public boolean exists(StorageConnection node,String path){return withCookie(node,cookie->{try{resolve(cookie,path);return true;}catch(StorageProviderException e){if(e.code()==NOT_FOUND)return false;throw e;}});}
        public ConnectionTestResult testConnection(StorageConnection node){return withCookie(node,cookie->{runtime.verify(cookie);return ConnectionTestResult.ok("连接正常");});}
        public StorageMetrics getStorageMetrics(StorageConnection node){return withCookie(node,cookie->runtime.requests.cached(runtime.key(cookie)+"capacity",Duration.ofSeconds(60),()->{
            var reply=runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/files/index_info","GET",Map.of(),cookie));
            var space=reply.path("data").path("space_info");long[] values=new long[3];
            try{
                var fields=List.of("all_total","all_use","all_remain");
                for(int i=0;i<fields.size();i++)values[i]=new java.math.BigDecimal(Cloud115Client.text(space.path(fields.get(i)),"size")).longValueExact();
            }catch(NumberFormatException|ArithmeticException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
            if(values[0]<0||values[1]<0||values[2]<0||values[1]>values[0]||values[2]>values[0])throw new StorageProviderException(INVALID_RESPONSE);
            return new StorageMetrics(values[0],values[1],values[2]);
        }));}
        public void refreshDirectory(StorageConnection node,String path){withCookie(node,cookie->{segments(path);runtime.refresh(cookie);return null;});}
        /** 已知数字对象 ID 的文件直查（FIX-01 复核七轮组2）：先按缓存解析父目录，再直查
         *  get_info 核对 file_id、parent_id 与扫描文件名（防止外部改名后误用），避免为定位
         *  单文件而重扫大目录全部兄弟项；若为名称路径、缺失或需要列表摘要补充，无缝回退既有
         *  resolve+fresh 路径。 */
        private Cloud115Client.Entry resolveFreshFile(String cookie,String address,String expectedName,boolean requireDigestAndPickcode){
            var parts=segments(address);
            if(!parts.isEmpty()){
                String leaf=parts.get(parts.size()-1);
                if(leaf.matches("[1-9][0-9]{0,24}")){
                    String parentAddress=parts.size()==1?"/":"/"+String.join("/",parts.subList(0,parts.size()-1));
                    var parent=resolve(cookie,parentAddress);
                    String pid=parent.entry()==null?"0":parent.entry().id();
                    var direct=runtime.directInfo(cookie,leaf,pid);
                    if(direct.isPresent()){
                        var entry=direct.get();
                        if(expectedName!=null&&!expectedName.isBlank()&&!expectedName.equals(leaf)&&!entry.name().equals(expectedName)){
                            runtime.refresh(cookie);
                            throw new StorageProviderException(CONFLICT);
                        }
                        if(!requireDigestAndPickcode||(!entry.pickcode().isBlank()&&entry.sha1().matches("[0-9a-f]{40}")))
                            return entry;
                    }
                }
            }
            var current=resolve(cookie,address).entry();
            if(current==null||current.directory())throw new StorageProviderException(NOT_FOUND);
            var fresh=runtime.fresh(cookie,current,true);
            String digest=fresh.sha1().isBlank()&&requireDigestAndPickcode?current.sha1():fresh.sha1();
            return digest.equals(fresh.sha1())?fresh:new Cloud115Client.Entry(fresh.id(),fresh.parent(),fresh.name(),false,fresh.size(),fresh.modified(),digest,fresh.pickcode());
        }
        public Path downloadToSandbox(StorageConnection node,VfsFile file,String taskId){
            if(file.getStorageNodeId()!=null&&!file.getStorageNodeId().equals(node.getId())||file.getProviderType()!=null&&!TYPE.equals(file.getProviderType()))throw new StorageProviderException(INVALID_RESPONSE);
            return withCookie(node,cookie->{
                var entry=resolveFreshFile(cookie,file.getRemotePath(),file.getFileName(),true);
                String expectedDigest=entry.sha1();
                if(entry.pickcode().isBlank()||!expectedDigest.matches("[0-9a-f]{40}"))throw new StorageProviderException(INVALID_RESPONSE);
                String version="cloud115:"+Cloud115Client.account(cookie)+":"+entry.id()+":"+expectedDigest+":"+entry.size();
                var identity=new FileContentCache.ContentIdentity(Cloud115Client.digest(version),entry.name());
                return services.fileCache().acquire(identity,destination->{
                    downloadWithBoundedRetry(cookie,downloadTicket(cookie,entry,expectedDigest),destination,entry);
                    if(Files.size(destination)!=entry.size()||!sha1(destination).equals(expectedDigest)){runtime.refresh(cookie);throw new StorageProviderException(CONFLICT);}
                });
            });
        }
        /** 受限整件下载（FIX-01 复核六轮组2，宿主整理暂存共享预算下的固化输入专用）：
         *  写入前按 get_info 的<b>权威大小</b>经 {@code reserveBytes} 原子取得共享暂存额度——
         *  取不到即零取票、零建暂存、零写盘拒绝（FILE_TOO_LARGE，覆盖已知大小、大小未知、
         *  扫描值偏小及并发竞争）；恰一份<b>登记暂存文件</b>直接落盘（不经文件缓存）；
         *  取消与失败（含部分写入）即清理，清理未完全成功经 {@code cleanupDebtSink} 交回宿主登记欠账。 */
        @Override public Path downloadExclusive(StorageConnection node,VfsFile file,String taskId,
                java.util.function.LongPredicate reserveBytes,
                java.util.function.Consumer<Path> cleanupDebtSink,
                Runnable cancellation){
            if(file.getStorageNodeId()!=null&&!file.getStorageNodeId().equals(node.getId())||file.getProviderType()!=null&&!TYPE.equals(file.getProviderType()))throw new StorageProviderException(INVALID_RESPONSE);
            Runnable checkCancelled=cancellation==null?()->{}:cancellation;
            checkCancelled.run();
            return withCookie(node,cookie->{
                checkCancelled.run();
                var entry=resolveFreshFile(cookie,file.getRemotePath(),file.getFileName(),true);
                String expectedDigest=entry.sha1();
                if(entry.pickcode().isBlank()||!expectedDigest.matches("[0-9a-f]{40}"))throw new StorageProviderException(INVALID_RESPONSE);
                if(reserveBytes!=null&&!reserveBytes.test(entry.size()))throw new StorageProviderException(FILE_TOO_LARGE,
                        "远端文件 "+entry.size()+" 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                checkCancelled.run();
                var staging=services.temporaryFiles().createStagingFile();
                try{
                    downloadWithBoundedRetry(cookie,downloadTicket(cookie,entry,expectedDigest),staging,entry,checkCancelled);
                    checkCancelled.run();
                    if(Files.size(staging)!=entry.size()||!sha1(staging).equals(expectedDigest)){runtime.refresh(cookie);throw new StorageProviderException(CONFLICT);}
                    return staging;
                }catch(Exception failure){
                    releaseExclusive(staging,cleanupDebtSink);
                    if(failure instanceof RuntimeException runtime)throw runtime;
                    throw new StorageProviderException(UNAVAILABLE);
                }
            });
        }
        /** 受限下载失败收口：清理已建（可能部分写入）的暂存文件——无论欠账上报器
         *  在场与否都先尝试清理（失败即清理是硬契约，不得因 sink 缺席而整段跳过）；
         *  未完全清理或清理自身故障、且上报器在场时，把登记路径交回宿主登记欠账
         *  （登记保留、清理重试可回收）。 */
        private void releaseExclusive(Path staging,java.util.function.Consumer<Path> cleanupDebtSink){
            try{
                if(!services.temporaryFiles().releaseFile(staging).complete()&&cleanupDebtSink!=null)
                    cleanupDebtSink.accept(staging);
            }catch(RuntimeException cleanupFailure){
                if(cleanupDebtSink!=null)cleanupDebtSink.accept(staging);
            }
        }
        private DownloadTicket downloadTicket(String cookie,Cloud115Client.Entry entry,String expectedDigest){
            return runtime.requests.cached(runtime.key(cookie)+"download:"+entry.id()+":"+expectedDigest,Duration.ofSeconds(30),()->{
                Cloud115Client.JsonReply result;
                var reply=Cloud115Client.JSON.createObjectNode();
                if(entry.size()<=200L*1024*1024){result=runtime.call(cookie,()->runtime.client.jsonReply("https://webapi.115.com/files/download","GET",Map.of("pickcode",entry.pickcode()),cookie));reply.setAll((com.fasterxml.jackson.databind.node.ObjectNode)result.data());}
                else{
                    var envelope=Cloud115Cipher.encode(("{\"pickcode\":\""+entry.pickcode()+"\"}").getBytes(StandardCharsets.UTF_8));
                    try{
                        result=runtime.call(cookie,()->runtime.client.jsonReply("https://webapi.115.com/files/download","POST",Map.of("data",envelope.data()),cookie));
                        var decoded=Cloud115Client.JSON.readTree(Cloud115Cipher.decode(result.data().path("data").asText(),envelope.key()));
                        if(decoded==null||!decoded.isObject())throw new StorageProviderException(INVALID_RESPONSE);reply.setAll((com.fasterxml.jackson.databind.node.ObjectNode)decoded);
                    }catch(java.io.IOException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
                    finally{Arrays.fill(envelope.key(),(byte)0);}
                }
                var data=reply.path("data");String value=Cloud115Client.text(reply,"file_url","url");if(value.isBlank())value=Cloud115Client.text(data,"file_url","url");
                if(value.isBlank()&&data.isObject())for(var row:data){value=Cloud115Client.text(row,"file_url","url");if(value.isBlank())value=row.path("url").path("url").asText("");if(!value.isBlank())break;}
                return new DownloadTicket(Cloud115Download.checked(value),result.accessCookie());
            });
        }
        /** CDN 传输对「已分类为暂时失败」的读取做有限重试（仅一次）：连接失败或已确认的读取
         *  超时；限频、授权、内容冲突一律不重试，继续走既有冷却/裁决路径。下载票在缓存
         *  有效期内复用，不额外消耗取票额度。 */
        private void downloadWithBoundedRetry(String cookie,DownloadTicket ticket,Path destination,Cloud115Client.Entry entry){
            downloadWithBoundedRetry(cookie,ticket,destination,entry,null);
        }
        private void downloadWithBoundedRetry(String cookie,DownloadTicket ticket,Path destination,Cloud115Client.Entry entry,Runnable cancellation){
            for(int attempt=0;;attempt++){
                try{runtime.transfer(cookie,()->{downloader.download(ticket.uri(),cookie,destination,entry.size(),ticket.accessCookie(),cancellation);return null;});return;}
                catch(StorageProviderException failure){
                    if(attempt>=1||failure.code()!=UNAVAILABLE
                            ||failure.connectionFailure()==StorageProviderException.ConnectionFailure.NONE&&!failure.confirmedTimeout()
                            ||Thread.currentThread().isInterrupted())throw failure;
                    LOG.log(System.Logger.Level.WARNING,"115 CDN 下载分类为暂时失败（连接失败/读取超时），在既有账号节流下重试一次");
                }
            }
        }
        /** 提供方侧实时核对：数字 ID 定位器直查 get_info（验证对象 ID、父目录、大小与 SHA-1，
         *  不再为了定位单对象而重复逐级列目录）；非 ID 地址或缺失回退 resolve+fresh。 */
        @Override public java.util.Optional<Boolean> verifyContent(StorageConnection node,String address,java.nio.file.Path sameInput){
            return withCookie(node,cookie->{
                var fresh=resolveFreshFile(cookie,address,null,false);
                try{
                    if(fresh.size()!=Files.size(sameInput))return java.util.Optional.of(false);
                    if(fresh.sha1().isBlank())return java.util.Optional.empty();
                    return java.util.Optional.of(fresh.sha1().equalsIgnoreCase(sha1(sameInput)));
                }
                catch(Exception failure){throw new StorageProviderException(UNAVAILABLE);}
            });
        }
        /** 低成本核对目标现有文件：仅调一次 get_info，零下载；大小不同或返回 SHA-1 时可直接得出内容结论，
         *  未返回 SHA-1 时令 contentMatches=null（绝不盲目下载整件）。 */
        @Override public java.util.Optional<ExistingTargetInfo> inspectExistingTarget(StorageConnection node,String address,Path sameInput){
            return withCookie(node,cookie->{
                var parts=segments(address);
                if(parts.isEmpty())return java.util.Optional.empty();
                String leaf=parts.get(parts.size()-1);
                String parentAddress=parts.size()==1?"/":"/"+String.join("/",parts.subList(0,parts.size()-1));
                Cloud115Client.Entry fresh;
                String canonicalIdentity;
                if(leaf.matches("[1-9][0-9]{0,24}")){
                    try{fresh=resolveFreshFile(cookie,address,null,false);}
                    catch(StorageProviderException notFound){
                        if(notFound.code()==NOT_FOUND)return java.util.Optional.empty();
                        throw notFound;
                    }
                    if(fresh.directory())return java.util.Optional.empty();
                    var parent=resolve(cookie,parentAddress,false);
                    String prefix=parent.entry()==null?"":parent.path();
                    canonicalIdentity=prefix+"/"+fresh.id();
                }else{
                    Location parent;
                    try{parent=resolve(cookie,parentAddress,false);}
                    catch(StorageProviderException notFound){
                        if(notFound.code()==NOT_FOUND)return java.util.Optional.empty();
                        throw notFound;
                    }
                    if(parent.entry()==null&&parts.size()>1)return java.util.Optional.empty();
                    String pid=parent.entry()==null?"0":parent.entry().id();
                    String prefix=parent.entry()==null?"":parent.path();
                    // 按可读文件名检查目标时实时刷新目标父目录，确保捕获「同名但已替换为另一对象 ID」的并发变更
                    var entries=runtime.list(cookie,pid,true);
                    var matches=entries.stream().filter(e->!e.directory()&&e.name().equals(leaf)).toList();
                    if(matches.isEmpty())return java.util.Optional.empty();
                    if(matches.size()>1)throw new StorageProviderException(CONFLICT);
                    var live=matches.get(0);
                    fresh=sameInput!=null&&live.sha1().isBlank()?runtime.fresh(cookie,live,false):live;
                    canonicalIdentity=prefix+"/"+fresh.id();
                }
                java.time.Instant modified=fresh.modified()>0?java.time.Instant.ofEpochSecond(fresh.modified()):null;
                Boolean same=null;
                try{
                    if(sameInput!=null&&Files.isRegularFile(sameInput)){
                        long inputSize=Files.size(sameInput);
                        if(fresh.size()!=inputSize)same=Boolean.FALSE;
                        else if(!fresh.sha1().isBlank())same=fresh.sha1().equalsIgnoreCase(sha1(sameInput));
                    }
                }catch(Exception ignored){same=null;}
                return java.util.Optional.of(new ExistingTargetInfo(fresh.size(),modified,same,canonicalIdentity));
            });
        }
        private static String normalizeAttemptToken(String token) {
            if (token == null) return "";
            String cleaned = token.replaceAll("[^A-Za-z0-9]", "");
            return cleaned.length() > 16 ? cleaned.substring(0, 16) : cleaned;
        }
        static String stagedUploadName(String finalName, String attemptToken) {
            String token = normalizeAttemptToken(attemptToken);
            if (token.isEmpty()) return finalName;
            String candidate = ".umc-" + token + "-" + finalName;
            if (candidate.length() <= 240) return candidate;
            int dot = finalName.lastIndexOf('.');
            String ext = dot > 0 && finalName.length() - dot <= 16 ? finalName.substring(dot) : "";
            String prefix = ".umc-" + token + "-";
            int keep = Math.max(1, 240 - prefix.length() - ext.length());
            return prefix + finalName.substring(0, Math.min(keep, finalName.length())) + ext;
        }
        private void renameStagedToFinal(String cookie, String pid, String fileId, String finalName) {
            var current = runtime.list(cookie, pid, true);
            if (current.stream().anyMatch(e -> !e.id().equals(fileId) && e.name().equals(finalName))) {
                throw new StorageProviderException(CONFLICT);
            }
            runtime.call(cookie, () -> runtime.client.json(
                    "https://webapi.115.com/files/batch_rename", "POST",
                    Map.of("files_new_name[" + fileId + "]", finalName), cookie));
        }
        /** 中断上传后的因果对账：
         *  1. 优先按已落库的 confirmedLocator（对象 ID）找回同一对象，核对目标目录、身份与内容；
         *     已改名则直接返回，仍为暂存名则在确认无目标冲突后继续改名。
         *  2. 未落库对象 ID 时，仅认领携带本次 attemptToken 暂存名且大小/SHA-1 一致的唯一对象；
         *     确认无目标冲突后先经 identified 落库对象 ID，再执行改名。
         *  3. 目标文件名已被其他对象占用时保留双方文件并抛出 CONFLICT，绝不覆盖或误认领他人文件。 */
        @Override public java.util.Optional<String> reconcileInterruptedUpload(
                StorageConnection node, String plannedDestination, Path sameInput,
                String attemptToken, String confirmedLocator,
                java.util.function.Consumer<String> identified) {
            if (plannedDestination == null || plannedDestination.isBlank()) return java.util.Optional.empty();
            String token = normalizeAttemptToken(attemptToken);
            boolean hasConfirmed = confirmedLocator != null && !confirmedLocator.isBlank();
            if (!hasConfirmed && token.isEmpty()) return java.util.Optional.empty();
            return withCookie(node, cookie -> runtime.write(cookie, () -> {
                String mutatedPid = null;
                try {
                    var parts = segments(plannedDestination);
                    if (parts.isEmpty()) return java.util.Optional.empty();
                    String leaf = parts.get(parts.size() - 1);
                    String parentAddr = parts.size() == 1 ? "/" : "/" + String.join("/", parts.subList(0, parts.size() - 1));
                    var parent = resolve(cookie, parentAddr, false);
                    if (parent.entry() == null && parts.size() > 1) return java.util.Optional.empty();
                    String pid = parent.entry() == null ? "0" : parent.entry().id();
                    String prefix = parent.path().equals("/") ? "" : parent.path();
                    String stagedName = token.isEmpty() ? "" : stagedUploadName(leaf, token);
                    long size;
                    String hash;
                    try { size = Files.size(sameInput); hash = sha1(sameInput); }
                    catch (Exception e) { throw new StorageProviderException(UNAVAILABLE).withOperation(StorageProviderException.Operation.VERIFY_TARGET); }

                    if (hasConfirmed) {
                        Cloud115Client.Entry fresh;
                        try {
                            fresh = resolveFreshFile(cookie, confirmedLocator, null, false);
                        } catch (StorageProviderException notFound) {
                            if (notFound.code() == NOT_FOUND) return java.util.Optional.empty();
                            throw notFound.withOperation(StorageProviderException.Operation.VERIFY_TARGET);
                        }
                        if (fresh.directory() || !pid.equals(fresh.parent())
                                || fresh.size() != size || !fresh.sha1().equalsIgnoreCase(hash)) {
                            return java.util.Optional.empty();
                        }
                        String canonical = prefix + "/" + fresh.id();
                        if (leaf.equals(fresh.name())) {
                            return java.util.Optional.of(canonical);
                        }
                        if (!stagedName.isEmpty() && !stagedName.equals(fresh.name())) {
                            return java.util.Optional.empty();
                        }
                        mutatedPid = pid;
                        try {
                            renameStagedToFinal(cookie, pid, fresh.id(), leaf);
                        } catch (StorageProviderException spe) {
                            throw spe.withOperation(StorageProviderException.Operation.VERIFY_TARGET);
                        }
                        return java.util.Optional.of(canonical);
                    }

                    var entries = runtime.list(cookie, pid, true);
                    var stagedMatches = entries.stream()
                            .filter(e -> !e.directory() && e.name().equals(stagedName)
                                    && e.size() == size && e.sha1().equalsIgnoreCase(hash))
                            .toList();
                    if (stagedMatches.size() != 1) return java.util.Optional.empty();
                    var match = stagedMatches.get(0);
                    if (entries.stream().anyMatch(e -> !e.id().equals(match.id()) && e.name().equals(leaf))) {
                        throw new StorageProviderException(CONFLICT).withOperation(StorageProviderException.Operation.VERIFY_TARGET);
                    }
                    String canonical = prefix + "/" + match.id();
                    if (identified != null) identified.accept(canonical);
                    mutatedPid = pid;
                    try {
                        runtime.call(cookie, () -> runtime.client.json(
                                "https://webapi.115.com/files/batch_rename", "POST",
                                Map.of("files_new_name[" + match.id() + "]", leaf), cookie));
                    } catch (StorageProviderException spe) {
                        throw spe.withOperation(StorageProviderException.Operation.VERIFY_TARGET);
                    }
                    return java.util.Optional.of(canonical);
                } finally {
                    if (mutatedPid != null) runtime.changed(cookie, mutatedPid);
                }
            }));
        }
        public void uploadFromSandbox(StorageConnection node,Path file,String address){publishFromSandbox(node,file,address);}
        public String publishFromSandbox(StorageConnection node,Path file,String address){return publishFromSandbox(node,file,address,null);}
        public String publishFromSandbox(StorageConnection node,Path file,String address,String fileName){
            return publish(node,file,address,fileName,null,null);
        }
        @Override public String publishWithLocator(StorageConnection node,Path file,String address,java.util.function.Consumer<String> identified){
            return publish(node,file,address,null,null,Objects.requireNonNull(identified));
        }
        @Override public String publishWithAttemptToken(StorageConnection node,Path file,String address,String attemptToken,java.util.function.Consumer<String> identified){
            return publish(node,file,address,null,attemptToken,Objects.requireNonNull(identified));
        }
        private String publish(StorageConnection node,Path file,String address,String fileName,String attemptToken,
                               java.util.function.Consumer<String> identified){return withCookie(node,cookie->runtime.write(cookie,()->{
            String mutatedPid=null;
            StorageProviderException.Operation op=StorageProviderException.Operation.CHECK_DIRECTORY;
            try{
                var parts=segments(address);if(parts.isEmpty())throw new StorageProviderException(INVALID_RESPONSE);
                String leaf=parts.get(parts.size()-1);var parent=resolve(cookie,parts.size()==1?"/":"/"+String.join("/",parts.subList(0,parts.size()-1)),true);
                String pid=parent.entry()==null?"0":parent.entry().id();
                // 新建目录拿到了回执 cid 时该目录必然为空，直接省去一次空目录列举；已有目录仅对目标父目录做一次实时列举核对同名冲突。
                var entries=parent.leafCreated()?List.<Cloud115Client.Entry>of():runtime.list(cookie,pid,true);
                var matches=entries.stream().filter(e->e.id().equals(leaf)||e.name().equals(leaf)).toList();
                if(matches.size()>1)throw new StorageProviderException(CONFLICT);
                var old=matches.isEmpty()?null:matches.get(0);if(old!=null&&old.directory())throw new StorageProviderException(CONFLICT);
                String filename=old==null?(fileName==null?leaf:fileName):old.name();name(filename);long size=Files.size(file);String hash=sha1(file);
                var original=old==null?null:runtime.fresh(cookie,old);
                if(identified!=null&&original!=null&&(!original.id().equals(leaf)
                        ||original.size()==size&&original.sha1().equals(hash)))throw new StorageProviderException(CONFLICT);
                String prefix=parent.path().equals("/")?"":parent.path();
                if(original!=null&&original.size()==size&&original.sha1().equals(hash))return prefix+"/"+original.id();
                // 全新创建的空目录内零同名风险，直接用正式名上传（省去改名前列举与 batch_rename 两次请求）；
                // 已有目录仍沿用 attemptToken 暂存名，保证丢回执时绝不误认他人同名文件。
                boolean useStagedName=identified!=null&&original==null&&!parent.leafCreated()&&!normalizeAttemptToken(attemptToken).isEmpty();
                String uploadName=useStagedName?stagedUploadName(filename,attemptToken):filename;
                op=StorageProviderException.Operation.UPLOAD;
                var policy=runtime.call(cookie,()->runtime.client.json("https://uplb.115.com/3.0/sampleinitupload.php","POST",Map.of("filename",uploadName,"target","U_1_"+pid,"filesize",Long.toString(size)),cookie));
                var before=entries.stream().map(Cloud115Client.Entry::id).collect(java.util.stream.Collectors.toSet());
                mutatedPid=pid;
                com.fasterxml.jackson.databind.JsonNode reply;
                try{
                    reply=runtime.transfer(cookie,()->uploader.upload(policy,file,uploadName));
                }catch(StorageProviderException failure){
                    if((useStagedName||(identified!=null&&parent.leafCreated()))&&failure.connectionFailure()==StorageProviderException.ConnectionFailure.NONE
                            &&(failure.code()==UNAVAILABLE||failure.code()==INVALID_RESPONSE)
                            &&!Thread.currentThread().isInterrupted()){
                        try{
                            var reconciled=runtime.list(cookie,pid,true).stream()
                                    .filter(e->!before.contains(e.id())&&!e.directory()
                                            &&e.name().equals(uploadName)&&e.size()==size&&e.sha1().equalsIgnoreCase(hash))
                                    .toList();
                            if(reconciled.size()==1){
                                String path=prefix+"/"+reconciled.get(0).id();
                                identified.accept(path);
                                if(useStagedName)renameStagedToFinal(cookie,pid,reconciled.get(0).id(),filename);
                                return path;
                            }
                        }catch(RuntimeException ignored){/* 立即对账不可达时保留原始上传失败，交由跨重试按 attemptToken 对账 */}
                    }
                    throw failure.withOperation(StorageProviderException.Operation.UPLOAD);
                }
                var receipt=reply.path("data");
                String uploadedId=Cloud115Client.text(receipt,"file_id","fid");
                if(uploadedId.isBlank())uploadedId=Cloud115Client.text(reply,"file_id","fid");
                if(!uploadedId.isBlank()&&(!uploadedId.matches("[0-9]{1,32}")||before.contains(uploadedId)))
                    throw new StorageProviderException(CONFLICT);
                if(identified!=null&&original==null&&!uploadedId.isBlank()){
                    String path=prefix+"/"+uploadedId;
                    identified.accept(path);
                    if(useStagedName){
                        op=StorageProviderException.Operation.VERIFY_TARGET;
                        renameStagedToFinal(cookie,pid,uploadedId,filename);
                    }
                    // The publisher now verifies this exact object and owns the failed-confirmation retry.
                    return path;
                }
                op=StorageProviderException.Operation.VERIFY_TARGET;
                String receiptId=uploadedId;
                // Metadata writes confirm their own receipts. A known object ID needs no parent-directory rescan.
                var confirmed = receiptId.isBlank() ? null : runtime.directInfo(cookie, receiptId, pid).orElse(null);
                if (confirmed != null && (!confirmed.name().equals(uploadName) || confirmed.size() != size
                        || !confirmed.sha1().isBlank() && !confirmed.sha1().equalsIgnoreCase(hash))) {
                    throw new StorageProviderException(CONFLICT);
                }
                if (confirmed == null || confirmed.sha1().isBlank() || confirmed.pickcode().isBlank()) {
                    var uploaded = runtime.list(cookie, pid, true).stream()
                            .filter(e -> !before.contains(e.id()) && !e.directory()
                                    && (receiptId.isBlank() || e.id().equals(receiptId))
                                    && e.name().equals(uploadName) && e.size() == size && e.sha1().equalsIgnoreCase(hash))
                            .toList();
                    if (uploaded.size() != 1) throw new StorageProviderException(CONFLICT);
                    confirmed = runtime.fresh(cookie, uploaded.get(0));
                }
                if(original!=null){
                    if(!original.equals(runtime.fresh(cookie,original)))throw new StorageProviderException(CONFLICT);
                    runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/rb/delete","POST",Map.of("fid",original.id(),"pid",pid),cookie));
                }
                String path=prefix+"/"+confirmed.id();
                if(identified!=null)identified.accept(path);
                if(useStagedName)renameStagedToFinal(cookie,pid,confirmed.id(),filename);
                return path;
            }catch(StorageProviderException known){throw known.operation()==StorageProviderException.Operation.NONE?known.withOperation(op):known;}
            catch(Exception failure){
                // 分类与 CDN 下载一致：连接失败带连接证据、读取/写入超时带确认超时证据；
                // 原始报文（可能含签名 URL、表单数据）只留在插件内部，不进入异常文本。
                var classified=Cloud115Download.classified(failure,0);
                if(classified.code()==UNAVAILABLE&&classified.connectionFailure()==StorageProviderException.ConnectionFailure.NONE&&!classified.confirmedTimeout())
                    throw new StorageProviderException(UNAVAILABLE,"上传数据传输失败（原因未分类）").withOperation(op);
                throw classified.withOperation(op);
            }
            finally{if(mutatedPid!=null)runtime.changed(cookie,mutatedPid);}
        }));}
        public boolean supportsSourceMutation(){return true;}
        public SourceRevision sourceRevision(StorageConnection node,String address){return withCookie(node,cookie->{var e=resolve(cookie,address).entry();if(e==null||e.directory())throw new StorageProviderException(NOT_FOUND);return revision(runtime.fresh(cookie,e));});}
        private SourceRevision revision(Cloud115Client.Entry e){return new SourceRevision(Cloud115Client.digest(e.id()+":"+e.parent()+":"+e.name()+":"+e.sha1()+":"+e.size()+":"+e.modified()));}
        public void deleteSource(StorageConnection node,String address,SourceRevision expected){mutate(node,address,null,expected);}
        @Override
        public Optional<String> emptyDirectoryIdentity(StorageConnection node, String address) {
            return withCookie(node, cookie -> Optional.ofNullable(resolve(cookie, address).entry())
                    .filter(Cloud115Client.Entry::directory).map(this::directoryIdentity));
        }

        @Override
        public boolean deleteEmptyDirectory(StorageConnection node, String address, String expectedIdentity) {
            return withCookie(node, cookie -> runtime.write(cookie, () -> {
                runtime.changed(cookie);
                Cloud115Client.Entry directory;
                try {
                    directory = resolve(cookie, address).entry();
                } catch (StorageProviderException failure) {
                    if (failure.code() == NOT_FOUND) return true;
                    throw failure;
                }
                if (directory == null || !directory.directory()
                        || !directoryIdentity(directory).equals(expectedIdentity)
                        || !runtime.list(cookie, directory.id(), true).isEmpty()) return false;
                runtime.call(cookie, () -> runtime.client.json("https://webapi.115.com/rb/delete", "POST",
                        Map.of("fid", directory.id(), "pid", directory.parent()), cookie));
                runtime.changed(cookie, directory.parent());
                return true;
            }));
        }

        private String directoryIdentity(Cloud115Client.Entry directory) {
            return Cloud115Client.digest(directory.id() + ":" + directory.parent() + ":" + directory.name());
        }

        public void renameSource(StorageConnection node,String address,String destination,SourceRevision expected){mutate(node,address,destination,expected);}
        public String renameSourceAndGetPath(StorageConnection node,String address,String destination,SourceRevision expected){return mutate(node,address,destination,expected);}
        public void delete(StorageConnection node,String address){mutate(node,address,null,null);}
        public void rename(StorageConnection node,String address,String newName){var parts=segments(address);if(parts.isEmpty())throw new StorageProviderException(NOT_FOUND);name(newName);mutate(node,address,(parts.size()==1?"":"/"+String.join("/",parts.subList(0,parts.size()-1)))+"/"+newName,null);}
        private String mutate(StorageConnection node,String address,String destination,SourceRevision expected){return withCookie(node,cookie->runtime.write(cookie,()->{
            if(expected==null)runtime.changed(cookie);
            try{
                var location=resolve(cookie,address);var entry=location.entry();if(entry==null)throw new StorageProviderException(NOT_FOUND);
                if(!entry.directory())entry=runtime.fresh(cookie,entry);else if(expected!=null)throw new StorageProviderException(CONFLICT);
                if(expected!=null&&!expected.equals(revision(entry)))throw new StorageProviderException(CONFLICT);
                final var current=entry;
                if(destination==null)runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/rb/delete","POST",Map.of("fid",current.id(),"pid",current.parent()),cookie));
                else{
                    var target=segments(destination);if(target.isEmpty())throw new StorageProviderException(INVALID_RESPONSE);String filename=target.get(target.size()-1);name(filename);
                    String parentAddress=target.size()==1?"/":"/"+String.join("/",target.subList(0,target.size()-1));var parent=resolve(cookie,parentAddress);
                    if(!current.parent().equals(parent.entry()==null?"0":parent.entry().id()))throw new StorageProviderException(INVALID_RESPONSE);
                    if(runtime.list(cookie,current.parent(),true).stream().anyMatch(e->!e.id().equals(current.id())&&e.name().equals(filename)))throw new StorageProviderException(CONFLICT);
                    runtime.call(cookie,()->runtime.client.json("https://webapi.115.com/files/batch_rename","POST",Map.of("files_new_name["+current.id()+"]",filename),cookie));
                }
                return location.path();
            }finally{runtime.changed(cookie);}
        }));}

    }
    private static String sha1(Path file)throws Exception{var digest=java.security.MessageDigest.getInstance("SHA-1");try(var stream=Files.newInputStream(file)){byte[] buffer=new byte[65536];for(int n;(n=stream.read(buffer))!=-1;)digest.update(buffer,0,n);}return HexFormat.of().formatHex(digest.digest());}
}
