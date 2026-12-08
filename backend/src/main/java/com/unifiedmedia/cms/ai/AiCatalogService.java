package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.security.resolve.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

@Service
public class AiCatalogService {
    public static final Set<String> PURPOSES=Set.of("default","book_analysis","web_metadata","text_extraction");
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final SecretConfigWriteService writer;
    private final SecretConfigValueResolver resolver;
    private final AiHttp http;
    private final org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.plugin.Pf4jPluginManager> plugins;
    // Pf4jPluginManager 本身依赖 AiCapabilityService→本类，构造期直注会成环；ObjectProvider 预检时才解析。
    public AiCatalogService(JdbcTemplate jdbc,ObjectMapper mapper,SecretConfigWriteService writer,SecretConfigValueResolver resolver,AiHttp http,org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.plugin.Pf4jPluginManager> plugins){this.jdbc=jdbc;this.mapper=mapper;this.writer=writer;this.resolver=resolver;this.http=http;this.plugins=plugins;}
    public record ModelInput(String modelKey,String name,Integer contextWindow,Integer maxOutputTokens,List<String> capabilities,String reasoningEffort,Integer timeoutSeconds) { }
    public record ModelMetadata(Integer contextWindow,Integer maxOutputTokens) { }
    public record Draft(UUID id,Integer revision,String name,String protocol,String baseUrl,SecretFieldUpdate apiKey,List<ModelInput> models,String verificationToken,String selectedModelKey) {
        @Override public String toString(){return "AiServiceDraft{credential=***}";}
    }
    public record Probe(Draft service,String modelKey,boolean inference,boolean confirmUsage) {
        @Override public String toString(){return "AiProbe{credential=***}";}
    }
    public record ProbeResult(boolean connected,List<String> models,Map<String,ModelMetadata> modelDetails,String verificationToken,String answer) { }
    public record ModelView(UUID id,String modelKey,String name,Integer contextWindow,Integer maxOutputTokens,List<String> capabilities,String reasoningEffort,int timeoutSeconds) { }
    public record ModelCatalog(List<String> models,Map<String,ModelMetadata> modelDetails,Instant fetchedAt) { }
    public record ServiceView(UUID id,int revision,String name,String protocol,String baseUrl,boolean keyConfigured,List<ModelView> models,ModelCatalog modelCatalog,String selectedModelKey) { }
    public record Catalog(List<ServiceView> services,Map<String,UUID> bindings) { }
    /** 删除预检的占用明细：kind=plugin|internet|purpose；插件带回显示名与配置字段，供界面给出去向而不是一句拒绝。 */
    public record UsageView(String kind,String pluginId,String pluginName,String nodeType,String fieldKey,String purpose) { }
    public record ModelUsageView(UUID id,String modelKey,String name,List<UsageView> usages) { }
    private record Row(UUID id,int revision,String name,String protocol,String baseUrl,Object key) {
        @Override public String toString(){return "AiServiceRow{credential=***}";}
    }
    private record Receipt(String fingerprint,Instant expires,ModelCatalog catalog) { }
    private final Map<String,Receipt> receipts=new ConcurrentHashMap<>();
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
    private static ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception e){throw bad("配置格式无效");}}
    private Object parse(String value){if(value==null)return null;try{return mapper.readValue(value,new TypeReference<Map<String,Object>>(){});}catch(Exception e){throw conflict("凭据引用不可读取，请重新配置");}}
    private Row row(UUID id){
        if(id==null)return null;
        return jdbc.query("SELECT * FROM ai_service_connections WHERE id=?",(rs,n)->new Row(id,rs.getInt("revision"),rs.getString("name"),rs.getString("protocol"),rs.getString("base_url"),parse(rs.getString("api_key"))),id).stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"模型服务不存在，请刷新"));
    }
    private List<String> capabilities(String value){try{return mapper.readValue(value,new TypeReference<List<String>>(){});}catch(Exception e){throw conflict("模型能力配置无法读取，请重新配置");}}
    private List<ModelView> models(UUID id){return jdbc.query("SELECT * FROM ai_models WHERE service_id=? ORDER BY name,model_key",(rs,n)->new ModelView(rs.getObject("id",UUID.class),rs.getString("model_key"),rs.getString("name"),rs.getObject("context_window",Integer.class),rs.getObject("max_output_tokens",Integer.class),capabilities(rs.getString("capabilities")),rs.getString("reasoning_effort"),rs.getInt("timeout_seconds")),id);}
    private ModelCatalog savedCatalog(UUID id){String value=jdbc.queryForObject("SELECT model_catalog::text FROM ai_service_connections WHERE id=?",String.class,id);if(value==null)return null;try{return mapper.readValue(value,ModelCatalog.class);}catch(Exception e){throw conflict("模型列表无法读取，请刷新模型列表");}}
    /** Materialize a feature selection from the saved catalog without probing or changing the test selection. */
    @Transactional
    public UUID ensureCatalogModel(UUID serviceId,String modelKey){
        String key=text(modelKey,250,"模型ID");
        if(serviceId==null||jdbc.query("SELECT id FROM ai_service_connections WHERE id=? FOR SHARE",(rs,n)->rs.getObject(1,UUID.class),serviceId).isEmpty())throw bad("所选服务已不存在，请重新选择");
        var existing=jdbc.query("SELECT id FROM ai_models WHERE service_id=? AND model_key=?",(rs,n)->rs.getObject(1,UUID.class),serviceId,key);
        if(!existing.isEmpty())return existing.get(0);
        var catalog=savedCatalog(serviceId);
        if(catalog==null||catalog.models()==null||!catalog.models().contains(key))throw bad("所选模型不在已保存的模型列表中，请刷新列表后重新选择");
        var details=catalog.modelDetails()==null?null:catalog.modelDetails().get(key);
        Integer context=details==null?null:details.contextWindow(),output=details==null?null:details.maxOutputTokens();
        validateModel(new ModelInput(key,null,context,output,List.of(),"auto",120));
        jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens) VALUES (?,?,?,?,?,?) ON CONFLICT(service_id,model_key) DO NOTHING",UUID.randomUUID(),serviceId,key,key,context,output);
        return jdbc.queryForObject("SELECT id FROM ai_models WHERE service_id=? AND model_key=?",UUID.class,serviceId,key);
    }
    private ServiceView view(Row row){return new ServiceView(row.id,row.revision,row.name,row.protocol,row.baseUrl,row.key!=null,models(row.id),savedCatalog(row.id),jdbc.queryForObject("SELECT selected_model_key FROM ai_service_connections WHERE id=?",String.class,row.id));}
    @Transactional(readOnly=true)
    public Catalog catalog(){
        var services=jdbc.query("SELECT id FROM ai_service_connections ORDER BY created_at,id",(rs,n)->view(row(rs.getObject(1,UUID.class))));
        var bindings=new LinkedHashMap<String,UUID>();
        jdbc.query("SELECT purpose,model_id FROM ai_model_bindings ORDER BY purpose",rs->{bindings.put(rs.getString(1),rs.getObject(2,UUID.class));});
        return new Catalog(services,bindings);
    }
    private String endpoint(Draft draft){
        if(draft==null||!"openai".equals(draft.protocol))throw bad("仅支持OpenAI兼容接口");
        String value=Objects.toString(draft.baseUrl,"").trim().replaceAll("/+$","");
        try {var uri=URI.create(value);
            if(!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||uri.getPort()==0||uri.getPort()>65535||value.length()>2048||value.chars().anyMatch(c->c<=32||c==127))throw new IllegalArgumentException();
        }catch(Exception invalid){throw bad("请输入有效的服务接口地址，不要附带密钥或查询参数");}
        return value;
    }
    private SecretFieldUpdate change(Draft draft){return draft.apiKey==null?SecretFieldUpdate.keep():draft.apiKey;}
    private <T>T key(Draft draft,String base,Function<String,T> operation){
        var change=change(draft);var prior=row(draft.id);
        if(change.action()==SecretUpdateAction.REPLACE){
            String value=change.value();
            if(value==null||value.isBlank()||value.length()>16000||value.chars().anyMatch(c->c<=32||c==127))throw bad("请输入有效的API Key");
            return operation.apply(value);
        }
        if(change.action()==null||change.value()!=null)throw bad("密钥操作无效");
        if(change.action()==SecretUpdateAction.CLEAR)return operation.apply(null);
        if(prior!=null&&prior.key!=null){
            if(!base.equals(prior.baseUrl)||!draft.protocol.equals(prior.protocol))throw bad("更换服务地址或接口类型后，请重新填写Key，不能将旧密钥发往新地址");
            try(var saved=resolver.resolveSensitiveValue(prior.key).orElseThrow(()->conflict("已保存密钥不可读取，请重新填写"))){
                byte[] bytes=saved.copyBytes();try{return operation.apply(new String(bytes,StandardCharsets.UTF_8));}finally{Arrays.fill(bytes,(byte)0);}
            }
        }
        return operation.apply(null);
    }
    private static String fingerprint(Draft draft,String base,String key){
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((draft.protocol+"\n"+base+"\n"+Objects.toString(key,"")).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception impossible){throw new IllegalStateException();}
    }
    public static String endpoint(String protocol,String base,String path){
        String prefix=URI.create(base).getPath();
        return base+("openai".equals(protocol)&&(prefix==null||prefix.isEmpty()||prefix.equals("/"))?"/v1":"")+path;
    }
    /** OpenCode Go（订阅套餐）网关要求每个请求携带稳定会话头（官方 harnesses 文档）。
     *  值按服务派生，不含任何密钥材料；非 OpenCode 入口不发送任何额外头。 */
    public static Map<String,String> sessionHeaders(String base,UUID serviceId){
        try{
            var uri=URI.create(base);
            var path=uri.getPath()==null?"":uri.getPath();
            if("opencode.ai".equalsIgnoreCase(uri.getHost())&&path.startsWith("/inference"))
                return Map.of("x-opencode-session","ses_umc_"+(serviceId==null?"probe":serviceId));
        }catch(Exception ignored){}
        return Map.of();
    }
    public ProbeResult probe(Probe probe){
        if(probe==null||probe.service==null)throw bad("请填写服务配置");
        var draft=probe.service;String base=endpoint(draft);var saved=row(draft.id);
        if(probe.inference&&!probe.confirmUsage)throw bad("测试回答可能消耗模型额度，请先确认");
        return key(draft,base,key->{
            String fingerprint=fingerprint(draft,base,key);
            receipts.entrySet().removeIf(entry->entry.getValue().fingerprint.equals(fingerprint)||!entry.getValue().expires.isAfter(Instant.now()));
            List<String> available=new ArrayList<>();var details=new LinkedHashMap<String,ModelMetadata>();String answer=null;
            if(probe.inference){
                String model=text(probe.modelKey,250,"模型ID");
                var configured=(draft.models==null?List.<ModelInput>of():draft.models).stream().filter(m->m!=null&&model.equals(Objects.toString(m.modelKey,"").trim())).findFirst().orElse(null);
                if(configured!=null)validateModel(configured);
                var body=new LinkedHashMap<String,Object>();body.put("model",model);body.put("stream",false);
                body.put("messages",List.of(Map.of("role","user","content","Reply with OK only.")));
                // The allowance includes reasoning. Testing a thinking model with 256 tokens can
                // exhaust the whole answer before OK; use the same capacity policy as consumers.
                var capacity=new com.unifiedmedia.cms.pipeline.spi.AiCapability.Model(
                        new com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef(new UUID(0,0),model),"probe",model,
                        configured==null?null:configured.contextWindow,configured==null?null:configured.maxOutputTokens,Set.of());
                body.put("max_tokens",com.unifiedmedia.cms.pipeline.spi.AiRequestBudget.plan(capacity,512).outputTokens());
                if(configured!=null&&configured.reasoningEffort!=null&&!"auto".equals(configured.reasoningEffort))body.put("reasoning_effort",configured.reasoningEffort);
                var response=http.request(endpoint(draft.protocol,base,"/chat/completions"),key,body,configured!=null&&configured.timeoutSeconds!=null?Math.min(configured.timeoutSeconds,60):60,sessionHeaders(base,draft.id),()->false);
                var choice=response.path("choices").path(0);
                if("length".equals(choice.path("finish_reason").asText()))throw new AiServiceException(AiServiceException.Code.OUTPUT_LIMIT);
                if(Set.of("content_filter","tool_calls","function_call").contains(choice.path("finish_reason").asText()))throw new AiServiceException(AiServiceException.Code.INVALID_RESPONSE);
                var result=choice.path("message").path("content");
                if(result.isNull()||result.isMissingNode()||result.isTextual()&&result.asText().isBlank())throw new AiServiceException(AiServiceException.Code.EMPTY_RESPONSE);
                if(!result.isTextual())throw new AiServiceException(AiServiceException.Code.INVALID_RESPONSE);
                answer=result.asText().substring(0,Math.min(result.asText().length(),500));
            }else{
                var response=http.request(endpoint(draft.protocol,base,"/models"),key,null,15,sessionHeaders(base,draft.id),()->false);
                var items=response.path("data");
                if(!items.isArray())throw conflict("模型列表格式无法识别，可手动添加模型后测试回答");
                for(var item:items){var model=item.path("id");if(model.isTextual()&&!model.asText().isBlank()&&model.asText().length()<=250&&available.size()<2000){available.add(model.asText());
                    var context=positive(item.path("context_length"));var output=positive(item.path("max_output_tokens"));
                    if(output==null)output=positive(item.path("top_provider").path("max_completion_tokens"));
                    if(context!=null&&output!=null&&output>context)output=null;
                    if(context!=null||output!=null)details.putIfAbsent(model.asText(),new ModelMetadata(context,output));
                }}
            }
            if(receipts.size()>1024)receipts.clear();
            var names=available.stream().distinct().sorted().toList();
            var snapshot=probe.inference?null:new ModelCatalog(names,details,Instant.now());
            // Only refresh the saved connection's catalog. Draft credentials/addresses wait for Save.
            if(snapshot!=null&&saved!=null&&Objects.equals(draft.revision,saved.revision)&&base.equals(saved.baseUrl)&&draft.protocol.equals(saved.protocol)&&change(draft).action()==SecretUpdateAction.KEEP)
                jdbc.update("UPDATE ai_service_connections SET model_catalog=CAST(? AS jsonb) WHERE id=? AND revision=?",json(snapshot),saved.id,saved.revision);
            String token=UUID.randomUUID().toString();receipts.put(token,new Receipt(fingerprint,Instant.now().plusSeconds(600),snapshot));
            return new ProbeResult(true,names,details,token,answer);
        });
    }
    private static String text(String value,int max,String label){if(value==null||value.isBlank()||value.length()>max||value.chars().anyMatch(c->c<32||c==127))throw bad("请填写有效的"+label);return value.trim();}
    private static Integer positive(com.fasterxml.jackson.databind.JsonNode value){return value.isIntegralNumber()&&value.canConvertToInt()&&value.intValue()>0?value.intValue():null;}
    private static void validateModel(ModelInput model){
        if(model.contextWindow!=null&&model.contextWindow<=0||model.maxOutputTokens!=null&&model.maxOutputTokens<=0)throw bad("Token数量须为正整数，未知时请留空");
        if(model.contextWindow!=null&&model.maxOutputTokens!=null&&model.maxOutputTokens>model.contextWindow)throw bad("最大输出不能大于上下文窗口");
        if(model.capabilities!=null&&(!Set.of("vision","tools","structured_output","thinking").containsAll(model.capabilities)||new HashSet<>(model.capabilities).size()!=model.capabilities.size()))throw bad("模型能力配置无效");
        if(!Set.of("auto","none","low","medium","high").contains(Objects.toString(model.reasoningEffort,"auto"))||model.timeoutSeconds!=null&&(model.timeoutSeconds<5||model.timeoutSeconds>900))throw bad("模型参数不合法");
        if(model.reasoningEffort!=null&&!"auto".equals(model.reasoningEffort)&&(model.capabilities==null||!model.capabilities.contains("thinking")))throw bad("请先标记模型支持思考，再设置推理强度");
    }
    @Transactional
    public ServiceView save(Draft draft){
        String base=endpoint(draft),name=text(draft.name,120,"服务名称");var prior=row(draft.id);var change=change(draft);
        if(prior!=null&&!Objects.equals(draft.revision,prior.revision))throw conflict("配置已被其他页面修改，请刷新后重试");
        boolean needsCheck=prior==null||!base.equals(prior.baseUrl)||!draft.protocol.equals(prior.protocol)||change.action()==SecretUpdateAction.REPLACE;
        if(needsCheck)key(draft,base,key->{var receipt=draft.verificationToken==null?null:receipts.get(draft.verificationToken);
            if(receipt==null||!receipt.expires.isAfter(Instant.now())||!receipt.fingerprint.equals(fingerprint(draft,base,key)))throw conflict("请先检查当前连接成功，再保存配置");return null;});
        Object protectedKey=change.action()==SecretUpdateAction.REPLACE?writer.protectForPersistence(change.value()):writer.protectForUpdate(prior==null?null:prior.key,change);
        var input=draft.models==null?List.<ModelInput>of():draft.models;
        if(input.size()>500)throw bad("单个服务最多保存500个模型");
        var keys=new HashSet<String>();for(var model:input){if(model==null||!keys.add(text(model.modelKey,250,"模型ID")))throw bad("模型ID不能重复");if(model.name!=null&&!model.name.isBlank())text(model.name,120,"模型名称");validateModel(model);}
        String selected=draft.selectedModelKey==null||draft.selectedModelKey.isBlank()?null:text(draft.selectedModelKey,250,"所选模型");
        if(selected!=null&&!keys.contains(selected))throw bad("所选模型缺少配置，请重新选择");
        UUID id=prior==null?UUID.randomUUID():prior.id;
        if(prior==null)jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,api_key) VALUES (?,?,?,?,CAST(? AS jsonb))",id,name,draft.protocol,base,protectedKey==null?null:json(protectedKey));
        else if(jdbc.update("UPDATE ai_service_connections SET name=?,protocol=?,base_url=?,api_key=CAST(? AS jsonb),revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND revision=?",name,draft.protocol,base,protectedKey==null?null:json(protectedKey),id,prior.revision)!=1)throw conflict("配置已修改，请刷新");
        jdbc.update("UPDATE ai_service_connections SET selected_model_key=? WHERE id=?",selected,id);
        if(needsCheck||change.action()==SecretUpdateAction.CLEAR){
            var checked=draft.verificationToken==null?null:receipts.get(draft.verificationToken);
            jdbc.update("UPDATE ai_service_connections SET model_catalog=CAST(? AS jsonb) WHERE id=?",needsCheck&&checked!=null&&checked.catalog!=null?json(checked.catalog):null,id);
        }
        for(var existing:models(id))if(!keys.contains(existing.modelKey)){ensureUnused(existing.id);jdbc.update("DELETE FROM ai_models WHERE id=?",existing.id);}
        for(var model:input)jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens,capabilities,reasoning_effort,timeout_seconds) VALUES (?,?,?,?,?,?,CAST(? AS jsonb),?,?) ON CONFLICT(service_id,model_key) DO UPDATE SET name=EXCLUDED.name,context_window=EXCLUDED.context_window,max_output_tokens=EXCLUDED.max_output_tokens,capabilities=EXCLUDED.capabilities,reasoning_effort=EXCLUDED.reasoning_effort,timeout_seconds=EXCLUDED.timeout_seconds",UUID.randomUUID(),id,model.modelKey.trim(),model.name==null||model.name.isBlank()?model.modelKey.trim():model.name.trim(),model.contextWindow,model.maxOutputTokens,json(model.capabilities==null?List.of():model.capabilities),model.reasoningEffort==null?"auto":model.reasoningEffort,model.timeoutSeconds==null?120:model.timeoutSeconds);
        return view(row(id));
    }
    private void ensureUnused(UUID model){
        if(jdbc.queryForObject("SELECT count(*) FROM ai_plugin_model_bindings WHERE model_id=?",Integer.class,model)>0)
            throw conflict("此模型仍被插件使用，请先到对应插件配置中更换或清除模型选择");
        if(jdbc.queryForObject("SELECT count(*) FROM internet_metadata_settings WHERE model_id=?",Integer.class,model)>0)
            throw conflict("此模型用于互联网资料补充，请先到对应设置中更换或清除模型选择");
        if(jdbc.queryForObject("SELECT count(*) FROM ai_model_bindings WHERE model_id=?",Integer.class,model)>0)
            throw conflict("此模型仍被默认或功能选择使用，请先更换对应模型");
    }
    @Transactional public void delete(UUID id){row(id);for(var model:models(id))ensureUnused(model.id);jdbc.update("DELETE FROM ai_service_connections WHERE id=?",id);}
    /** 删除预检：与 ensureUnused 同三张占用表、同一判定口径，但只读并带回实名调用方。 */
    public List<ModelUsageView> usages(UUID id){
        row(id);
        var displayNames=new HashMap<String,String>();
        var manager=plugins.getIfAvailable();
        if(manager!=null)for(var entry:manager.captureBookPluginCatalog())displayNames.put(entry.descriptor().getPluginId(),entry.descriptor().getName());
        var result=new ArrayList<ModelUsageView>();
        for(var model:models(id)){
            var usages=new ArrayList<UsageView>();
            for(var binding:jdbc.query("SELECT plugin_id,node_type,field_key FROM ai_plugin_model_bindings WHERE model_id=? ORDER BY plugin_id,node_type,field_key",(rs,n)->new String[]{rs.getString(1),rs.getString(2),rs.getString(3)},model.id()))
                usages.add(new UsageView("plugin",binding[0],displayNames.getOrDefault(binding[0],binding[0]),binding[1],binding[2],null));
            if(jdbc.queryForObject("SELECT count(*) FROM internet_metadata_settings WHERE model_id=?",Integer.class,model.id())>0)
                usages.add(new UsageView("internet",null,null,null,null,null));
            for(var purpose:jdbc.queryForList("SELECT purpose FROM ai_model_bindings WHERE model_id=? ORDER BY purpose",String.class,model.id()))
                usages.add(new UsageView("purpose",null,null,null,null,purpose));
            if(!usages.isEmpty())result.add(new ModelUsageView(model.id(),model.modelKey(),model.name(),List.copyOf(usages)));
        }
        return result;
    }
    @Transactional public Catalog bindings(Map<String,UUID> bindings){
        // Serialize the small shared binding set to avoid interleaved replace-all writes.
        jdbc.execute("LOCK TABLE ai_model_bindings IN EXCLUSIVE MODE");
        if(bindings==null||!PURPOSES.containsAll(bindings.keySet()))throw bad("功能模型选择无效");
        for(var id:bindings.values())if(id!=null&&jdbc.queryForObject("SELECT count(*) FROM ai_models WHERE id=?",Integer.class,id)!=1)throw bad("选择的模型不存在，请刷新");
        jdbc.update("DELETE FROM ai_model_bindings");bindings.forEach((purpose,id)->{if(id!=null)jdbc.update("INSERT INTO ai_model_bindings(purpose,model_id) VALUES (?,?)",purpose,id);});return catalog();
    }

}
