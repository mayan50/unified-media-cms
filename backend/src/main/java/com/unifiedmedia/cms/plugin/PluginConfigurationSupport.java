package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.security.resolve.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Shared managed-credential boundary. Never expose references/values in configuration responses. */
@Service
public class PluginConfigurationSupport {
    public record SecretState(String key,String label,boolean configured,boolean error,boolean required) { }
    private final SecretConfigWriteService writer;
    private final SecretConfigValueResolver resolver;
    private final SecretConfigReferenceValidator validator;
    public PluginConfigurationSupport(SecretConfigWriteService writer,SecretConfigValueResolver resolver,SecretConfigReferenceValidator validator){this.writer=writer;this.resolver=resolver;this.validator=validator;}
    public List<SecretState> states(PluginConfigurationSpec spec,Map<String,Object> references){
        return spec.fields().stream().filter(f->f.sensitive()).map(field->{
            Object ref=references.get(field.key());boolean error=false;
            if(ref!=null)try{if(!(ref instanceof Map<?,?> map))throw new IllegalArgumentException();if(validator!=null)validator.validate(map);else com.unifiedmedia.cms.pipeline.core.SecretRef.fromMap(map);}catch(RuntimeException invalid){error=true;}
            return new SecretState(field.key(),field.label(),ref!=null,error,spec.required().contains(field.key()));
        }).toList();
    }
    public Map<String,Object> protect(PluginConfigurationSpec spec,Map<String,Object> prior,Map<String,SecretFieldUpdate> updates){
        var result=new LinkedHashMap<>(prior);var declared=spec.fields().stream().filter(f->f.sensitive()).map(f->f.key()).collect(java.util.stream.Collectors.toSet());
        if(updates!=null){if(updates.size()>64||!declared.containsAll(updates.keySet()))throw new IllegalArgumentException("插件凭据包含未声明字段");
            updates.forEach((key,change)->{if(change==null||change.action()==null||change.action()!=SecretUpdateAction.REPLACE&&change.value()!=null)throw new IllegalArgumentException("插件凭据操作无效");
                if(change.action()==SecretUpdateAction.REPLACE&&(change.value()==null||change.value().isBlank()||change.value().chars().anyMatch(c->c<32||c==127)))throw new IllegalArgumentException("插件凭据不能为空或包含控制字符");
                Object ref=writer.protectForUpdate(change.action()==SecretUpdateAction.KEEP?prior.get(key):null,change);
                if(ref==null)result.remove(key);else result.put(key,ref);
            });}
        return Collections.unmodifiableMap(result);
    }
    public void guardEndpointChange(PluginConfigurationSpec spec,Map<String,Object> before,Map<String,Object> after,Map<String,Object> prior,Map<String,SecretFieldUpdate> updates){
        boolean changed=spec.fields().stream().anyMatch(f->f.type().equals("url")&&!Objects.equals(before.get(f.key()),after.get(f.key())));
        if(changed)for(var field:spec.fields())if(field.sensitive()&&prior.containsKey(field.key())&&(updates==null||!updates.containsKey(field.key())||updates.get(field.key()).action()==SecretUpdateAction.KEEP))
            throw new IllegalArgumentException("更换服务地址后，请重新填写或清除凭据，不能将旧凭据发往新地址");
    }
    public PluginCallConfiguration borrow(PluginConfigurationSpec spec,Map<String,Object> values,Map<String,Object> references,Map<String,SecretFieldUpdate> drafts){
        var credentials=new LinkedHashMap<String,byte[]>();
        try{
            var declared=spec.fields().stream().filter(f->f.sensitive()).map(f->f.key()).collect(java.util.stream.Collectors.toSet());
            if(drafts!=null&&!declared.containsAll(drafts.keySet()))throw new IllegalArgumentException("插件凭据包含未声明字段");
            for(var field:spec.fields())if(field.sensitive()){
                var update=drafts==null?null:drafts.get(field.key());
                if(update!=null&&update.action()==SecretUpdateAction.CLEAR){if(update.value()!=null)throw new IllegalArgumentException("插件凭据操作无效");continue;}
                if(update!=null&&update.action()==SecretUpdateAction.REPLACE){
                    String value=update.value();if(value==null||value.isBlank()||value.length()>16000||value.chars().anyMatch(c->c<32||c==127))throw new IllegalArgumentException("插件凭据格式无效");
                    credentials.put(field.key(),value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }else{
                    if(update!=null&&(update.action()!=SecretUpdateAction.KEEP||update.value()!=null))throw new IllegalArgumentException("插件凭据操作无效");
                    Object reference=references.get(field.key());
                    try(var secret=resolver.resolveSensitiveValue(reference).orElse(null)){
                        if(reference!=null&&secret==null)throw new IllegalArgumentException("插件凭据无法读取，请重新配置");
                        if(secret!=null){byte[] bytes=secret.copyBytes();if(bytes==null||bytes.length==0)throw new IllegalArgumentException("插件凭据无法读取，请重新配置");credentials.put(field.key(),bytes);}
                    }
                }
            }
            spec.validateRequired(values,credentials.keySet());return new PluginCallConfiguration(values,credentials);
        }catch(RuntimeException failure){credentials.values().forEach(bytes->Arrays.fill(bytes,(byte)0));throw failure;}
    }
}
