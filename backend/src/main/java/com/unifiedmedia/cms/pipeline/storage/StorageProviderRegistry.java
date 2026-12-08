package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.storage.spi.*;
import org.springframework.stereotype.Component;
import java.util.*;

/** One immutable provider snapshot per reload. Existing connections survive missing plugins. */
@Component
public class StorageProviderRegistry {
 public record Extension(String pluginId,String version,StorageProviderPlugin plugin,StorageProviderDefinition definition){}
 private volatile Map<String,Extension> extensions=Map.of();
 public Map<String,Extension> capture(){return extensions;}
 public static Map<String,Extension> validated(Collection<Extension> incoming){
  var next=new LinkedHashMap<String,Extension>();var reserved=BuiltinStorageProviders.definitions().keySet();
  for(var item:incoming){
   if(item.pluginId()==null||item.pluginId().isBlank()||item.version()==null||item.plugin()==null||item.definition()==null
    ||item.definition().identityFields().isEmpty()||!item.definition().configuration().required().containsAll(item.definition().identityFields())
    ||reserved.contains(item.definition().type())||next.putIfAbsent(item.definition().type(),item)!=null)
    throw new IllegalArgumentException("存储提供方类型冲突或声明不合法");
  }
  return Collections.unmodifiableMap(next);
 }
 public Map<String,Extension> validateReplacement(Collection<Extension> incoming){
  var next=validated(incoming);
  for(var item:next.values()){
   var old=extensions.get(item.definition().type());if(old==null)continue;
   var secrets=old.definition().configuration().fields().stream().filter(f->f.sensitive()).map(f->f.key()).collect(java.util.stream.Collectors.toSet());
   var newSecrets=item.definition().configuration().fields().stream().filter(f->f.sensitive()).map(f->f.key()).collect(java.util.stream.Collectors.toSet());
   if(!newSecrets.containsAll(secrets)||!old.definition().identityFields().equals(item.definition().identityFields()))
    throw new IllegalArgumentException("存储插件升级改变了凭据或连接身份，需先明确迁移");
  }
  return next;
 }
 public StorageProviderRegistry validationCopy(){var copy=new StorageProviderRegistry();copy.extensions=extensions;return copy;}
 public void replaceAll(Collection<Extension> incoming){extensions=validateReplacement(incoming);}
 public Optional<StorageProviderDefinition> find(String type){
  var external=extensions.get(type);if(external!=null)return Optional.of(external.definition());
  return Optional.ofNullable(BuiltinStorageProviders.definitions().get(type));
 }
 public StorageProviderDefinition require(String type){return find(type).orElseThrow(()->new IllegalArgumentException("存储提供方未安装或不可用"));}
 public List<StorageProviderDefinition> definitions(){var all=new ArrayList<>(BuiltinStorageProviders.definitions().values());extensions.values().forEach(e->all.add(e.definition()));return List.copyOf(all);}
 public void validateConfiguration(String type,Map<String,Object> ordinary,Set<String> secrets){
  var definition=require(type);definition.configuration().validateRequired(ordinary,secrets);
  var extension=extensions.get(type);
  if(extension==null)BuiltinStorageProviders.validate(type,ordinary,secrets);else extension.plugin().validateConfiguration(Collections.unmodifiableMap(ordinary),Set.copyOf(secrets));
 }
}
