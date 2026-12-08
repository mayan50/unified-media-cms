package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Input evidence gates reuse, never guesses work/edition identity from a path. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class TaskInputEvidenceService {
    private final PipelineTaskRepository tasks;
    private final AssetContentVersionRepository versions;
    private final JdbcTemplate jdbc;
    private final TaskImageStagingService taskImages;

    public boolean changed(PipelineTask task,VfsFile file) {
        String previous=previousHash(task);
        String incoming=file==null?null:file.getContentHash();
        if(previous!=null && (incoming==null || !incoming.matches("[0-9a-f]{64}")))
            throw new IllegalStateException("无法核实本次来源内容，请重试读取文件");
        return previous!=null && !previous.equals(incoming);
    }

    /** Called before restoring drafts or executing any node, in the context transaction. */
    public boolean prepare(UUID taskId,VfsFile file) {
        var task=tasks.lockById(taskId).orElse(null);
        if(task==null) return false;
        if(task.getRunId()!=null) {
            var statuses=jdbc.query("SELECT status FROM pipeline_runs WHERE id=?",(row,index)->row.getString(1),task.getRunId());
            if(statuses.size()!=1) throw new IllegalStateException("输入所属运行不存在");
            var status=com.unifiedmedia.cms.entity.PipelineRunStatus.valueOf(statuses.get(0));
            if(status==com.unifiedmedia.cms.entity.PipelineRunStatus.CANCELLING || status==com.unifiedmedia.cms.entity.PipelineRunStatus.CANCELLED)
                throw new com.unifiedmedia.cms.pipeline.run.PipelineCancellationException(task.getRunId(),status,"运行已请求取消");
        }
        boolean changed=changed(task,file);
        if(changed) {
            taskImages.release(taskId);
            var history=new ArrayList<Map<String,Object>>(task.getInputHistory()==null?List.of():task.getInputHistory());
            var previous=new LinkedHashMap<String,Object>();
            previous.put("inputHash",previousHash(task));
            if(task.getAssetId()!=null) previous.put("assetId",task.getAssetId().toString());
            if(task.getContentVersionSnapshot()!=null) previous.put("contentVersion",task.getContentVersionSnapshot());
            if(task.getWorkingMetadata()!=null) previous.put("workingMetadata",task.getWorkingMetadata());
            if(task.getOrganizationOutcome()!=null)previous.put("organizationOutcome",task.getOrganizationOutcome());
            previous.put("retiredBeforeAttemptNo",task.getCurrentAttemptNo()==null?1:task.getCurrentAttemptNo());
            history.add(previous);task.setInputHistory(history);
            for(String table:List.of("pipeline_source_arbitrations","pipeline_metadata_decisions","pipeline_asset_decisions"))
                jdbc.update("UPDATE "+table+" SET input_retired=true WHERE task_id=? AND NOT input_retired",taskId);
            jdbc.update("UPDATE pipeline_internet_supplements SET review_pending=false WHERE task_id=? AND review_pending",taskId);
            task.setAssetId(null);task.setContentVersionId(null);task.setContentVersionSnapshot(null);
            task.setWorkingMetadata(null);task.setSourceArbitrationMode("NONE");task.setAiRequested(false);
            task.setScrapeStatus(null);task.setLastCompletedNode(null);task.setLastCompletedNodeId(null);
            // 换了输入：此前那次等待的确认不再适用于新内容。
            com.unifiedmedia.cms.service.ResumeCredential.invalidate(task);
            if(task.getOrganizationOutcome()!=null)task.setOrganizationOutcome(new java.util.LinkedHashMap<>(java.util.Map.of("version",1,"current","INFORMATION")));
        }
        if(file!=null && file.getContentHash()!=null && file.getContentHash().matches("[0-9a-f]{64}"))
            task.setInputContentHash(file.getContentHash());
        tasks.saveAndFlush(task);
        return changed;
    }

    private String previousHash(PipelineTask task) {
        if(task.getInputContentHash()!=null) return task.getInputContentHash();
        if(task.getContentVersionId()==null) return null;
        return versions.findById(task.getContentVersionId()).map(v->v.getRegistrationIdentity())
                .map(identity->identity.get("rawHash"))
                .filter(String.class::isInstance).map(String.class::cast).orElse(null);
    }

    /** An old browser form cannot make a decision for a later input of the same task. */
    public static void requireCurrentDecision(PipelineTask task,UUID actual,UUID expected) {
        if(expected!=null && !expected.equals(actual)
                || expected==null && task.getInputHistory()!=null && !task.getInputHistory().isEmpty())
            throw new IllegalStateException("本次输入或待处理事项已变化，请刷新后重新确认");
    }
}
