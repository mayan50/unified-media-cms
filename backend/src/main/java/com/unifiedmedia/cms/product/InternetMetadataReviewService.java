package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.InternetEvidenceExtractor;
import com.unifiedmedia.cms.plugin.InternetMetadataExtractionService;
import com.unifiedmedia.cms.service.SourceArbitrationCommandService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Evidence selection joins the existing source decision transaction, never a second metadata writer. */
@Service
public class InternetMetadataReviewService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final SourceArbitrationCommandService commands;
    public InternetMetadataReviewService(JdbcTemplate jdbc,ObjectMapper mapper,SourceArbitrationCommandService commands){this.jdbc=jdbc;this.mapper=mapper;this.commands=commands;}
    public record View(UUID decisionId,String fingerprint,String reason,Set<String> conflictingFields,
                       Map<String,Object> existing,List<InternetEvidenceExtractor.Candidate> candidates){
        @Override public String toString(){return "InternetReview{content=***}";}
    }
    @Transactional(readOnly=true)
    public Optional<View> pending(UUID taskId){
        var rows=jdbc.queryForList("""
                SELECT s.id AS decision_id,i.input_fingerprint,i.result,i.review_existing
                FROM pipeline_internet_supplements i
                JOIN pipeline_tasks t ON t.id=i.task_id AND t.input_content_hash=i.input_hash
                JOIN pipeline_source_arbitrations s ON s.task_id=t.id AND s.run_id=t.run_id
                WHERE t.id=? AND t.status='PENDING_ARBITRATION' AND i.state='COMPLETED'
                  AND i.review_pending AND s.source_id=? AND s.status='PENDING' AND NOT s.input_retired
                """,taskId,OrganizerInternetService.REVIEW_SOURCE);
        if(rows.isEmpty())return Optional.empty();
        if(rows.size()!=1)throw new IllegalStateException("当前互联网资料待处理事项不唯一，请刷新后重试");
        var row=rows.get(0);
        try{
            var saved=mapper.readValue(row.get("result").toString(),InternetMetadataExtractionService.Supplement.class);
            var report=saved.result().extraction();
            if(report.status()!=InternetEvidenceExtractor.Status.NEEDS_REVIEW)throw new IllegalStateException();
            // Conflicts are shown as their actual source alternatives, not an invented merged choice.
            var candidates=new ArrayList<>(new LinkedHashSet<>(report.alternatives().isEmpty()?report.candidates():report.alternatives()));
            if(candidates.isEmpty())throw new IllegalStateException();
            Map<String,Object> existing=row.get("review_existing")==null?Map.of():mapper.readValue(row.get("review_existing").toString(),new TypeReference<>(){});
            return Optional.of(new View((UUID)row.get("decision_id"),row.get("input_fingerprint").toString(),report.reason(),report.conflictingFields(),existing,List.copyOf(candidates)));
        }catch(Exception invalid){throw new IllegalStateException("已保存的互联网候选无法读取，未重新发出搜索请求");}
    }
    public record Decision(UUID decisionId,String fingerprint,Integer candidateIndex,boolean skip){}
    @Transactional
    public UUID decide(UUID taskId,Decision command){
        if(command==null||command.decisionId()==null||command.fingerprint()==null||!command.fingerprint().matches("[a-f0-9]{64}")
                ||command.skip()&&command.candidateIndex()!=null||!command.skip()&&command.candidateIndex()==null)
            throw new IllegalArgumentException("请选择候选资料，或跳过本次互联网补充");
        var view=pending(taskId).orElseThrow(()->new IllegalStateException("该待处理事项已变化，请刷新后重新确认"));
        if(!view.decisionId().equals(command.decisionId())||!view.fingerprint().equals(command.fingerprint()))
            throw new IllegalStateException("本次输入或候选资料已变化，请刷新后重新确认");
        var fields=new LinkedHashMap<String,FieldValue>();
        if(!command.skip()){
            int index=command.candidateIndex();
            if(index<0||index>=view.candidates().size())throw new IllegalArgumentException("所选候选资料不存在");
            view.candidates().get(index).fields().forEach((name,finding)->{
                if(!finding.evidence().isEmpty())fields.put(name,FieldValue.of(finding.value(),Confidence.HIGH,finding.evidence().get(0).url()));
            });
        }
        // Lock order and current decision/cancellation checks are owned by the shared command service.
        UUID runId=command.skip()?commands.skipCurrentSource(taskId,OrganizerInternetService.REVIEW_SOURCE,command.decisionId()).runId()
                :commands.confirmInternetChoice(taskId,command.decisionId());
        String patch,confirmed=null;
        try{patch=mapper.writeValueAsString(new EnrichmentResult(OrganizerInternetService.REVIEW_SOURCE,fields,-1000));}
        catch(Exception invalid){throw new IllegalStateException("所选资料无法保存");}
        if(!command.skip())try{
            var saved=mapper.readValue(jdbc.queryForObject("SELECT result::text FROM pipeline_internet_supplements WHERE task_id=?",String.class,taskId),InternetMetadataExtractionService.Supplement.class);
            var old=saved.result();var report=old.extraction();
            var chosen=new InternetEvidenceExtractor.Report(InternetEvidenceExtractor.Status.MATCHED,
                    List.of(view.candidates().get(command.candidateIndex())),0,"USER_SELECTED",Set.of(),List.of(),
                    report.includedSources(),report.omittedSources(),report.rejectedFields(),report.usage());
            // Detail fetching belongs to the resumed worker, not the user's confirmation transaction.
            confirmed=mapper.writeValueAsString(new InternetMetadataExtractionService.Supplement(
                    new InternetMetadataExtractionService.Result(chosen,old.attempts(),old.providerExtractions(),old.totalUsage(),null),
                    new EnrichmentResult(OrganizerInternetService.REVIEW_SOURCE,fields,-1000),true));
        }catch(Exception invalid){throw new IllegalStateException("所选资料无法保存");}
        // If input/selection changed while waiting for locks, roll the decision back as well.
        if(jdbc.update("""
                UPDATE pipeline_internet_supplements i SET review_patch=CAST(? AS jsonb),review_pending=false,result=COALESCE(CAST(? AS jsonb),i.result)
                FROM pipeline_tasks t WHERE i.task_id=? AND i.task_id=t.id AND i.input_fingerprint=?
                  AND i.input_hash=t.input_content_hash AND i.review_pending AND i.state='COMPLETED'
                """,patch,confirmed,taskId,command.fingerprint())!=1)throw new IllegalStateException("候选资料已变化，未采用，请刷新后重试");
        return runId;
    }
}
