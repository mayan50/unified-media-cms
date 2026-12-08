package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.service.SettingsService;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Schema-owned defaults with explicit credential updates. Views and ordinary documents never contain secrets. */
@Service @RequiredArgsConstructor
public class NodeDefaultSettingsService {
    private final Pf4jPluginManager plugins;
    private final AppSettingRepository repository;
    private final SettingsService settings;
    private final ObjectMapper mapper;
    private final SecretConfigWriteService secrets;
    private final SecretConfigReferenceValidator referenceValidator;
    private final com.unifiedmedia.cms.ai.AiPluginModelBindings aiBindings;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SearchProviderRegistry searchProviders;
    @org.springframework.beans.factory.annotation.Autowired
    private PluginConfigurationSupport callConfigurations;
    @org.springframework.beans.factory.annotation.Autowired
    private com.unifiedmedia.cms.content.cover.CoverStyleSettingsService legacyCoverSettings;
    @org.springframework.beans.factory.annotation.Autowired
    private com.unifiedmedia.cms.content.cover.CoverBackgroundService imageBackgrounds;

    public static final Set<String> COOKIE_SETTING_KEYS=Set.of(
            "plugin.node.JjwxcScraperNode.secrets","plugin.node.DoubanScraperNode.secrets");

    public record Field(String key,String label,String type,List<String> options) { }
    public record CookieState(boolean supported,boolean configured,boolean error,boolean required) {
        public CookieState(boolean supported,boolean configured,boolean error) {this(supported,configured,error,false);}
    }
    public record View(List<Field> fields,Map<String,Object> values,Set<String> overriddenFields,CookieState cookie,List<PluginConfigurationSupport.SecretState> secrets,Set<String> required,boolean connectionCheckSupported,List<com.unifiedmedia.cms.pipeline.spi.PluginConfigurationScopes.Scope> scopes,List<com.unifiedmedia.cms.pipeline.core.SearchFieldDef> searchFields) {
        public View(List<Field> fields,Map<String,Object> values,Set<String> overriddenFields,CookieState cookie,List<PluginConfigurationSupport.SecretState> secrets,Set<String> required,boolean connectionCheckSupported,List<com.unifiedmedia.cms.pipeline.spi.PluginConfigurationScopes.Scope> scopes){this(fields,values,overriddenFields,cookie,secrets,required,connectionCheckSupported,scopes,List.of());}
        public View(List<Field> fields,Map<String,Object> values,Set<String> overriddenFields,CookieState cookie,List<PluginConfigurationSupport.SecretState> secrets,Set<String> required,boolean connectionCheckSupported){this(fields,values,overriddenFields,cookie,secrets,required,connectionCheckSupported,List.of());}
        public View(List<Field> fields,Map<String,Object> values,Set<String> overriddenFields,CookieState cookie){this(fields,values,overriddenFields,cookie,List.of(),Set.of(),false);}
    }
    public com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec specification(String type){
        return definition(type).specification();
    }
    private record Definition(String owner,com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec specification) {}
    /** Private fixed-workflow snapshot: references only, never secret values or node configuration. */
    public record FrozenBookSettings(String pluginId,String version,String configurationId,
                                     Map<String,Object> values,Map<String,Map<String,Object>> credentials) {
        public FrozenBookSettings {
            java.util.Objects.requireNonNull(pluginId);java.util.Objects.requireNonNull(version);java.util.Objects.requireNonNull(configurationId);
            var copy=new LinkedHashMap<String,Object>();
            values.forEach((key,value)->{
                if(value instanceof List<?> list)copy.put(key,List.copyOf(list));
                else if(value instanceof String||value instanceof Number||value instanceof Boolean)copy.put(key,value);
                else throw new IllegalArgumentException("插件冻结配置值不合法");
            });
            values=Collections.unmodifiableMap(copy);
            var references=new LinkedHashMap<String,Map<String,Object>>();
            credentials.forEach((key,value)->references.put(key,Map.copyOf(com.unifiedmedia.cms.pipeline.core.SecretRef.fromMap(value).toMap())));
            credentials=Map.copyOf(references);
        }
        @Override public String toString(){return "FrozenBookSettings{configuration=***}";}
    }

