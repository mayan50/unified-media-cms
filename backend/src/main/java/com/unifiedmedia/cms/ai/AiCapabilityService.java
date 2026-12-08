package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.*;

/** Host-only credentials and transport. Never a public HTTP inference proxy. */
@Service
public class AiCapabilityService {
    public static final String RUN_SNAPSHOTS="ai.executionSnapshots";
    public record ExecutionSnapshot(String consumer,AiCapability.ModelRef reference,Connection connection){
        @Override public String toString(){return "AiExecutionSnapshot{connection=***}";}
    }
    private final JdbcTemplate jdbc;
    private final AiCatalogService catalog;
    private final SecretConfigValueResolver secrets;
    private final ObjectMapper mapper;
    private final AiHttp http;
    private final com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard cancellationGuard;
    public AiCapabilityService(JdbcTemplate jdbc,AiCatalogService catalog,SecretConfigValueResolver secrets,ObjectMapper mapper,AiHttp http,
            com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard cancellationGuard) {
        this.jdbc=jdbc;this.catalog=catalog;this.secrets=secrets;this.mapper=mapper;this.http=http;this.cancellationGuard=cancellationGuard;
    }
    /** Caller must be a validated host component or plugin owner. Not an untrusted request parameter. */
    public AiCapability forConsumer(String consumer) {
        if(consumer==null||!consumer.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))throw new IllegalArgumentException("AI消费方无效");
        return new AiCapability() {
            public List<Model> models(){try{return availableModels();}catch(AiCapabilityException safe){throw safe;}catch(RuntimeException invalid){throw new AiCapabilityException(CONFIGURATION);}}
            public Session open(ModelRef ref,Context context){Objects.requireNonNull(context);try{return openForContext(ref,context,consumer);}catch(AiCapabilityException safe){throw safe;}catch(RuntimeException invalid){throw new AiCapabilityException(CONFIGURATION);}}
        };
    }
    private List<AiCapability.Model> availableModels(){
        var result=new ArrayList<AiCapability.Model>();
        for(var service:catalog.catalog().services()) {
            var saved=new LinkedHashMap<String,AiCatalogService.ModelView>();service.models().forEach(m->saved.put(m.modelKey(),m));
            var keys=new LinkedHashSet<>(saved.keySet());
            if(service.modelCatalog()!=null)keys.addAll(service.modelCatalog().models());
            for(String key:keys){
                var model=saved.get(key);var details=service.modelCatalog()==null||service.modelCatalog().modelDetails()==null?null:service.modelCatalog().modelDetails().get(key);
                result.add(new AiCapability.Model(new AiCapability.ModelRef(service.id(),key),service.name(),model==null?key:model.name(),
                        model!=null?model.contextWindow():details==null?null:details.contextWindow(),model!=null?model.maxOutputTokens():details==null?null:details.maxOutputTokens(),
                        model==null?Set.of():new HashSet<>(model.capabilities())));
            }
        }
        return List.copyOf(result);
    }
    public record Connection(String protocol,String base,Object credential,AiCapability.Model model,String reasoning,int timeout) {
        @Override public String toString(){return "AiConnection{credential=***}";}
    }
    private AiCapability.Session openSession(AiCapability.ModelRef ref,AiCapability.Context context,String consumer){
        return openFrozen(freeze(ref),context,consumer);
    }
    /** Selected by the fixed workflow, not inferred from executable node types or ports. */
    public record ModelUse(String consumer,String model,boolean optionalAssistance) {
        public ModelUse {
            if(consumer==null||!consumer.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))
                throw new IllegalArgumentException("AI消费方无效");
            if(model==null||model.isBlank())throw new IllegalArgumentException("启用的模型策略尚未选择模型");
        }
        @Override public String toString(){return "ModelUse[consumer="+consumer+", optionalAssistance="+optionalAssistance+"]";}
    }
    public Map<String,Object> freezeRun(Map<String,Object> configs,List<ModelUse> selected) {
        var models=List.copyOf(selected);
        var copy=new LinkedHashMap<String,Object>(configs==null?Map.of():configs);copy.remove(RUN_SNAPSHOTS);
        var uses=new LinkedHashMap<String,ModelUse>();
        for(var use:models)uses.merge(use.consumer()+":"+use.model(),use,
                (first,next)->new ModelUse(first.consumer(),first.model(),first.optionalAssistance()&&next.optionalAssistance()));
        var snapshots=new LinkedHashMap<String,ExecutionSnapshot>();
        for(var entry:uses.entrySet()) {
            var use=entry.getValue();
            try {
                var ref=AiCapability.ModelRef.parse(use.model());
                snapshots.put(entry.getKey(),new ExecutionSnapshot(use.consumer(),ref,freeze(ref)));
            }catch(RuntimeException unavailable){
                // Optional identity assistance may fall back to file evidence. Required analysis may not.
                if(!use.optionalAssistance())throw unavailable;
            }
        }
        if(!snapshots.isEmpty())copy.put(RUN_SNAPSHOTS,mapper.convertValue(List.copyOf(snapshots.values()),List.class));
        return Collections.unmodifiableMap(copy);
    }
    private AiCapability.Session openForContext(AiCapability.ModelRef ref,AiCapability.Context context,String consumer){
        if(context.runId()==null&&context.taskId()==null)return openSession(ref,context,consumer);
        if(context.runId()==null||context.taskId()==null||jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE id=? AND run_id=?",Integer.class,context.taskId(),context.runId())!=1)
            throw new AiCapabilityException(CONFIGURATION);
        String raw=jdbc.queryForObject("SELECT (job_configs_snapshot -> ?)::text FROM pipeline_runs WHERE id=?",String.class,RUN_SNAPSHOTS,context.runId());
        try{
            var snapshots=mapper.readValue(Objects.requireNonNull(raw),new TypeReference<List<ExecutionSnapshot>>(){});
            var selected=snapshots.stream().filter(item->item.consumer().equals(consumer)&&item.reference().equals(ref)).findFirst().orElseThrow();
            return openFrozen(selected.connection(),context,consumer);
        }catch(Exception invalid){throw new AiCapabilityException(CONFIGURATION);}
    }
    /** Host-owned durable configuration, only encrypted references; never returned by public model APIs. */
    public Connection freeze(AiCapability.ModelRef ref){
        Objects.requireNonNull(ref);
        // One query freezes endpoint, encrypted credential reference and model parameters consistently.
        var rows=jdbc.query("SELECT s.name service_name,s.protocol,s.base_url,s.api_key,s.model_catalog,m.name model_name,m.model_key,m.context_window,m.max_output_tokens,m.capabilities,m.reasoning_effort,m.timeout_seconds FROM ai_service_connections s LEFT JOIN ai_models m ON m.service_id=s.id AND m.model_key=? WHERE s.id=?",(rs,n)->{
            try {
                Integer window=null,output=null;String name=ref.modelKey(),reasoning="auto";int timeout=120;Set<String> caps=Set.of();
                if(rs.getString("model_key")!=null){
                    name=rs.getString("model_name");window=rs.getObject("context_window",Integer.class);output=rs.getObject("max_output_tokens",Integer.class);
                    caps=mapper.readValue(rs.getString("capabilities"),new TypeReference<Set<String>>(){});reasoning=rs.getString("reasoning_effort");timeout=rs.getInt("timeout_seconds");
                }else{
                    var cached=mapper.readTree(Objects.toString(rs.getString("model_catalog"),"{}"));boolean found=false;
                    for(var key:cached.path("models"))if(key.isTextual()&&ref.modelKey().equals(key.asText()))found=true;
                    if(!found)throw new AiCapabilityException(CONFIGURATION);
                    var details=cached.path("modelDetails").path(ref.modelKey());window=positiveInt(details.path("contextWindow"));output=positiveInt(details.path("maxOutputTokens"));
                }
                Object credential=rs.getString("api_key")==null?null:mapper.readValue(rs.getString("api_key"),new TypeReference<Map<String,Object>>(){});
                return new Connection(rs.getString("protocol"),rs.getString("base_url"),credential,new AiCapability.Model(ref,rs.getString("service_name"),name,window,output,caps),reasoning,timeout);
            }catch(AiCapabilityException safe){throw safe;}catch(Exception invalid){throw new AiCapabilityException(CONFIGURATION);}
        },ref.modelKey(),ref.serviceId());
        if(rows.size()!=1)throw new AiCapabilityException(CONFIGURATION);
        var frozen=rows.get(0);
        if(!"openai".equals(frozen.protocol()))throw new AiCapabilityException(UNSUPPORTED);
        AiCatalogService.endpoint(frozen.protocol(),frozen.base(),"/chat/completions");
        if(frozen.credential()!=null)try(var secret=secrets.resolveSensitiveValue(frozen.credential()).orElseThrow(()->new AiCapabilityException(CONFIGURATION))){ /* validate only; no external request */ }
        return frozen;
    }
    public AiCapability.Session openFrozen(Connection frozen,AiCapability.Context context,String consumer){
        Objects.requireNonNull(frozen);Objects.requireNonNull(context);
        var ref=frozen.model().ref();
        return new AiCapability.Session(){
            final AtomicBoolean closed=new AtomicBoolean(),busy=new AtomicBoolean();
            public AiCapability.Model model(){return frozen.model();}
            public void close(){closed.set(true);}
            public AiCapability.Result complete(AiCapability.Request request,AiCapability.Cancellation cancellation){
                Objects.requireNonNull(request);Objects.requireNonNull(cancellation);
                if(closed.get())throw new AiCapabilityException(CLOSED);
                if(!busy.compareAndSet(false,true))throw new AiCapabilityException(REJECTED);
                long start=System.nanoTime();
                try{
                    if(cancellation.cancelled()||Thread.currentThread().isInterrupted())throw new AiCapabilityException(CANCELLED);
                    validateInput(request,frozen.model());
                    var body=new LinkedHashMap<String,Object>();body.put("model",ref.modelKey());body.put("stream",false);
                    body.put("messages",request.messages().stream().map(m->Map.of("role",m.role().name().toLowerCase(Locale.ROOT),"content",m.content())).toList());
                    body.put("max_tokens",request.maxOutputTokens());
                    if(request.output()==AiCapability.Output.JSON_OBJECT){
                        // Unsupported declarations use a JSON prompt plus local validation, not speculative retries.
                        if(frozen.model().capabilities().contains("structured_output"))body.put("response_format",Map.of("type","json_object"));
                    }
                    if(frozen.reasoning()!=null&&!"auto".equals(frozen.reasoning()))body.put("reasoning_effort",frozen.reasoning());
                    JsonNode response;
                    String endpoint=AiCatalogService.endpoint(frozen.protocol(),frozen.base(),"/chat/completions");
                    // A run cancellation is persisted, not a thread interrupt. Propagate it into
                    // the in-flight transport as well as the normal between-node checkpoints.
                    java.util.function.BooleanSupplier stop=new java.util.function.BooleanSupplier(){
                        long nextCheck;boolean requested;
                        public boolean getAsBoolean(){
                            if(closed.get()||cancellation.cancelled()||Thread.currentThread().isInterrupted())return true;
                            if(context.runId()!=null&&System.nanoTime()>=nextCheck){
                                requested=cancellationGuard.isCancellationRequested(context.runId());nextCheck=System.nanoTime()+250_000_000L;
                            }
                            return requested;
                        }
                    };
                    // OpenCode Go（套餐）入口按官方要求附带稳定会话头；其他服务不受影响。
                    var sessionHeaders=AiCatalogService.sessionHeaders(frozen.base(),ref.serviceId());
                    if(frozen.credential()==null)response=http.request(endpoint,null,body,frozen.timeout(),sessionHeaders,stop);
                    else try(var secret=secrets.resolveSensitiveValue(frozen.credential()).orElseThrow(()->new AiCapabilityException(CONFIGURATION))){
                        byte[] bytes=secret.copyBytes();try{response=http.request(endpoint,new String(bytes,StandardCharsets.UTF_8),body,frozen.timeout(),sessionHeaders,stop);}finally{Arrays.fill(bytes,(byte)0);}
                    }
                    if(stop.getAsBoolean())throw new AiCapabilityException(CANCELLED);
                    var choice=response.path("choices").path(0);var text=choice.path("message").path("content");
                    String finish=choice.path("finish_reason").asText("");
                    if(!Set.of("stop","length","content_filter","").contains(finish))finish="other";
                    var usage=response.path("usage");
                    var counts=new AiCapability.Usage(nonnegative(usage.path("prompt_tokens")),nonnegative(usage.path("completion_tokens")),nonnegative(usage.path("total_tokens")));
                    var diagnostics=new AiCapabilityException.ResponseInfo(finish,counts,request.maxOutputTokens());
                    // Thinking can exhaust output before any final content exists. Classify length
                    // before blank/JSON validation; never repair or adopt truncated structured data.
                    if(request.output()==AiCapability.Output.JSON_OBJECT&&"length".equals(finish))throw new AiCapabilityException(OUTPUT_LIMIT,diagnostics);
                    if(!text.isTextual()||text.asText().isBlank())throw new AiCapabilityException(EMPTY_RESPONSE,diagnostics);
                    if(request.output()==AiCapability.Output.JSON_OBJECT){
                        try{JsonNode object=mapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(text.asText());if(object==null||!object.isObject())throw new AiCapabilityException(INVALID_RESPONSE,diagnostics);}
                        catch(AiCapabilityException safe){throw safe;}catch(Exception invalid){throw new AiCapabilityException(INVALID_RESPONSE,diagnostics);}
                    }
                    return new AiCapability.Result(text.asText(),counts,finish,(System.nanoTime()-start)/1_000_000);
                }catch(AiServiceException failure){throw mapFailure(failure);}
                catch(AiCapabilityException safe){throw safe;}
                catch(RuntimeException invalid){throw new AiCapabilityException(CONFIGURATION);}
                finally{busy.set(false);}
            }
            @Override public String toString(){return "AiSession{consumer="+consumer+",purpose="+context.purpose()+"}";}
        };
    }
    private static void validateInput(AiCapability.Request request,AiCapability.Model model){
        long bytes=0;for(var message:request.messages()){
            // Bound before byte allocation; UTF-8 bytes are a conservative planning ceiling, not billed tokens.
            if(message.content().length()>1_000_000)throw new AiCapabilityException(INPUT_LIMIT);
            bytes+=message.content().getBytes(StandardCharsets.UTF_8).length+32;
        }
        if(bytes>1_000_000||model.maxOutputTokens()!=null&&request.maxOutputTokens()>model.maxOutputTokens()
                ||model.contextWindow()!=null&&bytes+request.maxOutputTokens()>model.contextWindow())throw new AiCapabilityException(INPUT_LIMIT);
    }
    private static Integer positiveInt(JsonNode node){return node.isIntegralNumber()&&node.canConvertToInt()&&node.intValue()>0?node.intValue():null;}
    private static Long nonnegative(JsonNode node){return node.isIntegralNumber()&&node.canConvertToLong()&&node.longValue()>=0?node.longValue():null;}
    private static AiCapabilityException mapFailure(AiServiceException failure){
        return new AiCapabilityException(switch(failure.code()){
            case "AI_AUTHENTICATION"->AUTHENTICATION;
            case "AI_BILLING"->BILLING;
            case "AI_MODEL_LIST_UNSUPPORTED","AI_INFERENCE_UNSUPPORTED"->UNSUPPORTED;
            case "AI_RATE_LIMITED"->RATE_LIMITED;
            case "AI_UPSTREAM_UNAVAILABLE"->UNAVAILABLE;
            case "AI_REQUEST_REJECTED"->REJECTED;
            case "AI_INVALID_RESPONSE"->INVALID_RESPONSE;
            case "AI_INTERRUPTED"->CANCELLED;
            case "AI_TIMEOUT"->TIMEOUT;
            default->CONNECTION;
        });
    }
}
