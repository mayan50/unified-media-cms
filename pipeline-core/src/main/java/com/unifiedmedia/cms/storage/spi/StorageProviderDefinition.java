package com.unifiedmedia.cms.storage.spi;

import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import java.util.*;

/** Public declaration only. Never contains credentials, host entities or executable classes. */
public record StorageProviderDefinition(String type,String label,String icon,
        PluginConfigurationSpec configuration,Set<String> identityFields,Set<Capability> capabilities,StorageLoginDefinition login) {
    public StorageProviderDefinition(String type,String label,String icon,PluginConfigurationSpec configuration,Set<String> identityFields,Set<Capability> capabilities){this(type,label,icon,configuration,identityFields,capabilities,null);}
    public enum Capability { LIST,READ,WRITE,DELETE,RENAME,COPY,DIRECTORY_WATCH,CAPACITY,CREATE_CONTAINER,SOURCE_MUTATION,HASH_IMPORT,REQUEST_RATE_LIMIT }
    public StorageProviderDefinition {
        if(type==null||!type.matches("[A-Z][A-Z0-9_]{1,49}")||label==null||label.isBlank()||label.length()>80
                ||icon==null||!icon.matches("mdi-[a-z0-9-]{1,80}"))throw new IllegalArgumentException("存储提供方声明无效");
        Objects.requireNonNull(configuration);identityFields=Set.copyOf(identityFields);capabilities=Set.copyOf(capabilities);
        var ordinary=new HashSet<String>();
        for(var field:configuration.fields()) {
            if(!Set.of("text","textarea","url","number","toggle","select","multi_select","secret").contains(field.type()))
                throw new IllegalArgumentException("存储配置字段类型不受支持");
            if(!field.sensitive())ordinary.add(field.key());
        }
        if(!ordinary.containsAll(identityFields))throw new IllegalArgumentException("连接身份必须由已声明的普通字段组成");
        if(login!=null&&!configuration.fields().stream().map(f->f.key()).collect(java.util.stream.Collectors.toSet()).containsAll(login.managedFields()))throw new IllegalArgumentException("登录字段未声明");
        if(!capabilities.containsAll(Set.of(Capability.LIST,Capability.READ)))throw new IllegalArgumentException("存储必须支持浏览与读取");
    }
}