    /** Freeze selected direct capabilities before creating a run; never accepts graph execution options. */
    @Transactional(readOnly=true)
    public FrozenBookSettings freezeBook(String configurationId,Map<String,Object> overrides) {
        var capability=plugins.captureBookSettings().get(configurationId);
        if(capability==null)throw new IllegalArgumentException("插件未加载");
        var spec=capability.settings().schema();
        var fields=spec.fields().stream().filter(field->!field.sensitive()&&!"secret".equals(field.type())).toList();
        var ordinary=new LinkedHashMap<String,Object>(saved(configurationId,fields));
        ordinary.putAll(validate(overrides,fields));
        var effective=spec.values(ordinary);
        var frozenReferences=new LinkedHashMap<String,Map<String,Object>>();
        var declaredSecrets=spec.fields().stream().filter(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef::sensitive)
                .map(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef::key).collect(java.util.stream.Collectors.toSet());
        references(configurationId).forEach((key,value)->{
            if(!declaredSecrets.contains(key)||!(value instanceof Map<?,?> reference))
                throw new IllegalArgumentException("插件凭据引用无效");
            frozenReferences.put(key,referenceValidator.validate(reference).toMap());
        });
        spec.validateRequired(effective,frozenReferences.keySet());
        validateImage(configurationId, effective);
        return new FrozenBookSettings(capability.pluginId(),capability.version(),configurationId,effective,frozenReferences);
    }
    private Definition definition(String type) {
        // Settings belong to the direct capability. Never fall back to its retired node.
        var capability=plugins.captureBookSettings().get(type);
        if(capability!=null)return new Definition(capability.pluginId(),capability.settings().schema());
        throw new IllegalArgumentException("插件未加载");
    }
    private com.unifiedmedia.cms.organizer.spi.BookImagePlugin directImage(String configurationId) {
        return plugins.captureBookImages().values().stream().map(com.unifiedmedia.cms.plugin.Pf4jPluginManager.ImageCapability::plugin)
                .filter(image -> image.settings().id().equals(configurationId)).findFirst().orElse(null);
    }
    private void validateImage(String configurationId, Map<String,Object> values) {
        var image = directImage(configurationId);
        if (image == null) return;
        image.validateConfiguration(values);
        if(imageBackgrounds!=null)imageBackgrounds.require(com.unifiedmedia.cms.content.cover.CoverStyleSettings.background(
                java.util.Objects.toString(values.get("coverBackgroundId"),"")));
    }
    private PluginConfigurationSupport support(){return new PluginConfigurationSupport(secrets,null,referenceValidator);}
    /** A draft check borrows credentials only for this call; it never writes settings or secrets. */
    public com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration borrowDraft(String plugin,String type,
            Map<String,Object> values,SecretFieldUpdate cookieUpdate,Map<String,SecretFieldUpdate> secretUpdates) {
        var fields=schema(plugin,type);var spec=specification(type);
        var before=spec.values(saved(type,fields));
        var after=values==null?before:spec.values(validate(values,fields));
        var changes=new LinkedHashMap<String,SecretFieldUpdate>(secretUpdates==null?Map.of():secretUpdates);
        if(cookieUpdate!=null){
            if(!cookieSupported(type)||changes.containsKey("cookie"))throw new IllegalArgumentException("Cookie操作无效");
            changes.put("cookie",cookieUpdate);
        }
        var prior=references(type);
        callConfigurations.guardEndpointChange(spec,before,after,prior,changes);
        return callConfigurations.borrow(spec,after,prior,changes);
    }
    private Map<String,Object> references(String type){
        return repository.findBySettingKey(key(type)+".secrets").map(row->{try{
            Map<String,Object> value=mapper.readValue(row.getSettingValue(),new TypeReference<>(){});if(value==null)throw new IllegalArgumentException();return value;
        }catch(Exception invalid){throw new IllegalStateException("插件凭据配置不可读取，请重新配置");}}).orElseGet(Map::of);
    }

