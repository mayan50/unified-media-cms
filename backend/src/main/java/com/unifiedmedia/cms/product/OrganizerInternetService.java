package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.service.SettingsService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Organizer host boundary. Frozen references stay inside the host; no network during configuration. */
@Service
public class OrganizerInternetService {
    public static final String SNAPSHOT="product.internetSupplementSnapshot";
    public static final String PLAN="product.internetPlan";
    public static final String REVIEW_SOURCE="internet-metadata";
    private final SettingsService settings;
    private final InternetMetadataExtractionService extraction;
    private final AiCapabilityService ai;
    private final WebSearchSettingsService search;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;
    public OrganizerInternetService(SettingsService settings,InternetMetadataExtractionService extraction,AiCapabilityService ai,
            WebSearchSettingsService search,JdbcTemplate jdbc,ObjectMapper mapper,PlatformTransactionManager transactions){
        this.settings=settings;this.extraction=extraction;this.ai=ai;this.search=search;this.jdbc=jdbc;this.mapper=mapper;
        transaction=new TransactionTemplate(transactions);transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public MetadataSupplementPolicy policy(){
        return settings.getSetting("organizer_internet_supplement").map(row->{
            try{return mapper.readValue(row.getSettingValue(),MetadataSupplementPolicy.class);}
            catch(Exception invalid){throw new IllegalStateException("互联网资料补充设置无法读取，请检查整理设置");}
        }).orElseGet(MetadataSupplementPolicy::defaults);
    }
    public MetadataSupplementPolicy validate(Object value){
        try{
            if(!(value instanceof Map<?,?> raw)||!raw.keySet().equals(Set.of("enabled","requiredFields"))
                    ||!(raw.get("enabled") instanceof Boolean)||!(raw.get("requiredFields") instanceof List<?> fields)
                    ||fields.stream().anyMatch(f->!(f instanceof String)))throw new IllegalArgumentException();
            return mapper.convertValue(value,MetadataSupplementPolicy.class);
        }catch(RuntimeException invalid){throw new IllegalArgumentException("请选择有效的资料完整性检查字段");}
    }
    public void save(Object value){var policy=validate(value);if(policy.enabled())freeze();settings.saveSetting("organizer_internet_supplement",policy);}
    public record Snapshot(InternetMetadataExtractionService.Plan plan,AiCapabilityService.Connection model,Map<String,WebSearchSettingsService.Frozen> providers){
        public Snapshot {providers=Map.copyOf(providers);}
        @Override public String toString(){return "OrganizerInternetSnapshot{credentials=***}";}
    }
    public Snapshot freeze(){
        return freeze(null);
    }
    public Snapshot freeze(InternetMetadataExtractionService.Plan override){
        try{
            var plan=override==null?extraction.savedPlan():extraction.validatePlan(override);
            if(plan.model()==null||plan.providers().stream().noneMatch(InternetMetadataSettingsService.Choice::enabled))throw new IllegalArgumentException();
            var providers=new LinkedHashMap<String,WebSearchSettingsService.Frozen>();
            for(var choice:plan.providers())if(choice.enabled())providers.put(choice.providerId(),search.freeze(choice.providerId()));
            var model=ai.freeze(new AiCapability.ModelRef(plan.model().serviceId(),plan.model().modelKey()));
            return new Snapshot(plan,model,providers);
        }catch(RuntimeException invalid){throw new IllegalArgumentException("互联网资料补充尚未配置完成，请先配置可用的模型和搜索服务，或关闭本次补充");}
    }
    public Map<String,Object> freezeRun(Map<String,Object> configs){
        if(configs==null)return null;
        var copy=new LinkedHashMap<>(configs);
        Object raw=copy.get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS);
        if(raw instanceof Map<?,?> options&&Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_INTERNET)))
            copy.put(SNAPSHOT,mapper.convertValue(freeze(copy.get(PLAN)==null?null:mapper.convertValue(copy.get(PLAN),InternetMetadataExtractionService.Plan.class)),Map.class));
        else copy.remove(SNAPSHOT);
        return copy;
    }
    /** COMPLETED results survive resolver arbitration/resume. Uncertain in-flight calls never silently repeat. */
    public InternetMetadataExtractionService.Supplement supplement(UUID runId,UUID taskId,InternetEvidenceExtractor.Identity identity,
            MetadataSupplementPolicy policy,Map<String,?> values,Set<String> locks){
        var inputs=jdbc.query("SELECT input_content_hash FROM pipeline_tasks WHERE id=? AND run_id=?",(rs,n)->Objects.toString(rs.getString(1),""),taskId,runId);
        if(inputs.size()!=1)throw new IllegalStateException("互联网补充任务归属无效");
        if(!inputs.get(0).matches("[a-fA-F0-9]{64}"))throw new IllegalStateException("未取得本次文件的内容指纹，尚未请求互联网补充");
        Snapshot frozen;
        try{
            String raw=jdbc.queryForObject("SELECT (job_configs_snapshot -> ?)::text FROM pipeline_runs WHERE id=?",String.class,SNAPSHOT,runId);
            frozen=Objects.requireNonNull(mapper.readValue(raw,Snapshot.class));
        }catch(Exception invalid){throw new IllegalStateException("本次整理缺少有效的互联网配置快照，请重新发起整理");}
        String fingerprint=digest(inputs.get(0)+"\n"+json(identity));
        var previous=transaction.execute(status->{
            int inserted=jdbc.update("INSERT INTO pipeline_internet_supplements(task_id,input_fingerprint,state,input_hash) VALUES (?,?,'IN_FLIGHT',?) ON CONFLICT DO NOTHING",taskId,fingerprint,inputs.get(0));
            if(inserted==1)return null;
            return jdbc.queryForMap("SELECT state,result,failure_code,review_patch,input_fingerprint FROM pipeline_internet_supplements WHERE task_id=? AND (input_fingerprint=? OR input_hash=?)",taskId,fingerprint,inputs.get(0));
        });
        if(previous!=null){
            if(!fingerprint.equals(previous.get("input_fingerprint")))throw new IllegalStateException("任务的检索书名或作者已变化，为避免重复消耗额度，本次未重新搜索；请重新发起整理");
            if(!"COMPLETED".equals(previous.get("state")))throw new BookInternetFailure("此前互联网补充未完成，为避免重复消耗额度，本次未再次请求",savedFailureCode(previous.get("failure_code")));
            InternetMetadataExtractionService.Supplement saved;
            try{
                saved=mapper.readValue(previous.get("result").toString(),InternetMetadataExtractionService.Supplement.class);
                if(previous.get("review_patch")!=null)saved=new InternetMetadataExtractionService.Supplement(saved.result(),mapper.readValue(previous.get("review_patch").toString(),com.unifiedmedia.cms.pipeline.core.EnrichmentResult.class),true);
            }
            catch(Exception invalid){throw new IllegalStateException("已保存的互联网补充结果无法读取，本次未再次请求");}
            if(saved.manuallyReviewed()&&saved.result().extraction().status()==InternetEvidenceExtractor.Status.MATCHED
                    &&saved.result().details()==null)return completeReviewedDetails(runId,taskId,fingerprint);
            return saved;
        }
        InternetMetadataExtractionService.Supplement result;
        try{
            AiCapability gateway=new AiCapability(){
                public List<Model> models(){return List.of(frozen.model().model());}
                public Session open(ModelRef ref,Context context){if(!ref.equals(frozen.model().model().ref()))throw new IllegalStateException("模型快照不一致");return ai.openFrozen(frozen.model(),context,"system.internet-metadata");}
            };
            result=extraction.supplement(identity,policy,values,locks,frozen.plan(),new AiCapability.Context(runId,taskId,"metadata.supplement"),
                    ()->Thread.currentThread().isInterrupted(),gateway,frozen.providers()).orElseThrow();
        }catch(RuntimeException failure){
            var failureCode=failure instanceof com.unifiedmedia.cms.pipeline.spi.AiCapabilityException typed?typed.code():null;
            transaction.executeWithoutResult(status->jdbc.update("UPDATE pipeline_internet_supplements SET state='FAILED',failure_code=? WHERE task_id=? AND input_fingerprint=?",failureCode==null?null:failureCode.name(),taskId,fingerprint));
            var cancelled=com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.unwrap(failure);
            if(cancelled!=null)throw cancelled;
            if(failure instanceof java.util.concurrent.CancellationException)throw failure;
            throw new BookInternetFailure("互联网补充调用失败，已有资料保留；本次不会重复请求",failureCode);
        }
        // A failed durable write must stop processing, never become an optional provider failure.
        transaction.executeWithoutResult(status->{
            if(jdbc.update("UPDATE pipeline_internet_supplements SET state='COMPLETED',result=CAST(? AS jsonb) WHERE task_id=? AND input_fingerprint=? AND state='IN_FLIGHT'",json(result),taskId,fingerprint)!=1)
                throw new IllegalStateException("互联网补充结果归属已变化");
        });
        return result;
    }
    private record DetailClaim(InternetMetadataExtractionService.Supplement result,boolean claimed){}
    /** A durable one-shot claim keeps a resumed choice from repeating downloads after interruption. */
    private InternetMetadataExtractionService.Supplement completeReviewedDetails(UUID runId,UUID taskId,String fingerprint){
        var claim=transaction.execute(status->{
            var row=jdbc.queryForMap("SELECT result FROM pipeline_internet_supplements WHERE task_id=? AND input_fingerprint=? AND state='COMPLETED' AND NOT review_pending AND review_patch IS NOT NULL FOR UPDATE",taskId,fingerprint);
            InternetMetadataExtractionService.Supplement saved;
            try{saved=mapper.readValue(row.get("result").toString(),InternetMetadataExtractionService.Supplement.class);}
            catch(Exception invalid){throw new IllegalStateException("已保存的所选资料无法读取");}
            if(saved.result().details()!=null)return new DetailClaim(saved,false);
            var old=saved.result();
            var pending=new InternetMetadataExtractionService.Supplement(new InternetMetadataExtractionService.Result(
                    old.extraction(),old.attempts(),old.providerExtractions(),old.totalUsage(),
                    new InternetBookDetails.Receipt(0,0,List.of(),List.of(),true)),saved.patch(),true);
            jdbc.update("UPDATE pipeline_internet_supplements SET result=CAST(? AS jsonb) WHERE task_id=? AND input_fingerprint=?",json(pending),taskId,fingerprint);
            return new DetailClaim(saved,true);
        });
        if(!claim.claimed())return claim.result();
        var report=claim.result().result().extraction();
        var fields=report.candidates().get(report.selectedIndex()).fields();
        String title=String.valueOf(fields.get("title").value());
        String author=fields.containsKey("author")?String.valueOf(fields.get("author").value()):null;
        var details=extraction.completeDetails(new InternetEvidenceExtractor.Identity(title,author),claim.result().result(),
                new AiCapability.Context(runId,taskId,"metadata.details"),()->Thread.currentThread().isInterrupted());
        var completed=new InternetMetadataExtractionService.Supplement(details,details.extraction().patch(),true);
        transaction.executeWithoutResult(status->{
            if(jdbc.update("UPDATE pipeline_internet_supplements SET result=CAST(? AS jsonb),review_patch=CAST(? AS jsonb) WHERE task_id=? AND input_fingerprint=? AND state='COMPLETED' AND NOT review_pending",json(completed),json(completed.patch()),taskId,fingerprint)!=1)
                throw new IllegalStateException("所选资料的详情归属已变化");
        });
        return completed;
    }
    /** Store only the bounded metadata shown next to candidates, before the existing suspension flow. */
    public void requestReview(UUID runId,UUID taskId,InternetEvidenceExtractor.Identity identity,Map<String,?> current){
        transaction.executeWithoutResult(status->{
            var hashes=jdbc.query("SELECT input_content_hash FROM pipeline_tasks WHERE id=? AND run_id=?",(rs,n)->rs.getString(1),taskId,runId);
            if(hashes.size()!=1||hashes.get(0)==null)throw new IllegalStateException("互联网资料的输入归属已变化");
            String fingerprint=digest(hashes.get(0)+"\n"+json(identity));
            var display=new LinkedHashMap<String,Object>();
            for(String field:List.of("title","author","summary","tags","categories","publisher","language"))if(current.get(field)!=null)display.put(field,current.get(field));
            jdbc.update("UPDATE pipeline_internet_supplements SET review_pending=false WHERE task_id=? AND review_pending AND input_fingerprint<>?",taskId,fingerprint);
            if(jdbc.update("UPDATE pipeline_internet_supplements SET review_pending=true,review_existing=CAST(? AS jsonb) WHERE task_id=? AND input_fingerprint=? AND state='COMPLETED' AND input_hash=? AND review_patch IS NULL",json(display),taskId,fingerprint,hashes.get(0))!=1)
                throw new IllegalStateException("互联网候选资料已变化，请刷新后重试");
        });
    }
    private com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code savedFailureCode(Object value){
        if(value==null)return null;
        try{return com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.valueOf(value.toString());}
        catch(Exception invalid){return null;}
    }
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException("互联网补充记录无法保存");}}
    private static String digest(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception impossible){throw new IllegalStateException();}}
}
