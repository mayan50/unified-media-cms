package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityException.Code.*;

/** Plugin gateway, not a public HTTP search proxy or a plugin-to-plugin reference. */
@Service
public class WebSearchCapabilityService {
    public static final String SNAPSHOTS="webSearch.executionSnapshots";
    private final JdbcTemplate jdbc;private final ObjectMapper mapper;private final InternetMetadataSettingsService settings;
    private final WebSearchSettingsService providers;private final InternetSearchService coordinator;private final WebSearchProviderRegistry registry;
    private final TransactionTemplate transaction;
    public WebSearchCapabilityService(JdbcTemplate jdbc,ObjectMapper mapper,@Lazy InternetMetadataSettingsService settings,WebSearchSettingsService providers,@Lazy InternetSearchService coordinator,WebSearchProviderRegistry registry,PlatformTransactionManager transactions){
        this.jdbc=jdbc;this.mapper=mapper;this.settings=settings;this.providers=providers;this.coordinator=coordinator;this.registry=registry;
        transaction=new TransactionTemplate(transactions);transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public record Snapshot(String consumer,InternetMetadataSettingsService.Mode mode,List<InternetMetadataSettingsService.Choice> choices,Map<String,WebSearchSettingsService.Frozen> providers){
        public Snapshot{choices=List.copyOf(choices);providers=Map.copyOf(providers);}
        @Override public String toString(){return "WebSearchSnapshot{configuration=***}";}
    }
    public void checkConfiguration(){freeze("configuration-check");}
    private Snapshot freeze(String consumer){
        var config=settings.configuration();var choices=settings.validate(config.mode(),config.providers());
        if(choices.stream().noneMatch(InternetMetadataSettingsService.Choice::enabled))throw new WebSearchCapabilityException(CONFIGURATION);
        var frozen=new LinkedHashMap<String,WebSearchSettingsService.Frozen>();for(var choice:choices)if(choice.enabled())frozen.put(choice.providerId(),providers.freeze(choice.providerId()));
        return new Snapshot(consumer,config.mode(),choices,frozen);
    }
    /** Fixed stages declare selected consumers explicitly; no graph/port discovery is required. */
    public Map<String,Object> freezeRun(Map<String,Object> configs,List<String> consumers){
        var selected=List.copyOf(consumers);
        selected.forEach(WebSearchCapabilityService::validateConsumer);
        var copy=new LinkedHashMap<String,Object>(configs==null?Map.of():configs);copy.remove(SNAPSHOTS);var snapshots=new LinkedHashMap<String,Snapshot>();
        for(var consumer:selected)snapshots.computeIfAbsent(consumer,this::freeze);
        if(!snapshots.isEmpty())copy.put(SNAPSHOTS,mapper.convertValue(List.copyOf(snapshots.values()),List.class));return Collections.unmodifiableMap(copy);
    }
    public WebSearchCapability forConsumer(String consumer){
        validateConsumer(consumer);
        return new WebSearchCapability(){
            public List<Provider> providers(){try{return registry.ids().stream().sorted().map(id->new Provider(id,id,WebSearchCapabilityService.this.providers.view(id).configured())).toList();}catch(RuntimeException invalid){throw new WebSearchCapabilityException(CONFIGURATION);}}
            public Outcome search(String query,Context context,Cancellation cancellation){return execute(consumer,query,context,cancellation);}
        };
    }
    private static void validateConsumer(String consumer){
        if(consumer==null||!consumer.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))throw new IllegalArgumentException("搜索消费方无效");
    }
    private WebSearchCapability.Outcome execute(String consumer,String query,WebSearchCapability.Context context,WebSearchCapability.Cancellation cancellation){
        Objects.requireNonNull(context);Objects.requireNonNull(cancellation);new WebSearchProvider.Query(query,"validation",10);
        if(cancellation.cancelled()||Thread.currentThread().isInterrupted())throw new WebSearchCapabilityException(CANCELLED);
        var rows=jdbc.query("SELECT t.input_content_hash,r.job_configs_snapshot -> ? AS snapshots,r.status FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id WHERE t.id=? AND r.id=?",(rs,n)->new String[]{rs.getString(1),rs.getString(2),rs.getString(3)},SNAPSHOTS,context.taskId(),context.runId());
        if(rows.size()!=1||rows.get(0)[0]==null||!rows.get(0)[0].matches("[a-f0-9]{64}"))throw new WebSearchCapabilityException(CONFIGURATION);
        if(Set.of("CANCELLING","CANCELLED").contains(rows.get(0)[2]))throw new WebSearchCapabilityException(CANCELLED);
        Snapshot snapshot;try{snapshot=mapper.readValue(rows.get(0)[1],new TypeReference<List<Snapshot>>(){}).stream().filter(s->s.consumer().equals(consumer)).findFirst().orElseThrow();}catch(Exception invalid){throw new WebSearchCapabilityException(CONFIGURATION);}
        String hash=rows.get(0)[0],fingerprint;try{fingerprint=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((query+"\n"+mapper.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(snapshot)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(Exception invalid){throw new WebSearchCapabilityException(CONFIGURATION);}
        if(!"RUNNING".equals(rows.get(0)[2])&&jdbc.queryForObject("SELECT count(*) FROM pipeline_plugin_search_calls WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=? AND request_fingerprint=? AND state='COMPLETED'",Integer.class,context.taskId(),consumer,hash,context.purpose(),fingerprint)!=1)throw new WebSearchCapabilityException(CONFIGURATION);
        var previous=transaction.execute(status->{int inserted=jdbc.update("INSERT INTO pipeline_plugin_search_calls(task_id,consumer,input_hash,execution_key,request_fingerprint,state) VALUES (?,?,?,?,?,'IN_FLIGHT') ON CONFLICT DO NOTHING",context.taskId(),consumer,hash,context.purpose(),fingerprint);
            return inserted==1?null:jdbc.queryForMap("SELECT state,result,request_fingerprint FROM pipeline_plugin_search_calls WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",context.taskId(),consumer,hash,context.purpose());});
        if(previous!=null){if(!fingerprint.equals(previous.get("request_fingerprint"))||!"COMPLETED".equals(previous.get("state")))throw new WebSearchCapabilityException(UNCERTAIN);
            try{return mapper.readValue(previous.get("result").toString(),WebSearchCapability.Outcome.class);}catch(Exception invalid){throw new WebSearchCapabilityException(INVALID_RESPONSE);}}
        try{
            var result=coordinator.search(query,snapshot.mode(),snapshot.choices(),snapshot.providers(),()->stopped(context,cancellation));
            if(stopped(context,cancellation))throw new WebSearchCapabilityException(CANCELLED);
            var outcome=new WebSearchCapability.Outcome(result.results().stream().map(r->new WebSearchCapability.Result(r.title(),r.url(),r.description(),r.snippets(),r.providerIds())).toList(),result.attempts().stream().map(a->new WebSearchCapability.Attempt(a.providerId(),a.status(),a.results())).toList());
            String json=mapper.writeValueAsString(outcome);if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2*1024*1024)throw new WebSearchCapabilityException(INVALID_RESPONSE);
            transaction.executeWithoutResult(status->jdbc.update("UPDATE pipeline_plugin_search_calls SET state='COMPLETED',result=CAST(? AS jsonb) WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",json,context.taskId(),consumer,hash,context.purpose()));return outcome;
        }catch(Exception failure){transaction.executeWithoutResult(status->jdbc.update("UPDATE pipeline_plugin_search_calls SET state='FAILED' WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",context.taskId(),consumer,hash,context.purpose()));
            if(failure instanceof WebSearchCapabilityException safe)throw safe;throw new WebSearchCapabilityException(CONFIGURATION);}
    }
    private boolean stopped(WebSearchCapability.Context context,WebSearchCapability.Cancellation cancellation){
        return cancellation.cancelled()||Thread.currentThread().isInterrupted()||!"RUNNING".equals(jdbc.queryForObject("SELECT status FROM pipeline_runs WHERE id=?",String.class,context.runId()));
    }
}