    private List<ConfigFieldDef> schema(String plugin,String type) {
        var definition=definition(type);
        if(plugin==null || !plugin.equals(definition.owner()))
            throw new IllegalArgumentException("配置对应的插件归属不匹配");
        return definition.specification().fields().stream().filter(f->!f.sensitive() && !"secret".equals(f.type())).toList();
    }
    private String owner(String type) { return definition(type).owner(); }
    private static String key(String type) { return "plugin.node."+type; }

    /** Ordinary declared product overrides only; credentials and book identity are not copied. */
    public Map<String,Object> validateProductOverrides(String type,Map<String,Object> values) {
        String plugin=owner(type);
        if(plugin==null) throw new IllegalArgumentException("不支持的能力配置");
        return validate(values,schema(plugin,type));
    }

    private Map<String,Object> saved(String type,List<ConfigFieldDef> fields) {
        return repository.findBySettingKey(key(type)).map(row->{
            try {
                Map<String,Object> values=mapper.readValue(row.getSettingValue(),new TypeReference<>(){});
                return validate(values,fields);
            } catch(Exception invalid) { throw new IllegalStateException("插件默认配置不可读取，请重新保存"); }
        }).orElseGet(()->"TextCoverNode".equals(type)&&"text-cover".equals(owner(type))&&legacyCoverSettings!=null
            ?com.unifiedmedia.cms.content.cover.BookCoverRenderer.legacyParameters(legacyCoverSettings.current()):Map.of());
    }
    @Transactional(readOnly=true)
    public View view(String plugin,String type) {
        var fields=schema(plugin,type);var overrides=saved(type,fields);var values=new LinkedHashMap<String,Object>();
        var providers=searchProviders==null?List.<com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider>of():searchProviders.getAllProviders().stream()
                .filter(provider->type.equals(provider.getConfigurationNodeTypeId())).toList();
        for(var field:fields) if(field.defaultValue()!=null) values.put(field.key(),validateValue(field,field.defaultValue(),true));
        values.putAll(overrides);
        return new View(fields.stream().map(f->new Field(f.key(),f.label(),f.type(),f.options()==null?List.of():List.copyOf(f.options()))).toList(),
                Collections.unmodifiableMap(values),Set.copyOf(overrides.keySet()),
                cookieState(type),support().states(specification(type),references(type)).stream().filter(f->!f.key().equals("cookie")).toList(),specification(type).required(),
                providers.size()==1,
                List.of(),providers.size()==1?providers.get(0).getSearchFields():List.of());
    }
    @Transactional
    public View save(String plugin,String type,Map<String,Object> values) {
        return saveConfiguration(plugin,type,values,null,null);
    }

    /** Ordinary values and the credential update commit together, or neither does. */
    @Transactional
    public View saveConfiguration(String plugin,String type,Map<String,Object> values,SecretFieldUpdate cookieUpdate) {
        return saveConfiguration(plugin,type,values,cookieUpdate,null);
    }
    @Transactional
    public View saveConfiguration(String plugin,String type,Map<String,Object> values,SecretFieldUpdate cookieUpdate,Map<String,SecretFieldUpdate> secretUpdates) {
        var fields=schema(plugin,type);var checked=validate(values,fields);
        validateImage(type, specification(type).values(checked));
        if(!cookieSupported(type) && cookieUpdate!=null)
            throw new IllegalArgumentException("该能力不支持Cookie配置");
        var spec=specification(type);var changes=new LinkedHashMap<String,SecretFieldUpdate>(secretUpdates==null?Map.of():secretUpdates);
        if(cookieSupported(type)&&cookieUpdate!=null){if(changes.containsKey("cookie"))throw new IllegalArgumentException("Cookie操作重复");changes.put("cookie",cookieUpdate);}
        Map<String,Object> prior;
        try{prior=references(type);}catch(IllegalStateException corrupt){
            if(spec.fields().stream().filter(f->f.sensitive()).anyMatch(f->!changes.containsKey(f.key())||changes.get(f.key()).action()!=SecretUpdateAction.CLEAR))throw corrupt;
            prior=Map.of();
        }
        support().guardEndpointChange(spec,spec.values(saved(type,fields)),spec.values(checked),prior,changes);
        var protectedValues=support().protect(spec,prior,changes);
        spec.validateRequired(spec.values(checked),protectedValues.keySet());
        if(!changes.isEmpty())settings.saveSetting(key(type)+".secrets",protectedValues);
        aiBindings.replace(plugin,type,fields,checked);
        settings.saveSetting(key(type),checked);
        if("TextCoverNode".equals(type)&&"text-cover".equals(plugin)&&legacyCoverSettings!=null)legacyCoverSettings.retireLegacyCommon();
        repository.flush();return view(plugin,type);
    }

