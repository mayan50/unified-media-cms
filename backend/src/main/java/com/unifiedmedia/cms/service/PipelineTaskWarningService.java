package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskWarningAcknowledgement;
import jakarta.persistence.criteria.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

@Service @RequiredArgsConstructor
public class PipelineTaskWarningService {
    private final JdbcTemplate jdbc;
    public record Item(UUID taskId, String fingerprint) {}
    public record Snapshot(String token, long count) {}
    public record Result(long acknowledged) {}
    private record Row(UUID id,String status,String fingerprint,LocalDateTime acknowledgedAt) {}
    private static final String FINGERPRINT="cms_task_warning_fingerprint(t.current_attempt_no,t.organization_outcome,t.error_message)";
    private static final String ROWS="SELECT t.id,t.status,"+FINGERPRINT+" AS fingerprint,a.acknowledged_at FROM pipeline_tasks t LEFT JOIN pipeline_task_warning_acknowledgements a ON a.task_id=t.id AND a.fingerprint="+FINGERPRINT;
    private Row row(java.sql.ResultSet rs,int n)throws java.sql.SQLException {
        var at=rs.getTimestamp("acknowledged_at");
        return new Row(rs.getObject("id",UUID.class),rs.getString("status"),rs.getString("fingerprint"),at==null?null:at.toLocalDateTime());
    }
    public void populate(List<PipelineTask> tasks){
        var ids=tasks.stream().filter(task->"WARN".equals(task.getStatus())).map(PipelineTask::getId).toList();
        if(ids.isEmpty())return;
        var placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var rows=jdbc.query(ROWS+" WHERE t.id IN ("+placeholders+")",this::row,ids.toArray());
        var states=new HashMap<UUID,PipelineTask.Warning>();
        rows.forEach(row->states.put(row.id(),new PipelineTask.Warning(row.fingerprint(),row.acknowledgedAt())));
        tasks.forEach(task->task.setWarning(states.get(task.getId())));
    }
    /** Success is the outcome category; WARN is the outstanding-alert filter, not a second outcome. */
    public static Predicate statusFilter(Root<PipelineTask> root,CriteriaQuery<?> query,CriteriaBuilder cb,String status){
        if (Set.of("QUEUED_RESUME", "PENDING_ARBITRATION", "FAILED").contains(status)) {
            var queued = cb.function("cms_task_resume_queued", Boolean.class,
                    root.get("status"), root.get("resumeRequest"), root.get("organizationOutcome"));
            return "QUEUED_RESUME".equals(status) ? cb.isTrue(queued)
                    : cb.and(cb.equal(root.get("status"), status), cb.isFalse(queued));
        }
        // 「警告」只含尚未确认的警告；已确认的警告与成功同列，计数口径见 countStatusesByRunId。
        if(!"SUCCESS".equals(status)&&!"WARN".equals(status))return cb.equal(root.get("status"),status);
        var acknowledged=query.subquery(UUID.class);
        var a=acknowledged.from(PipelineTaskWarningAcknowledgement.class);
        acknowledged.select(a.get("id")).where(cb.equal(a.get("taskId"),root.get("id")),cb.equal(a.get("fingerprint"),cb.function("cms_task_warning_fingerprint",String.class,root.get("currentAttemptNo"),root.get("organizationOutcome"),root.get("errorMessage"))));
        if("SUCCESS".equals(status))return cb.or(cb.equal(root.get("status"),"SUCCESS"),cb.and(cb.equal(root.get("status"),"WARN"),cb.exists(acknowledged)));
        return cb.and(cb.equal(root.get("status"),"WARN"),cb.not(cb.exists(acknowledged)));
    }
    private void lockRun(UUID runId){
        if(jdbc.queryForList("SELECT id FROM pipeline_runs WHERE id=? FOR UPDATE",UUID.class,runId).isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"处理批次不存在");
    }
    private List<Row> outstanding(UUID runId,boolean lock){
        return jdbc.query(ROWS+" WHERE t.run_id=? AND t.status='WARN' AND a.id IS NULL ORDER BY t.id"+(lock?" FOR UPDATE OF t":""),this::row,runId);
    }
    private Snapshot snapshot(List<Row> rows){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            rows.forEach(row->digest.update((row.id()+":"+row.fingerprint()+"\n").getBytes(StandardCharsets.UTF_8)));
            return new Snapshot(HexFormat.of().formatHex(digest.digest()),rows.size());
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    @Transactional(readOnly=true)
    public Snapshot snapshot(UUID runId){
        if(jdbc.queryForObject("SELECT count(*) FROM pipeline_runs WHERE id=?",Long.class,runId)==0)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"处理批次不存在");
        return snapshot(outstanding(runId,false));
    }
    private int acknowledge(Row row){
        return jdbc.update("INSERT INTO pipeline_task_warning_acknowledgements(id,task_id,fingerprint,task_attempt_no,outcome,error_message) SELECT ?,id,?,current_attempt_no,organization_outcome,error_message FROM pipeline_tasks WHERE id=? ON CONFLICT(task_id,fingerprint) DO NOTHING",UUID.randomUUID(),row.fingerprint(),row.id());
    }
    @Transactional
    public Result acknowledgeRun(UUID runId,String token){
        if(token==null||!token.matches("[a-f0-9]{64}"))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"警告快照无效");
        lockRun(runId);
        var rows=outstanding(runId,true);
        if(!snapshot(rows).token().equals(token))throw new ResponseStatusException(HttpStatus.CONFLICT,"警告列表已变化，请刷新后重试");
        return new Result(rows.stream().mapToLong(this::acknowledge).sum());
    }
    @Transactional
    public Result acknowledgeTasks(List<Item> items){
        if(items==null||items.isEmpty()||items.size()>500||items.stream().anyMatch(item->item==null||item.taskId()==null||item.fingerprint()==null||!item.fingerprint().matches("[a-f0-9]{32}"))||items.stream().map(Item::taskId).distinct().count()!=items.size())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择有效的警告记录（最多500条）");
        // Same run-before-task lock order as execution; sorted locks avoid cross-batch deadlocks.
        var ids=items.stream().map(Item::taskId).sorted().toList();
        var placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var runs=jdbc.queryForList("SELECT DISTINCT run_id FROM pipeline_tasks WHERE id IN ("+placeholders+") ORDER BY run_id",UUID.class,ids.toArray());
        runs.forEach(this::lockRun);
        var rows=jdbc.query(ROWS+" WHERE t.id IN ("+placeholders+") ORDER BY t.id FOR UPDATE OF t",this::row,ids.toArray());
        var expected=new HashMap<UUID,String>();items.forEach(item->expected.put(item.taskId(),item.fingerprint()));
        if(rows.size()!=items.size()||rows.stream().anyMatch(row->!"WARN".equals(row.status())||!row.fingerprint().equals(expected.get(row.id()))))throw new ResponseStatusException(HttpStatus.CONFLICT,"所选警告已变化，请刷新后重试");
        return new Result(rows.stream().mapToLong(this::acknowledge).sum());
    }
}
