package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Durable, bounded one-off input snapshot; never toggles an automatic rule. */
@Service @RequiredArgsConstructor
public class OrganizerManualExecutionService {
    private final JdbcTemplate jdbc;
    private final StorageNodeRepository nodes;
    private final JobSourceScanner scanner;
    private final BuiltInProductCatalog catalog;
    private final OrganizerBatchSubmissionService batches;
    private final PipelineRunExecutor executor;
    private final TransactionTemplate transactions;

    public static final String ACTIVE_RUNS="EXISTS(SELECT 1 FROM organizer_directory_observations mo JOIN pipeline_runs mr ON mr.id=mo.run_id WHERE mo.watch_id=w.id AND mr.status IN ('QUEUED','RUNNING','CANCELLING'))";
    private record Rule(StorageNode node,String path) {}
    private Rule lock(UUID id) {
        var ids=jdbc.queryForList("SELECT storage_node_id FROM organizer_directory_watches WHERE id=?",UUID.class,id);
        if(ids.isEmpty())throw new IllegalArgumentException("自动整理规则不存在");
        var node=nodes.lockResourceConnection(ids.get(0)).orElseThrow(()->new IllegalArgumentException("输入连接不存在"));
        var paths=jdbc.queryForList("SELECT path FROM organizer_directory_watches WHERE id=? FOR UPDATE",String.class,id);
        if(paths.isEmpty())throw new IllegalArgumentException("自动整理规则不存在");
        if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("输入连接正在维护");
        return new Rule(node,paths.get(0));
    }
    private List<VfsFile> scan(Rule rule) {
        return scanner.scanFiles(rule.node(),rule.path()).stream().filter(f->catalog.inputFormats().contains(f.getFormat())).toList();
    }
    private boolean submitted(UUID id,String hash) {
        return !jdbc.queryForList("SELECT path FROM organizer_directory_observations WHERE watch_id=? AND path_hash=? AND state='SUBMITTED'",String.class,id,hash).isEmpty();
    }
    public int request(UUID id) {
        return transactions.execute(status->{
            Rule rule=lock(id);
            boolean busy=Boolean.TRUE.equals(jdbc.queryForObject("SELECT (manual_due_at IS NOT NULL OR "+ACTIVE_RUNS+") FROM organizer_directory_watches w WHERE id=?",Boolean.class,id));
            if(busy)throw new IllegalArgumentException("这条规则正在执行，请等待完成后再试");
            var files=scan(rule);
            jdbc.update("DELETE FROM organizer_manual_inputs WHERE watch_id=?",id);
            int count=0;boolean incomplete=false;
            for(var file:files) {
                String hash=OrganizerDirectoryWatchService.pathHash(rule.node().getId(),file.getRemotePath());
                if(submitted(id,hash))continue;
                if(file.getSize()==null||file.getSize()<=0||file.getLastModifiedTime()==null||file.getLastModifiedTime()<=0){incomplete=true;continue;}
                jdbc.update("INSERT INTO organizer_manual_inputs(watch_id,path_hash,path,size_bytes,modified_millis,observed_at) VALUES(?,?,?,?,?,clock_timestamp())",id,hash,file.getRemotePath(),file.getSize(),file.getLastModifiedTime());count++;
            }
            jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CASE WHEN ? > 0 THEN clock_timestamp()+INTERVAL '10 seconds' ELSE NULL END,manual_error=? WHERE id=?",
                count,incomplete?"部分文件为空或缺少稳定性信息，本次未提交":null,id);
            return count;
        });
    }
    // Called even for paused rules; one persisted input snapshot is one batch.
    public void tick() {
        for(UUID id:jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE manual_due_at<=CURRENT_TIMESTAMP",UUID.class)) {
            try{process(id);}catch(RuntimeException failure){
                jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=NULL,manual_error=? WHERE id=?","本次整理未完成，请检查目录连接及整理配置后重试",id);
            }
        }
    }
    public void process(UUID id) {
        var submissions=new ArrayList<ProductService.Submission>();
        try {
            transactions.executeWithoutResult(status->{
                Rule rule=lock(id);
                var due=jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE id=? AND manual_due_at<=CURRENT_TIMESTAMP",UUID.class,id);
                if(due.isEmpty())return;
                var current=new HashMap<String,VfsFile>();
                for(var file:scan(rule))current.put(file.getRemotePath(),file);
                var snapshots=jdbc.queryForList("SELECT * FROM organizer_manual_inputs WHERE watch_id=? ORDER BY path_hash",id);
                var eligible=new ArrayList<VfsFile>();
                for(var snapshot:snapshots) {
                    String path=(String)snapshot.get("path"),hash=(String)snapshot.get("path_hash");
                    if(submitted(id,hash)){jdbc.update("DELETE FROM organizer_manual_inputs WHERE watch_id=? AND path_hash=?",id,hash);continue;}
                    // At least ten seconds since this exact observation, including after restart.
                    var elapsed=jdbc.queryForObject("SELECT observed_at<=CURRENT_TIMESTAMP-INTERVAL '10 seconds' FROM organizer_manual_inputs WHERE watch_id=? AND path_hash=?",Boolean.class,id,hash);
                    if(!Boolean.TRUE.equals(elapsed))continue;
                    var file=current.get(path);
                    if(file==null||!Objects.equals(file.getSize(),((Number)snapshot.get("size_bytes")).longValue())||!Objects.equals(file.getLastModifiedTime(),((Number)snapshot.get("modified_millis")).longValue())) {
                        jdbc.update("UPDATE organizer_directory_watches SET manual_error=? WHERE id=?","部分文件在核对期间发生变化或已消失，本次未处理；稳定后可再次执行",id);
                        jdbc.update("DELETE FROM organizer_manual_inputs WHERE watch_id=? AND path_hash=?",id,hash);continue;
                    }
                    eligible.add(file);
                }
                if(!eligible.isEmpty()) {
                    var result=batches.submit(id,rule.node(),rule.path(),eligible,RunTriggerType.MANUAL);
                    for(var file:eligible) {
                    String hash=OrganizerDirectoryWatchService.pathHash(rule.node().getId(),file.getRemotePath());
                    jdbc.update("DELETE FROM organizer_manual_inputs WHERE watch_id=? AND path_hash=?",id,hash);
                    }
                    submissions.add(result);
                }
                jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CASE WHEN EXISTS(SELECT 1 FROM organizer_manual_inputs WHERE watch_id=?) THEN CURRENT_TIMESTAMP+INTERVAL '1 second' ELSE NULL END WHERE id=?",id,id);
            });
        } catch(RuntimeException failure) {submissions.clear();throw failure;}
        for(var result:submissions)executor.dispatch("manual-organizer",result.runId(),null,()->executor.executeRun(result.runId()));
    }
}
