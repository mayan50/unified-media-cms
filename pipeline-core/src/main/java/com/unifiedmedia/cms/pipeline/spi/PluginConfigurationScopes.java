package com.unifiedmedia.cms.pipeline.spi;

import java.util.*;

/** Declarative configuration hierarchy. Storage keys remain ordinary schema-owned fields. */
public interface PluginConfigurationScopes {
    record Field(String key,String valueKey,String inheritKey) {}
    record Scope(String id,String label,String parentId,List<Field> fields) {
        public Scope { fields=List.copyOf(fields); }
    }
    List<Scope> configurationScopes();
    List<com.unifiedmedia.cms.pipeline.core.ConfigFieldDef> getGlobalConfigSchema();

    static void validate(PluginConfigurationScopes node) {
        var scopes=node.configurationScopes();
        if(scopes==null||scopes.isEmpty()||scopes.size()>32)throw new IllegalArgumentException("配置范围声明不合法");
        var schema=new HashMap<String,com.unifiedmedia.cms.pipeline.core.ConfigFieldDef>();
        node.getGlobalConfigSchema().forEach(field->schema.put(field.key(),field));
        var known=new LinkedHashMap<String,Scope>();var used=new HashSet<String>();
        for(var scope:scopes){
            if(scope==null||scope.id()==null||!scope.id().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||scope.label()==null||scope.label().isBlank()
                    ||scope.label().length()>120||known.containsKey(scope.id())||scope.fields().isEmpty()
                    ||(scope.parentId()==null?!known.isEmpty():!known.containsKey(scope.parentId())))
                throw new IllegalArgumentException("配置范围须有唯一根及已声明的父范围");
            var logical=new HashSet<String>();
            for(var field:scope.fields()){
                var def=schema.get(field.valueKey());
                if(field.key()==null||!field.key().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||!logical.add(field.key())
                        ||def==null||def.sensitive()||!used.add(field.valueKey()))throw new IllegalArgumentException("配置范围字段不合法");
                if(field.inheritKey()!=null){
                    var flag=schema.get(field.inheritKey());
                    var parent=scope.parentId()==null?null:known.get(scope.parentId());
                    var prior=parent==null?null:parent.fields().stream().filter(f->f.key().equals(field.key())).findFirst().orElse(null);
                    if(flag==null||!"toggle".equals(flag.type())||!"true".equals(flag.defaultValue())||!used.add(field.inheritKey())
                            ||prior==null||!schema.get(prior.valueKey()).type().equals(def.type()))
                        throw new IllegalArgumentException("继承字段必须对应同类型父字段与默认继承开关");
                }
            }
            known.put(scope.id(),scope);
        }
        if(!used.equals(schema.keySet()))throw new IllegalArgumentException("配置范围必须覆盖全部普通配置字段");
    }

    /** Returns the original selected value key, so model freezing uses the same provenance as execution. */
    static String valueKey(List<Scope> scopes,Map<String,Object> values,String scopeId,String logicalKey) {
        var seen=new HashSet<String>();String id=scopeId;
        while(id!=null&&seen.add(id)){
            String current=id;
            var scope=scopes.stream().filter(item->item.id().equals(current)).findFirst().orElseThrow(()->new IllegalArgumentException("配置范围不存在"));
            var field=scope.fields().stream().filter(item->item.key().equals(logicalKey)).findFirst().orElse(null);
            if(field!=null){
                if(field.inheritKey()==null)return field.valueKey();
                Object flag=values.getOrDefault(field.inheritKey(),true);
                if(!(flag instanceof Boolean))throw new IllegalArgumentException("继承开关须为布尔值");
                if(!Boolean.TRUE.equals(flag))return field.valueKey();
            }
            id=scope.parentId();
        }
        throw new IllegalArgumentException("配置范围缺少字段");
    }
}
