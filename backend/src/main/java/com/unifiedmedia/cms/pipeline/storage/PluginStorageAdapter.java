package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability;
import java.util.*;
import java.nio.file.Path;
import java.util.function.Supplier;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Host capability/read-only/lifetime guard. Drivers never decide whether host policy can be bypassed. */
final class PluginStorageAdapter implements StorageAdapter {
 private final StorageProviderRegistry registry;private final StorageProviderRegistry.Extension owner;
 private final StorageAdapter delegate;private final PluginRuntimeGate runtime;
 PluginStorageAdapter(StorageProviderRegistry registry,StorageProviderRegistry.Extension owner,StorageAdapter delegate,PluginRuntimeGate runtime){
  this.registry=registry;this.owner=owner;this.delegate=Objects.requireNonNull(delegate);this.runtime=runtime;
  if(!owner.definition().type().equals(delegate.supports()))throw new IllegalArgumentException("存储驱动与声明类型不一致");
 }
 private boolean has(Capability capability){return owner.definition().capabilities().contains(capability);}
 private <T>T call(Capability capability,StorageConnection node,boolean write,Supplier<T> operation){
  return runtime.call(()->{
   if(registry.capture().get(supports())!=owner)throw new IllegalStateException("存储插件已变化，请重试");
   if(!supports().equals(node.getProviderType())||Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException("存储连接当前不可用");
   if(!has(capability))throw new UnsupportedOperationException("该存储不支持此操作");
   if(write&&Boolean.TRUE.equals(node.getIsReadonly()))throw new IllegalStateException("只读存储不能写入");
   try{return operation.get();}
   catch(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException cancelled){throw cancelled;}
   catch(java.util.concurrent.CancellationException cancelled){throw cancelled;}
   catch(StorageProviderException known){throw known;}
   catch(RuntimeException failure){throw new StorageProviderException(UNAVAILABLE);}
  });
 }
 private void run(Capability cap,StorageConnection node,Runnable operation){call(cap,node,true,()->{operation.run();return null;});}
 @Override public String supports(){return owner.definition().type();}
 @Override public boolean isLocalZeroCopy(){return delegate.isLocalZeroCopy();}
 @Override public boolean requiresRemoteQuota(){return delegate.requiresRemoteQuota();}
 @Override public boolean isCloudStorage(){return delegate.isCloudStorage();}
 @Override public void applyRequestRateLimit(StorageConnection n){delegate.applyRequestRateLimit(n);}
 @Override public WatchCapabilities watchCapabilities(){return delegate.watchCapabilities();}
 @Override public boolean supportsHashImport(){return has(HASH_IMPORT)&&delegate.supportsHashImport();}
 @Override public boolean supportsHashImportBatch(){return has(HASH_IMPORT)&&delegate.supportsHashImportBatch();}
 // 三段身份透传：纯配置/进程内状态读取，零网络 IO，不经能力闸门包装。
 @Override public String writeQuotaIdentity(StorageConnection n){return delegate.writeQuotaIdentity(n);}
 @Override public String readQuotaIdentity(StorageConnection n){return delegate.readQuotaIdentity(n);}
 @Override public boolean writeAdmissible(StorageConnection n){return delegate.writeAdmissible(n);}
 // 冷却解除时刻透传（复核二轮）：闸门据此安排冷却结束后的自行唤醒。
 @Override public java.time.Instant writeBlockedUntil(StorageConnection n){return delegate.writeBlockedUntil(n);}
 @Override public com.unifiedmedia.cms.storage.spi.HashImport.Result importByHash(StorageConnection n,String directory,com.unifiedmedia.cms.storage.spi.HashImport.Request request){
  return call(HASH_IMPORT,n,true,()->checkedHashResult(n,delegate.importByHash(n,directory,request)));
 }
 private com.unifiedmedia.cms.storage.spi.HashImport.Result checkedHashResult(StorageConnection n,com.unifiedmedia.cms.storage.spi.HashImport.Result result){
   if(result==null||result.status()==null)throw new StorageProviderException(INVALID_RESPONSE);
   if(result.path()!=null)StoragePaths.resource(n,result.path());
   if(java.util.Set.of(com.unifiedmedia.cms.storage.spi.HashImport.Status.IMPORTED,com.unifiedmedia.cms.storage.spi.HashImport.Status.EXISTS).contains(result.status())&&result.path()==null)throw new StorageProviderException(INVALID_RESPONSE);
   return result;
 }
 @Override public com.unifiedmedia.cms.storage.spi.HashImport.Batch openHashImportBatch(StorageConnection n,String directory){
  var batch=call(HASH_IMPORT,n,true,()->{var result=delegate.openHashImportBatch(n,directory);if(result==null)throw new StorageProviderException(INVALID_RESPONSE);return result;});
  return new com.unifiedmedia.cms.storage.spi.HashImport.Batch(){
   public com.unifiedmedia.cms.storage.spi.HashImport.Result importByHash(com.unifiedmedia.cms.storage.spi.HashImport.Request request){return call(HASH_IMPORT,n,true,()->checkedHashResult(n,batch.importByHash(request)));}
   public void verify(){call(HASH_IMPORT,n,false,()->{batch.verify();return null;});}
   public void close(){batch.close();}
  };
 }
 @Override public ListingSample listFiles(StorageConnection n,String p,long maxEntries){return call(LIST,n,false,()->{
  var result=delegate.listFiles(n,p,maxEntries);if(result==null)throw new StorageProviderException(INVALID_RESPONSE);
  var snapshot=new ArrayList<VfsFile>();
  for(var file:result.entries()){
   if(file==null||!Objects.equals(file.getStorageNodeId(),n.getId())||!supports().equals(file.getProviderType())
    ||file.getLocalPath()!=null||file.getFileName()==null||file.getFileName().isBlank()||file.getFileName().length()>255
    ||file.getFileName().contains("/")||file.getFileName().contains("\\")||Set.of(".","..").contains(file.getFileName())
    ||file.getFileName().chars().anyMatch(c->c<32||c==127))throw new StorageProviderException(INVALID_RESPONSE);
   try{StoragePaths.resource(n,file.getRemotePath());}catch(IllegalArgumentException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
   snapshot.add(VfsFile.builder().storageNodeId(n.getId()).providerType(supports()).fileName(file.getFileName()).remotePath(file.getRemotePath())
     .isDirectory(file.isDirectory()).size(file.getSize()).mimeType(file.getMimeType()).format(file.getFormat())
     .creationTime(file.getCreationTime()).lastModifiedTime(file.getLastModifiedTime()).build());
  }
  // 插件报告的规模必须与实际返回的条目自洽：准数/下限小于条目数即视为无效响应。
  if(result.exactCount()==null&&result.atLeast()==null)throw new StorageProviderException(INVALID_RESPONSE);
  if(result.exactCount()!=null&&result.exactCount()<snapshot.size())throw new StorageProviderException(INVALID_RESPONSE);
  if(result.atLeast()!=null&&result.atLeast()<snapshot.size())throw new StorageProviderException(INVALID_RESPONSE);
  return new ListingSample(List.copyOf(snapshot),result.exactCount(),result.atLeast(),result.truncated());
 });}
 @Override public Path downloadToSandbox(StorageConnection n,VfsFile f,String t){return call(READ,n,false,()->delegate.downloadToSandbox(n,f,t));}
 // 复核六轮组2：受限整件下载原样透传共享暂存原子预留谓词、欠账上报器与取消检查。
 @Override public Path downloadExclusive(StorageConnection n,VfsFile f,String t,
         java.util.function.LongPredicate reserveBytes,
         java.util.function.Consumer<java.nio.file.Path> cleanupDebtSink,
         Runnable cancellation){
  return call(READ,n,false,()->delegate.downloadExclusive(n,f,t,reserveBytes,cleanupDebtSink,cancellation));
 }
 @Override public void refreshDirectory(StorageConnection n,String p){call(LIST,n,false,()->{delegate.refreshDirectory(n,p);return null;});}
 @Override public List<DirectoryBreadcrumb> directoryBreadcrumbs(StorageConnection n,String p){return call(LIST,n,false,()->{
  var breadcrumbs=List.copyOf(delegate.directoryBreadcrumbs(n,p));
  for(var breadcrumb:breadcrumbs)StoragePaths.resource(n,breadcrumb.path());
  return breadcrumbs;
 });}
 @Override public String publishFromSandbox(StorageConnection n,Path f,String p){return call(WRITE,n,true,()->StoragePaths.resource(n,delegate.publishFromSandbox(n,f,p)));}
 @Override public String publishFromSandbox(StorageConnection n,Path f,String p,String name){return call(WRITE,n,true,()->StoragePaths.resource(n,delegate.publishFromSandbox(n,f,p,name)));}
 @Override public String publishWithLocator(StorageConnection node, Path file, String path,
                                            java.util.function.Consumer<String> identified) {
  return call(WRITE,node,true,()->StoragePaths.resource(node,delegate.publishWithLocator(node,file,path,
          locator->identified.accept(StoragePaths.resource(node,locator)))));
 }
 @Override public String publishWithAttemptToken(StorageConnection node, Path file, String path, String attemptToken,
                                                 java.util.function.Consumer<String> identified) {
  return call(WRITE,node,true,()->StoragePaths.resource(node,delegate.publishWithAttemptToken(node,file,path,attemptToken,
          locator->identified.accept(StoragePaths.resource(node,locator)))));
 }
 @Override public Optional<String> reconcileInterruptedUpload(StorageConnection node, String plannedDestination, Path sameInput,
                                                              String attemptToken, String confirmedLocator,
                                                              java.util.function.Consumer<String> identified) {
  return call(WRITE,node,true,()->{
   String checkedPlanned=StoragePaths.resource(node,plannedDestination);
   String checkedConfirmed=confirmedLocator==null||confirmedLocator.isBlank()?null:StoragePaths.resource(node,confirmedLocator);
   var result=delegate.reconcileInterruptedUpload(node,checkedPlanned,sameInput,attemptToken,checkedConfirmed,
           identified==null?null:locator->identified.accept(StoragePaths.resource(node,locator)));
   if(result==null)throw new StorageProviderException(INVALID_RESPONSE);
   return result.map(path->StoragePaths.resource(node,path));
  });
 }
 @Override public String canonicalPath(StorageConnection n,String p){return call(LIST,n,false,()->StoragePaths.resource(n,delegate.canonicalPath(n,p)));}
 @Override public void uploadFromSandbox(StorageConnection n,Path f,String p){run(WRITE,n,()->delegate.uploadFromSandbox(n,f,p));}
 @Override public Optional<Boolean> verifyContent(StorageConnection node,String address,Path input){
  return call(READ,node,false,()->{
   var evidence=delegate.verifyContent(node,StoragePaths.resource(node,address),input);
   if(evidence==null)throw new StorageProviderException(INVALID_RESPONSE);
   return evidence;
  });
 }
 @Override public Optional<ExistingTargetInfo> inspectExistingTarget(StorageConnection node,String address,Path input){
  return call(READ,node,false,()->{
   var info=delegate.inspectExistingTarget(node,StoragePaths.resource(node,address),input);
   if(info==null)throw new StorageProviderException(INVALID_RESPONSE);
   return info;
  });
 }
 @Override public boolean exists(StorageConnection n,String p){return call(READ,n,false,()->delegate.exists(n,p));}
 @Override public List<String> batchExists(StorageConnection n,List<String> paths){return call(READ,n,false,()->delegate.batchExists(n,paths));}
 @Override public void delete(StorageConnection n,String p){run(DELETE,n,()->delegate.delete(n,p));}
 @Override public void rename(StorageConnection n,String p,String name){run(RENAME,n,()->delegate.rename(n,p,name));}
 @Override public void copyTo(StorageConnection n,String a,String b){run(COPY,n,()->delegate.copyTo(n,a,b));}
 @Override public boolean supportsSourceMutation(){return has(SOURCE_MUTATION)&&delegate.supportsSourceMutation();}
 @Override public SourceRevision sourceRevision(StorageConnection n,String p){return call(SOURCE_MUTATION,n,false,()->Objects.requireNonNull(delegate.sourceRevision(n,p)));}
 @Override public void deleteSource(StorageConnection n,String p,SourceRevision r){run(SOURCE_MUTATION,n,()->delegate.deleteSource(n,p,r));}
 @Override public Optional<String> emptyDirectoryIdentity(StorageConnection n,String p){
  return has(DELETE) ? call(LIST,n,false,()->delegate.emptyDirectoryIdentity(n,StoragePaths.directory(n,p))) : Optional.empty();
 }
 @Override public boolean deleteEmptyDirectory(StorageConnection n,String p,String identity){
  return call(DELETE,n,false,()->delegate.deleteEmptyDirectory(n,StoragePaths.directory(n,p),identity));
 }
 @Override public void renameSource(StorageConnection n,String p,String d,SourceRevision r){run(SOURCE_MUTATION,n,()->delegate.renameSource(n,p,d,r));}
 @Override public String renameSourceAndGetPath(StorageConnection n,String p,String d,SourceRevision r){return call(SOURCE_MUTATION,n,true,()->StoragePaths.resource(n,delegate.renameSourceAndGetPath(n,p,d,r)));}
 @Override public boolean supportsDirectoryWatch(){return has(DIRECTORY_WATCH)&&delegate.supportsDirectoryWatch();}
 @Override public Path directoryWatchPath(StorageConnection n,String p){return call(DIRECTORY_WATCH,n,false,()->delegate.directoryWatchPath(n,p));}
 @Override public StorageMetrics getStorageMetrics(StorageConnection n){return call(CAPACITY,n,false,()->delegate.getStorageMetrics(n));}
 @Override public StorageMetrics getStorageMetrics(StorageConnection n,String p){return call(CAPACITY,n,false,()->delegate.getStorageMetrics(n,p));}
 @Override public ConnectionTestResult testConnection(StorageConnection n){return call(READ,n,false,()->{
  var result=delegate.testConnection(n);if(result==null)throw new StorageProviderException(INVALID_RESPONSE);
  return new ConnectionTestResult(result.success(),result.success()?"连接正常":"连接失败，请检查授权和连接设置",result.bucketExists());
 });}
 @Override public boolean ensureBucket(StorageConnection n){return call(CREATE_CONTAINER,n,true,()->delegate.ensureBucket(n));}
}
