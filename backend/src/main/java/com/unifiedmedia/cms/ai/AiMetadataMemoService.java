package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** Validated metadata only. An uncertain paid operation is never silently repeated. */
@Service
public class AiMetadataMemoService {
    private final JdbcTemplate jdbc;private final ObjectMapper mapper;private final TransactionTemplate transaction;
    public AiMetadataMemoService(JdbcTemplate jdbc,ObjectMapper mapper,PlatformTransactionManager manager){this.jdbc=jdbc;this.mapper=mapper;transaction=new TransactionTemplate(manager);transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);}
    public AiMetadataMemo forConsumer(String consumer){
        if(consumer==null||!consumer.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))throw new IllegalArgumentException("AI消费方无效");
        return (context,documentHash,fingerprint,computation)->{
            if(context==null||context.runId()==null||context.taskId()==null||documentHash==null||!documentHash.matches("[a-f0-9]{64}")||fingerprint==null||!fingerprint.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("AI分析缺少有效输入身份");
            var inputs=jdbc.query("SELECT input_content_hash FROM pipeline_tasks WHERE id=? AND run_id=?",(rs,n)->rs.getString(1),context.taskId(),context.runId());
            if(inputs.size()!=1||inputs.get(0)==null||!inputs.get(0).matches("[a-f0-9]{64}"))throw new IllegalStateException("AI分析任务归属或输入指纹无效");
            String rawHash=inputs.get(0);
            String execution=context.purpose();
            if(execution==null||!execution.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"))throw new IllegalArgumentException("AI执行标识无效");
            var previous=transaction.execute(status->{
                int inserted=jdbc.update("INSERT INTO pipeline_ai_metadata(task_id,consumer,input_hash,request_fingerprint,execution_key,state) VALUES (?,?,?,?,?,'IN_FLIGHT') ON CONFLICT DO NOTHING",context.taskId(),consumer,rawHash,fingerprint,execution);
                return inserted==1?null:jdbc.queryForMap("SELECT state,result,request_fingerprint FROM pipeline_ai_metadata WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",context.taskId(),consumer,rawHash,execution);
            });
            if(previous!=null){
                if(!fingerprint.equals(previous.get("request_fingerprint")))throw new IllegalStateException("AI分析输入条件已变化，本次未再次调用模型，请重新发起整理");
                if(!"COMPLETED".equals(previous.get("state")))throw new IllegalStateException("此前AI分析未完成，为避免重复消耗，本次未再次调用模型；可重新发起整理");
                try{return mapper.readValue(previous.get("result").toString(),EnrichmentResult.class);}catch(Exception invalid){throw new IllegalStateException("已保存的AI分析结果无法读取，本次未再次调用模型");}
            }
            try{
                var computed=Objects.requireNonNull(computation.get());var fields=new LinkedHashMap<String,FieldValue>();
                for(var entry:computed.fields().entrySet()){
                    if(!Set.of("title","author","aliases","tagline","summary","categories","tags","characters").contains(entry.getKey()))throw new IllegalArgumentException("AI分析输出包含不支持的字段");
                    fields.put(entry.getKey(),new FieldValue(entry.getValue().value(),Confidence.MEDIUM,null,false));
                }
                var result=new EnrichmentResult(consumer,fields,-1000);com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata.of(fields);
                String json=mapper.writeValueAsString(result);if(json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536)throw new IllegalArgumentException("AI分析结果过大");
                transaction.executeWithoutResult(status->jdbc.update("UPDATE pipeline_ai_metadata SET state='COMPLETED',result=CAST(? AS jsonb) WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",json,context.taskId(),consumer,rawHash,execution));return result;
            }catch(Exception failure){
                transaction.executeWithoutResult(status->jdbc.update("UPDATE pipeline_ai_metadata SET state='FAILED' WHERE task_id=? AND consumer=? AND input_hash=? AND execution_key=?",context.taskId(),consumer,rawHash,execution));
                if(failure instanceof RuntimeException runtime)throw runtime;throw new IllegalStateException("AI分析结果无法保存");
            }
        };
    }
}
