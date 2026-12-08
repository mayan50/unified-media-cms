package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.security.resolve.*;
import com.unifiedmedia.cms.service.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

@Service
public class WebSearchSettingsService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private InternetEvidenceCache evidenceCache;
    private final WebSearchProviderRegistry registry;private final SettingsService settings;private final ObjectMapper mapper;
    private final WebSearchBudget budget;private final AppSettingRepository repository;private final PluginConfigurationSupport configurations;
    private record Verification(String provider,String fingerprint,Instant expiresAt) { }
    private final Map<String,Verification> verifications=new java.util.concurrent.ConcurrentHashMap<>();
    public WebSearchSettingsService(WebSearchProviderRegistry registry,SettingsService settings,ObjectMapper mapper,SecretConfigWriteService secrets,SecretConfigValueResolver resolver,WebSearchBudget budget,AppSettingRepository repository){
        this(registry,settings,mapper,secrets,resolver,budget,repository,new PluginConfigurationSupport(secrets,resolver,null));
    }
    @org.springframework.beans.factory.annotation.Autowired
    public WebSearchSettingsService(WebSearchProviderRegistry registry,SettingsService settings,ObjectMapper mapper,SecretConfigWriteService secrets,SecretConfigValueResolver resolver,WebSearchBudget budget,AppSettingRepository repository,PluginConfigurationSupport configurations){
        this.registry=registry;this.settings=settings;this.mapper=mapper;this.budget=budget;this.repository=repository;this.configurations=configurations;
    }
    public record Update(String engine,Integer monthlyRequestLimit,SecretFieldUpdate apiKey,String verificationToken,Map<String,Object> values,Map<String,SecretFieldUpdate> secretUpdates){
        public Update(String engine,Integer limit,SecretFieldUpdate key){this(engine,limit,key,null,null,null);}
        public Update(String engine,Integer limit,SecretFieldUpdate key,String token){this(engine,limit,key,token,null,null);}
        @Override public String toString(){return "WebSearchUpdate{content=***}";}
    }
    public record View(String engine,List<String> engines,Integer monthlyRequestLimit,boolean keyConfigured,int used,boolean connectionCheckSupported,boolean connectionCheckConsumesSearch,
                       List<ConfigFieldDef> fields,Map<String,Object> values,List<PluginConfigurationSupport.SecretState> secrets,Set<String> required,boolean configured,Map<String,String> engineLabels){
        public View(String engine,List<String> engines,Integer limit,boolean key,int used,boolean supported){this(engine,engines,limit,key,used,supported,false);}
        public View(String engine,List<String> engines,Integer limit,boolean key,int used,boolean supported,boolean metered){this(engine,engines,limit,key,used,supported,metered,List.of(),Map.of(),List.of(),Set.of(),key,Map.of());}
    }
    public record Request(String query,boolean confirmUsage,String engine,SecretFieldUpdate apiKey,Map<String,Object> values,Map<String,SecretFieldUpdate> secretUpdates){
        public Request(String query,boolean confirm){this(query,confirm,null,null,null,null);}
        public Request(String query,boolean confirm,String engine,SecretFieldUpdate key){this(query,confirm,engine,key,null,null);}
        @Override public String toString(){return "WebSearchTest{content=***}";}
    }
    public record CheckRequest(SecretFieldUpdate apiKey,boolean confirmUsage,Map<String,Object> values,Map<String,SecretFieldUpdate> secretUpdates){
        public CheckRequest(SecretFieldUpdate key){this(key,false,null,null);}
        public CheckRequest(SecretFieldUpdate key,boolean confirm){this(key,confirm,null,null);}
        @Override public String toString(){return "WebSearchCheck{content=***}";}
    }
    public record Check(String status,WebSearchProvider.AccountInfo account,Instant checkedAt,String verificationToken){
        public Check(String status,WebSearchProvider.AccountInfo account,Instant at){this(status,account,at,null);}
    }
    private String key(String id){return "plugin.web-search."+id;}
    private static ResponseStatusException invalid(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
    private Map<String,Object> load(String key){return settings.getSetting(key).map(row->{try{
        Map<String,Object> result=mapper.readValue(row.getSettingValue(),new TypeReference<>(){});if(result==null)throw new IllegalArgumentException();return result;
    }catch(Exception bad){throw invalid("搜索配置读取失败，请重新加载");}}).orElseGet(Map::of);}
    private Map<String,Object> values(String id,WebSearchProvider provider,Map<String,Object> draft){
        if(draft!=null)return provider.configuration().values(draft);
        Object saved=load(key(id)).get("values");if(saved==null)return provider.configuration().values(Map.of());
        if(!(saved instanceof Map<?,?> map)||map.keySet().stream().anyMatch(k->!(k instanceof String)))throw invalid("搜索配置读取失败，请重新加载");
        return provider.configuration().values(mapper.convertValue(map,new TypeReference<Map<String,Object>>(){}));
    }
    private Map<String,SecretFieldUpdate> changes(SecretFieldUpdate legacy,Map<String,SecretFieldUpdate> changes){
        var result=new LinkedHashMap<String,SecretFieldUpdate>(changes==null?Map.of():changes);
        if(legacy!=null){if(result.containsKey("apiKey"))throw invalid("凭据操作重复");result.put("apiKey",legacy);}return result;
    }
    public View view(String id){return view(id,registry.require(id));}
    private View view(String id,WebSearchProvider provider){
        var saved=load(key(id));Object engine=saved.getOrDefault("engine",provider.engines().get(0));
        Object cap=saved.containsKey("monthlyRequestLimit")?saved.get("monthlyRequestLimit"):provider.defaultMonthlyRequestLimit();
        if(!(engine instanceof String name)||!provider.engines().contains(name)||cap!=null&&(!(cap instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()<1))throw invalid("搜索配置读取失败，请重新加载");
        var spec=provider.configuration();var values=values(id,provider,null);var refs=load(key(id)+".secrets");var states=configurations.states(spec,refs);boolean ready=true;
        try{spec.validateRequired(values,states.stream().filter(s->s.configured()&&!s.error()).map(PluginConfigurationSupport.SecretState::key).collect(java.util.stream.Collectors.toSet()));}catch(RuntimeException missing){ready=false;}
        if(states.stream().anyMatch(PluginConfigurationSupport.SecretState::error))ready=false;
        return new View(name,provider.engines(),cap==null?null:((Number)cap).intValue(),refs.containsKey("apiKey"),budget.used(id),provider.supportsConnectionCheck(),provider.connectionCheckConsumesSearch(),spec.fields().stream().filter(f->!f.sensitive()).toList(),values,states,spec.required(),ready,provider.engineLabels());
    }
    @Transactional public View save(String id,Update update){
        var provider=registry.require(id);if(update==null||!provider.engines().contains(update.engine())||update.monthlyRequestLimit()!=null&&update.monthlyRequestLimit()<1)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择支持的搜索引擎；本机上限须为正整数或留空");
        var spec=provider.configuration();var values=values(id,provider,update.values());var changes=changes(update.apiKey(),update.secretUpdates());var prior=load(key(id)+".secrets");
        configurations.guardEndpointChange(spec,values(id,provider,null),values,prior,changes);
        boolean needsCheck=!values.equals(values(id,provider,null))||changes.values().stream().anyMatch(c->c!=null&&c.action()==SecretUpdateAction.REPLACE);
        if(needsCheck)withConfiguration(id,provider,values,changes,null,configuration->{
            var receipt=update.verificationToken()==null?null:verifications.get(update.verificationToken());
            if(receipt==null||!receipt.provider().equals(id)||!receipt.fingerprint().equals(fingerprint(spec,configuration))||!receipt.expiresAt().isAfter(Instant.now()))throw invalid("请先检查当前连接成功后再保存");return null;
        });
        var protectedValues=configurations.protect(spec,prior,changes);
        settings.saveSetting(key(id)+".secrets",protectedValues);
        var saved=new LinkedHashMap<>(load(key(id)));saved.put("engine",update.engine());saved.put("monthlyRequestLimit",update.monthlyRequestLimit());saved.put("values",values);
        settings.saveSetting(key(id),saved);repository.flush();return view(id);
    }
    public Check check(String id){return check(id,null);}
    public Check check(String id,CheckRequest request){
        var provider=registry.require(id);if(!provider.supportsConnectionCheck())return new Check("UNSUPPORTED",null,null);
        if(provider.connectionCheckConsumesSearch()&&(request==null||!request.confirmUsage()))throw invalid("连接检查会消耗一次搜索额度，请先确认");
        var values=values(id,provider,request==null?null:request.values());var updates=changes(request==null?null:request.apiKey(),request==null?null:request.secretUpdates());
        return withConfiguration(id,provider,values,updates,null,configuration->{
            String fingerprint=fingerprint(provider.configuration(),configuration);
            verifications.entrySet().removeIf(e->e.getValue().provider().equals(id)&&e.getValue().fingerprint().equals(fingerprint));
            if(provider.connectionCheckConsumesSearch())budget.reserve(id,view(id).monthlyRequestLimit(),null);
            var account=provider.checkConfiguredConnection(configuration);var now=Instant.now();
            verifications.entrySet().removeIf(e->!e.getValue().expiresAt().isAfter(now));if(verifications.size()>=1024)verifications.clear();
            String token=UUID.randomUUID().toString();verifications.put(token,new Verification(id,fingerprint,now.plusSeconds(600)));return new Check("CONNECTED",account,now,token);
        });
    }
    public List<WebSearchProvider.Result> search(String id,Request request){
        var provider=registry.require(id);var saved=view(id);if(request==null||!request.confirmUsage())throw invalid("请确认本次搜索测试；请求尚未发送");
        return execute(provider,saved,request.query(),request.engine()==null?saved.engine():request.engine(),values(id,provider,request.values()),changes(request.apiKey(),request.secretUpdates()),null,false);
    }
    public List<WebSearchProvider.Result> searchConfigured(String id,String query,View config){
        var provider=registry.require(id);return execute(provider,config,query,config.engine(),config.values(),Map.of(),null,true);
    }
    public record Frozen(View config,Object apiKey,String providerVersion,Map<String,Object> credentials){
        public Frozen(View config,Object key){this(config,key,null,null);}
        public Frozen(View config,Object key,String version){this(config,key,version,null);}
        @Override public String toString(){return "FrozenSearch{credentials=***}";}
    }
    public Frozen freeze(String id){
        var entry=registry.entry(id);var config=view(id,entry.provider());var refs=load(key(id)+".secrets");
        withConfiguration(id,entry.provider(),config.values(),Map.of(),refs,c->null);
        return new Frozen(config,refs.get("apiKey"),entry.version(),Collections.unmodifiableMap(new LinkedHashMap<>(refs)));
    }
    void validateFrozen(String id,Frozen frozen){entryForFrozen(id,frozen);}
    private WebSearchProviderRegistry.Entry entryForFrozen(String id,Frozen frozen){
        var entry=registry.entry(id);if(!Objects.equals(entry.version(),frozen.providerVersion()))throw invalid("本次整理的搜索插件版本已变化或缺少版本快照，请重新发起整理");return entry;
    }
    public List<WebSearchProvider.Result> searchFrozen(String id,String query,Frozen frozen){
        var entry=entryForFrozen(id,frozen);Map<String,Object> refs=frozen.credentials()==null?(frozen.apiKey()==null?Map.of():Map.of("apiKey",frozen.apiKey())):frozen.credentials();
        return execute(entry.provider(),frozen.config(),query,frozen.config().engine(),frozen.config().values(),Map.of(),refs,true);
    }
    private List<WebSearchProvider.Result> execute(WebSearchProvider provider,View config,String text,String engine,Map<String,Object> values,Map<String,SecretFieldUpdate> drafts,Map<String,Object> references,boolean cacheAllowed){
        if(!provider.engines().contains(engine))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择支持的搜索引擎");
        var query=new WebSearchProvider.Query(text,engine,10);
        return withConfiguration(provider.id(),provider,values,drafts,references,configuration->{
            // Explicit connection/testing requests retain their fresh-request contract. Organizer
            // calls have no draft credentials and reuse evidence before reserving paid allowance.
            if(evidenceCache!=null && cacheAllowed) {
                String cacheKey=InternetEvidenceCache.key("search-v1\n"+provider.id()+"\n"+registry.entry(provider.id()).version()+"\n"+engine+"\n"+text+"\n"+fingerprint(provider.configuration(),configuration));
                String payload=evidenceCache.readThrough(cacheKey,()->{
                    try {return mapper.writeValueAsString(fetchSearch(provider,config,query,configuration));}
                    catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);}
                });
                try {return mapper.readValue(payload,new TypeReference<List<WebSearchProvider.Result>>(){});}
                catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);}
            }
            return fetchSearch(provider,config,query,configuration);
        });
    }
    private List<WebSearchProvider.Result> fetchSearch(WebSearchProvider provider,View config,WebSearchProvider.Query query,PluginCallConfiguration configuration) {
            Integer hourly=null;
            if(provider.supportsConnectionCheck()&&!provider.connectionCheckConsumesSearch()){
                WebSearchProvider.AccountInfo account=null;try{account=provider.checkConfiguredConnection(configuration);}catch(WebSearchException failure){if(failure.code()==WebSearchException.Code.AUTH)throw failure;}
                if(account!=null){if(account.remaining()!=null&&account.remaining()<=0)throw new WebSearchException(WebSearchException.Code.QUOTA);hourly=account.hourlyLimit();
                    if(hourly!=null&&account.hourlyUsed()!=null&&account.hourlyUsed()>=hourly)throw new WebSearchException(WebSearchException.Code.RATE_LIMIT);}
            }
            Integer current=view(provider.id()).monthlyRequestLimit(),effective=config.monthlyRequestLimit();if(effective==null)effective=current;else if(current!=null)effective=Math.min(effective,current);
            budget.reserve(provider.id(),effective,hourly);return WebSearchResults.normalize(provider.searchConfigured(query,configuration),query.count());
    }
    private <T>T withConfiguration(String id,WebSearchProvider provider,Map<String,Object> values,Map<String,SecretFieldUpdate> drafts,Map<String,Object> frozen,Function<PluginCallConfiguration,T> operation){
        try{
            var spec=provider.configuration();Map<String,Object> refs=frozen==null?load(key(id)+".secrets"):frozen;
            if(frozen==null)configurations.guardEndpointChange(spec,values(id,provider,null),values,refs,drafts);
            try(var configuration=configurations.borrow(spec,spec.values(values),refs,drafts)){return operation.apply(configuration);}
        }catch(WebSearchException failure){throw new WebSearchFailure(failure.code());}
        catch(SecretResolutionException failure){throw invalid("已保存的插件凭据无法读取，请重新配置");}
        catch(IllegalArgumentException failure){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,failure.getMessage());}
    }
    private String fingerprint(PluginConfigurationSpec spec,PluginCallConfiguration configuration){
        try{var hash=java.security.MessageDigest.getInstance("SHA-256");hash.update(mapper.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(configuration.values()));
            for(var field:spec.fields())if(field.sensitive()){hash.update(field.key().getBytes(java.nio.charset.StandardCharsets.UTF_8));hash.update((byte)0);byte[] value=configuration.secret(field.key());if(value!=null)hash.update(value);hash.update((byte)0);}
            return HexFormat.of().formatHex(hash.digest());
        }catch(Exception invalid){throw invalid("插件配置无法校验");}
    }
}
