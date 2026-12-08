package com.unifiedmedia.cms.pipeline.spi;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import java.net.URI;
import java.util.*;

/** Declarative ordinary/secret configuration for direct business plugins. No I/O. */
public record PluginConfigurationSpec(List<ConfigFieldDef> fields,Set<String> required) {
    public PluginConfigurationSpec {
        fields=List.copyOf(fields);required=Set.copyOf(required);var keys=new HashSet<String>();
        if(fields.size()>64)throw new IllegalArgumentException("插件配置字段过多");
        for(var field:fields)if(field.key()==null||!field.key().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||!keys.add(field.key())
                ||field.label()==null||field.label().isBlank()||field.label().length()>200
                ||!Set.of("text","textarea","url","number","toggle","select","multi_select","ai_model","secret","storage_path").contains(field.type())
                ||field.key().equals("executionPolicy"))throw new IllegalArgumentException("插件配置声明无效");
        if(!keys.containsAll(required))throw new IllegalArgumentException("必填配置字段未声明");
    }
    public Map<String,Object> values(Map<String,Object> overrides){
        if(overrides==null||overrides.size()>64)throw new IllegalArgumentException("插件配置结构不合法");
        var result=new LinkedHashMap<String,Object>();
        for(var field:fields)if(!field.sensitive()&&field.defaultValue()!=null)result.put(field.key(),value(field,field.defaultValue(),true));
        for(var entry:overrides.entrySet()){
            var field=fields.stream().filter(f->f.key().equals(entry.getKey())&&!f.sensitive()).findFirst().orElseThrow(()->new IllegalArgumentException("插件配置包含未声明或敏感字段"));
            if(entry.getValue()!=null)result.put(entry.getKey(),value(field,entry.getValue(),false));
        }return Collections.unmodifiableMap(result);
    }
    public void validateRequired(Map<String,Object> values,Set<String> configuredSecrets){
        for(String key:required){boolean secret=fields.stream().anyMatch(f->f.key().equals(key)&&f.sensitive());Object value=values.get(key);
            if(secret?!configuredSecrets.contains(key):value==null||value instanceof String text&&text.isBlank()||value instanceof Collection<?> list&&list.isEmpty())throw new IllegalArgumentException("请完成插件必填配置");}
    }
    public static Object value(ConfigFieldDef field,Object value,boolean schemaDefault){
        try{return switch(field.type()){
            case "ai_model"->{if(!(value instanceof String s))throw new IllegalArgumentException();yield s.isBlank()?"":AiCapability.ModelRef.parse(s).configurationValue();}
            case "multi_select"->{List<?> list=schemaDefault&&value instanceof String s?(s.isBlank()?List.of():List.of(s.split(","))):value instanceof List<?> l?l:null;
                if(list==null||list.size()>32||field.options()==null||!field.options().containsAll(list)||new HashSet<>(list).size()!=list.size())throw new IllegalArgumentException();yield List.copyOf(list);}
            case "toggle"->{if(value instanceof Boolean b)yield b;if(schemaDefault&&Set.of("true","false").contains(value))yield Boolean.valueOf(value.toString());throw new IllegalArgumentException();}
            case "number"->{if(!schemaDefault&&!(value instanceof Number))throw new IllegalArgumentException();int n=new java.math.BigDecimal(value.toString()).intValueExact();
                if(ConfigFieldDef.SOURCE_PRIORITY_KEY.equals(field.key())?n< -1000||n>1000:n<=0)throw new IllegalArgumentException();yield n;}
            case "select"->{if(!(value instanceof String s)||field.options()==null||!field.options().contains(s))throw new IllegalArgumentException();yield s;}
            case "text","textarea","storage_path","url"->{if(!(value instanceof String s)||s.length()>8192||s.indexOf('\0')>=0)throw new IllegalArgumentException();
                if(field.type().equals("url")&&!s.isBlank()){var uri=URI.create(s);if(s.length()>2048||!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null||uri.getPort()==0||uri.getPort()>65535||s.chars().anyMatch(c->c<=32||c==127))throw new IllegalArgumentException();}yield s;}
            default->throw new IllegalArgumentException();
        };}catch(RuntimeException invalid){throw new IllegalArgumentException("插件配置值类型或范围不合法");}
    }
}
