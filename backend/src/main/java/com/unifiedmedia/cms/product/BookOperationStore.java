package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor;
import com.unifiedmedia.cms.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
@Transactional
@lombok.RequiredArgsConstructor
public class BookOperationStore {
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final BookTaskEvents events;
    public record Work(BookTaskExecutionStore.Lease lease,BookOperationPlan plan) {}

    public Optional<Work> begin(UUID runId,UUID worker,UUID taskId) {
        var run=lock(runId,worker);
        var plan=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(run.getBookOperation(),BookOperationPlan.class);
        Objects.requireNonNull(plan,"缺少固定操作计划");
        var all=tasks.findByRunIdOrderByCreatedAtAsc(runId);
        if(all.size()>1)throw new IllegalStateException("独立图书操作只允许一个目标");
        var task=all.isEmpty()?PipelineTask.builder().jobId(run.getJobId()).runId(runId)
                .filePath(run.getInputPathSnapshot()).assetId(plan.assetId()).contentVersionId(plan.versionId()).status("PENDING").build()
                :tasks.lockById(all.get(0).getId()).orElseThrow();
        if(taskId!=null&&!taskId.equals(task.getId()))throw new IllegalStateException("操作目标已变化");
        if(!plan.assetId().equals(task.getAssetId())||!Objects.equals(plan.versionId(),task.getContentVersionId()))
            throw new IllegalStateException("操作与图书版本不一致");
        if(Set.of("SUCCESS","WARN","CANCELLED","SKIPPED","PENDING_ARBITRATION").contains(task.getStatus()))return Optional.empty();
        if(!Set.of("PENDING","FAILED").contains(task.getStatus()))
            throw new IllegalStateException("操作任务已在处理，不能重复启动");
        if(task.getOrganizationOutcome()!=null)
            task.setCurrentAttemptNo(Math.addExact(task.getCurrentAttemptNo()==null?0:task.getCurrentAttemptNo(),1));
        task.setStatus("RUNNING");task.setErrorMessage(null);
        task.setOrganizationOutcome(new LinkedHashMap<>(Map.of("version",1,"operation",plan.conversion()!=null?"CONVERSION":"COVER_REFRESH")));
        tasks.saveAndFlush(task);
        events.changed(task);
        return Optional.of(new Work(new BookTaskExecutionStore.Lease(runId,task.getId(),worker),plan));
    }
    public void guard(BookTaskExecutionStore.Lease lease) {
        lock(lease.runId(),lease.worker());
        var task=tasks.findById(lease.taskId()).orElseThrow();
        if(!lease.runId().equals(task.getRunId())||!"RUNNING".equals(task.getStatus()))
            throw new IllegalStateException("操作执行权已变化");
    }
    public void finish(BookTaskExecutionStore.Lease lease,VfsSaveExecutor.ExecuteResult receipt,String error) {
        var run=runs.lockById(lease.runId()).orElseThrow();
        if(!lease.worker().equals(run.getExecutionOwner()))throw new IllegalStateException("运行执行权已变化");
        var task=tasks.lockById(lease.taskId()).orElseThrow();
        if(!lease.runId().equals(task.getRunId()))throw new IllegalStateException("任务归属已变化");
        boolean cancelled=Set.of(PipelineRunStatus.CANCELLING,PipelineRunStatus.CANCELLED).contains(run.getStatus());
        if(!cancelled&&run.getStatus()!=PipelineRunStatus.RUNNING)throw new IllegalStateException("运行已结束");
        boolean success=error==null&&receipt!=null&&!receipt.hasFailures()&&!receipt.savedFiles().isEmpty();
        String status=cancelled?"CANCELLED":success?"SUCCESS":"FAILED";
        task.setStatus(status);
        String safe=com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(error);
        task.setErrorMessage(cancelled||safe==null?null:safe.substring(0,Math.min(255,safe.length())));
        var outcome=new LinkedHashMap<>(task.getOrganizationOutcome());outcome.put("status",status);
        if(receipt!=null)outcome.put("publication",BookPublicationReceipt.of(receipt));
        task.setOrganizationOutcome(outcome);
        events.changed(task);
    }
    private PipelineRun lock(UUID id,UUID worker) {
        var run=runs.lockById(id).orElseThrow();
        if(!worker.equals(run.getExecutionOwner())||run.getStatus()!=PipelineRunStatus.RUNNING)
            throw new IllegalStateException("当前工作器不能执行本次操作");
        return run;
    }
}
