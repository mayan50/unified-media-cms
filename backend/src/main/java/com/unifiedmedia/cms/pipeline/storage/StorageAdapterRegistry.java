package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.storage.spi.StoragePluginServices;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.*;

/** Built-in and independently loaded drivers share one lookup; no plugin may shadow a built-in type. */
@Component
public class StorageAdapterRegistry {
 private final List<StorageAdapter> adapters;
 private final StorageProviderRegistry providers;
 private final StoragePluginServices services;
 private final PluginRuntimeGate runtime;
 @Autowired(required=false) private StorageSessionRenewal renewal;
 @Autowired(required=false) private StorageSecretReads freshSecrets;
 public StorageAdapterRegistry(List<StorageAdapter> adapters){this.adapters=List.copyOf(adapters);this.providers=new StorageProviderRegistry();this.services=null;this.runtime=new PluginRuntimeGate();}
 @Autowired public StorageAdapterRegistry(List<StorageAdapter> adapters,StorageProviderRegistry providers,
   PipelineSecretResolver secrets,TemporaryFileService temporaryFiles,FileContentCache cache,PluginRuntimeGate runtime){
  this.adapters=List.copyOf(adapters);this.providers=providers;this.services=new StoragePluginServices(secrets,temporaryFiles,cache);this.runtime=runtime;
 }
 public boolean sameRemoteConnection(com.unifiedmedia.cms.pipeline.core.StorageConnection a,com.unifiedmedia.cms.pipeline.core.StorageConnection b){
  if(StorageResourceIdentity.sameRemoteConnection(a,b))return true;
  if(!Objects.equals(a.getProviderType(),b.getProviderType()))return false;
  var external=providers.capture().get(a.getProviderType());if(external==null)return false;
  var fields=external.definition().identityFields();if(fields.isEmpty())return false;
  boolean present=false;
  for(String key:fields){Object x=a.getConfig().get(key),y=b.getConfig().get(key);if(!Objects.equals(x,y))return false;if(x instanceof String value&&!value.isBlank())present=true;}
  return present;
 }
 public boolean sameResource(com.unifiedmedia.cms.pipeline.core.StorageConnection a,String source,com.unifiedmedia.cms.pipeline.core.StorageConnection b,String target){
  if(StorageResourceIdentity.sameResource(a,source,b,target))return true;
  return sameRemoteConnection(a,b)&&StoragePaths.resource(a,source).equals(StoragePaths.resource(b,target));
 }
 public StorageAdapter getAdapter(String providerType){
  for(var adapter:adapters)if(adapter.supports().equalsIgnoreCase(providerType))return adapter;
  for(var adapter:adapters)if(adapter.canHandle(providerType))return adapter;
  var snapshot=providers.capture();var extension=snapshot.get(providerType);
  if(extension==null||services==null)throw new UnsupportedOperationException("存储提供方未安装或不可用");
  var scoped=renewal==null?services:new StoragePluginServices(freshSecrets==null?services.secrets():freshSecrets::resolve,services.temporaryFiles(),services.fileCache(),
      (node,field,expected,replacement)->renewal.replace(extension.definition().type(),node,field,expected,replacement));
  return runtime.call(()->new PluginStorageAdapter(providers,extension,extension.plugin().createAdapter(scoped),runtime));
 }
 /** 插件换代探针（FIX-01 复核二轮）：返回该提供方当前插件扩展的同一性令牌
  *  （内置类型为 null）——每次插件重载 {@code replaceAll} 后令牌即更换。
  *  额度闸门凭令牌比对发现旧解析绑定的适配器实例已换代并重新解析，
  *  避免新请求继续沿用旧实例的冷却状态。只读 volatile 快照，零拷贝。 */
 public Object providerToken(String providerType){return providers.capture().get(providerType);}
}