    private boolean cookieSupported(String type) {
        return specification(type).fields().stream().anyMatch(f->f.sensitive()&&"cookie".equals(f.key()));
    }
    private boolean cookieRequired(String type) {
        return specification(type).required().contains("cookie");
    }

    /** Search inherits only credentials, never book-specific inputs or unrelated node defaults. */
    @Transactional(readOnly=true)
    public Object searchCookieReference(String type) {
        if(type==null || !cookieSupported(type)) return null;
        schema(owner(type),type);
        var reference=cookieReference(type);
        if(cookieRequired(type)&&reference==null) throw new IllegalStateException("该来源必须填写Cookie");
        return reference;
    }

    private CookieState cookieState(String type) {
        if(!cookieSupported(type)) return new CookieState(false,false,false);
        try { return new CookieState(true,cookieReference(type)!=null,false,cookieRequired(type)); }
        catch(IllegalStateException invalid) { return new CookieState(true,false,true,cookieRequired(type)); }
    }

    private Map<String,Object> cookieReference(String type) {
        return repository.findBySettingKey(key(type)+".secrets").map(row->{
            try {
                Map<String,Object> document=mapper.readValue(row.getSettingValue(),new TypeReference<>(){});
                if(document==null) throw new IllegalArgumentException();
                if(!document.containsKey("cookie")) return null;
                if(!(document.get("cookie") instanceof Map<?,?> reference)) throw new IllegalArgumentException();
                return referenceValidator.validate(reference).toMap();
            } catch(RuntimeException | java.io.IOException invalid) {
                throw new IllegalStateException("来源Cookie配置不可读取，请替换或清除后重试");
            }
        }).orElse(null);
    }

    /** Resolve declared capability settings and credential references for a direct call. */
    @Transactional(readOnly=true)
    public Map<String,Object> effective(String type,Map<String,Object> instance) {
        var definition=definition(type);
        if(definition.specification().fields().isEmpty()) return instance;
        var value=view(definition.owner(),type);
        var merged=new LinkedHashMap<>(value.values());
        var spec=specification(type);var refs=references(type);
        try{spec.validateRequired(value.values(),refs.keySet());}catch(IllegalArgumentException missing){throw new IllegalStateException("插件必填配置未完成");}
        for(var field:spec.fields())if(field.sensitive()&&refs.containsKey(field.key())){
            if(!(refs.get(field.key()) instanceof Map<?,?> reference))throw new IllegalArgumentException("插件凭据引用无效");
            merged.put(field.key(),referenceValidator.validate(reference).toMap());
        }
        merged.putAll(instance);
        return Collections.unmodifiableMap(merged);
    }
    private static Map<String,Object> validate(Map<String,Object> values,List<ConfigFieldDef> fields) {
        if(values==null || values.size()>64) throw new IllegalArgumentException("插件配置结构不合法");
        var declared=new LinkedHashMap<String,ConfigFieldDef>();fields.forEach(f->declared.put(f.key(),f));
        var result=new LinkedHashMap<String,Object>();
        for(var entry:values.entrySet()) {
            var field=declared.get(entry.getKey());
            if(field==null) throw new IllegalArgumentException("插件配置包含未声明或敏感字段");
            if(entry.getValue()!=null) result.put(entry.getKey(),validateValue(field,entry.getValue(),false));
        }
        return Collections.unmodifiableMap(result);
    }
    private static Object validateValue(ConfigFieldDef field,Object value,boolean schemaDefault) {
        return com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec.value(field,value,schemaDefault);
    }
}
