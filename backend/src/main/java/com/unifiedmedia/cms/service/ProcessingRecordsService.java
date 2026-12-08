package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.LocalDateTime;
import java.util.*;

/** Read-only product view of existing executions. No duplicate task or lifecycle store. */
@Service @RequiredArgsConstructor
public class ProcessingRecordsService {
    private final NamedParameterJdbcTemplate jdbc;
    public record Record(UUID id,UUID jobId,String name,String status,LocalDateTime createdAt,LocalDateTime finishedAt,
                         String errorMessage,Map<String,Long> counts,String displayStatus,String inputPath,String storageName,String storageProviderType,String triggerType) { }
    private record Row(UUID id,UUID jobId,String name,String status,LocalDateTime createdAt,LocalDateTime finishedAt,String error,String displayStatus,String inputPath,String storageName,String storageProviderType,String triggerType) { }
    private static final String HAS_WARNINGS="EXISTS(SELECT 1 FROM pipeline_tasks t WHERE t.run_id=r.id AND t.status='WARN' AND NOT EXISTS(SELECT 1 FROM pipeline_task_warning_acknowledgements a WHERE a.task_id=t.id AND a.fingerprint=cms_task_warning_fingerprint(t.current_attempt_no,t.organization_outcome,t.error_message)))";

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list(String status,String query,int page,int size) {
        int safePage=Math.max(page,1),safeSize=Math.min(Math.max(size,1),100);
        String q=query==null?"":query.trim();
        if(q.length()>1024) throw new IllegalArgumentException("处理记录搜索内容过长");
        var params=new HashMap<String,Object>();params.put("q",q);
        String where=" where (:q='' or position(lower(:q) in lower(coalesce(j.name,'')||' '||coalesce(r.input_path_snapshot,'')||' '||coalesce(n.name,'')))>0)";
        if(status!=null&&!status.isBlank()) {
            List<String> states;
            if(status.equals("ATTENTION")) states=List.of("FAILED","PENDING_ARBITRATION");
            else if(status.equals("ACTIVE")) states=List.of("QUEUED","RUNNING","CANCELLING");
            else if(status.equals("SUCCESS")) states=List.of("SUCCESS","WARN");
            else {
                try { states=List.of(PipelineRunStatus.valueOf(status).name()); }
                catch(IllegalArgumentException invalid) { throw new IllegalArgumentException("处理记录状态不合法"); }
            }
            where+=" and r.status in (:states)";params.put("states",states);
            // 与列表显示状态一致：警告已全部确认的批次算成功，「警告」只含仍有未确认警告的批次。
            if(status.equals("WARN"))where+=" and "+HAS_WARNINGS;
            else if(status.equals("SUCCESS"))where+=" and (r.status='SUCCESS' or not "+HAS_WARNINGS+")";
        }
        String from=" from pipeline_runs r join pipeline_jobs j on j.id=r.job_id left join storage_nodes n on n.id=r.input_storage_node_id_snapshot";
        Long total=jdbc.queryForObject("select count(*)"+from+where,params,Long.class);
        params.put("offset",((long)safePage-1)*safeSize);params.put("limit",safeSize);
        List<Row> rows=jdbc.query("select r.id,r.job_id,j.name,r.status,r.created_at,r.finished_at,r.error_message,r.input_path_snapshot,n.name AS storage_name,n.provider_type,r.trigger_type,CASE WHEN r.status='WARN' AND NOT "+HAS_WARNINGS+" THEN 'SUCCESS' ELSE r.status END AS display_status"+from+where+
                " order by r.created_at desc,r.id desc limit :limit offset :offset",params,(rs,index)->new Row(
                rs.getObject("id",UUID.class),rs.getObject("job_id",UUID.class),rs.getString("name"),rs.getString("status"),
                rs.getTimestamp("created_at").toLocalDateTime(),rs.getTimestamp("finished_at")==null?null:rs.getTimestamp("finished_at").toLocalDateTime(),rs.getString("error_message"),rs.getString("display_status"),rs.getString("input_path_snapshot"),rs.getString("storage_name"),rs.getString("provider_type"),rs.getString("trigger_type")));
        var counts=new HashMap<UUID,Map<String,Long>>();
        if(!rows.isEmpty()) jdbc.query("select t.run_id," + PipelineTaskRepository.PRESENTATION_STATUS_SQL
                        + " AS status,count(*) amount from pipeline_tasks t where t.run_id in (:ids) group by 1,2",
                Map.of("ids",rows.stream().map(Row::id).toList()),(org.springframework.jdbc.core.RowCallbackHandler)rs->{
                    counts.computeIfAbsent(rs.getObject("run_id",UUID.class),id->new LinkedHashMap<>()).put(rs.getString("status"),rs.getLong("amount"));
                });
        var items=rows.stream().map(row->new Record(row.id(),row.jobId(),row.name(),row.status(),row.createdAt(),row.finishedAt(),
                com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(row.error()),Map.copyOf(counts.getOrDefault(row.id(),Map.of())),row.displayStatus(),row.inputPath(),row.storageName(),row.storageProviderType(),row.triggerType())).toList();
        return Map.of("items",items,"total",total==null?0L:total,"page",safePage,"size",safeSize);
    }
}
