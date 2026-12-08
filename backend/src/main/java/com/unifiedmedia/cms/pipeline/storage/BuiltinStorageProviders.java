package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.storage.spi.*;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import java.util.*;

/** Legacy providers declare the same contract as external providers. No caller needs to add a type branch. */
public final class BuiltinStorageProviders {
 private BuiltinStorageProviders(){}
 private static final Map<String,StorageProviderDefinition> DEFINITIONS=build();
 public static Map<String,StorageProviderDefinition> definitions(){return DEFINITIONS;}
 private static Map<String,StorageProviderDefinition> build(){
  var all=new LinkedHashMap<String,StorageProviderDefinition>();
  all.put("LOCAL",new StorageProviderDefinition("LOCAL","本地存储","mdi-harddisk",new PluginConfigurationSpec(List.of(),Set.of()),Set.of(),Set.of(LIST,READ,WRITE,DELETE,RENAME,COPY,DIRECTORY_WATCH,CAPACITY,SOURCE_MUTATION)));
  all.put("WEBDAV",new StorageProviderDefinition("WEBDAV","WebDAV","mdi-cloud-sync",new PluginConfigurationSpec(List.of(ConfigFieldDef.url("url","WebDAV 地址",""),ConfigFieldDef.text("username","用户名",""),ConfigFieldDef.secret("password","密码")),Set.of("url")),Set.of("url"),Set.of(LIST,READ,WRITE,DELETE,RENAME,COPY,CAPACITY,SOURCE_MUTATION)));
  for(String type:List.of("S3","MINIO"))all.put(type,new StorageProviderDefinition(type,type.equals("S3")?"Amazon S3":"MinIO","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.url("endpoint","Endpoint",""),ConfigFieldDef.text("region","Region","us-east-1"),ConfigFieldDef.text("bucket","Bucket",""),ConfigFieldDef.secret("accessKey","Access Key"),ConfigFieldDef.secret("secretKey","Secret Key")),Set.of("bucket","accessKey","secretKey")),Set.of("endpoint","bucket","region"),Set.of(LIST,READ,WRITE,DELETE,RENAME,COPY,CAPACITY,CREATE_CONTAINER)));
  return Collections.unmodifiableMap(all);
 }
 public static void validate(String type,Map<String,Object> ordinary,Set<String> secrets){
  if("WEBDAV".equals(type)){
   boolean user=ordinary.get("username") instanceof String text&&!text.isBlank(),password=secrets.contains("password");
   if(user&&!password)throw new IllegalArgumentException("配置 WebDAV 用户名时必须同时配置密码");
   if(!user&&password)throw new IllegalArgumentException("匿名 WebDAV 不得保留密码；切换为匿名模式时必须显式清除已保存密码");
  }
 }
}
