package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.product.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

/** A new execution with today's product defaults; old failed retries retain their original snapshot. */
@Service @RequiredArgsConstructor
public class RecordReprocessingService {
    /**
     * Optional reprocessing choices. Both are extensions of the ordinary organizer contract:
     * output reuses the organizer target-library validation; reuseMetadata reuses the
     * selected-metadata channel. No new engine, state machine, queue or migration package.
     */
    public record Request(ProductJobRequest.StoragePath output, Boolean reuseMetadata,
                          Boolean replacePreviousResult, Map<String,String> identity) {
        public Request(ProductJobRequest.StoragePath output, Boolean reuseMetadata) {
            this(output,reuseMetadata,false,Map.of());
        }
        public boolean reuse() { return Boolean.TRUE.equals(reuseMetadata); }
        public boolean replace() { return Boolean.TRUE.equals(replacePreviousResult); }
    }
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final PipelineJobRepository jobs;
    private final ProductService product;
    private final PipelineJobService execution;
    private final ReprocessMetadataReuseService reuseService;
    private final BookArchiveCorrection correction;

    public record Options(boolean reuseAvailable, String reuseReason, boolean replaceAvailable, String replaceReason) {}

    @Transactional
    public ProductService.Submission start(String kind, UUID id) {
        return start(kind, id, null);
    }

    @Transactional
    public ProductService.Submission start(String kind,UUID id,Request request) {
        if(!Set.of("task","run").contains(kind))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"记录类型无效");
        UUID runId="task".equals(kind)?tasks.findRunJobLocatorById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"任务不存在")).getRunId():id;
        UUID jobId=runs.findJobIdById(runId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"运行不存在"));
        runs.lockJobForUpdate(jobId).orElseThrow();
        var run=runs.lockById(runId).orElseThrow();
        if(PipelineRunStatus.isActive(run.getStatus().name()))throw new ResponseStatusException(HttpStatus.CONFLICT,"当前运行尚未结束");
        if(run.getJobConfigsSnapshot()==null || !"novel-organizer".equals(run.getJobConfigsSnapshot().get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_ID)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"此记录不是普通整理，请使用原处理入口");
        String input=run.getInputPathSnapshot();
        BookArchiveCorrection.Previous previous=null;
        boolean replace=request!=null&&request.replace();
        var identity=com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection.validate(request==null?null:request.identity());
        if(replace && (!"task".equals(kind) || request.reuse() || !identity.containsKey("title") || request.output()==null))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"纠正归档需要选择单个任务、填写正确书名并选定目标库，不能复用旧资料");
        if(!replace && !identity.isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请启用纠正归档后填写书名和作者");
        if("task".equals(kind)) {
            var task=tasks.lockById(id).orElseThrow();
            if(!runId.equals(task.getRunId()))throw new ResponseStatusException(HttpStatus.CONFLICT,"任务归属已变化");
            input=task.getFilePath();
            if(replace) previous=correction.identify(run,task);
        }
        boolean reuse=request!=null&&request.reuse();
        // Refuse before creating any job: reuse only exists for single-file runs with a finished work.
        // The grant names the exact source file; it re-enters through the ordinary selected-inputs
        // channel so ProductService re-validates it against a fresh scan instead of trusting history.
        ReprocessMetadataReuseService.ReuseGrant grant=null;
        if(reuse) grant=reuseService.require(kind,id);
        SelectedMetadata reused=grant==null?null:grant.metadata();
        if(previous!=null) input=previous.path();
        List<String> selectedPaths=previous!=null?List.of(previous.path()):grant==null?null:List.of(grant.sourceFilePath());
        var old=jobs.findById(jobId).orElseThrow();
        String base=old.getName()==null?"重新处理":old.getName();
        String name=base.substring(0,Math.min(base.length(),180))+" · 重新处理 "+UUID.randomUUID().toString().substring(0,8);
        var output=request==null?null:request.output();
        var expectedHash=previous!=null?previous.hash():grant==null?null:grant.expectedContentHash();
        var inputNode=previous!=null?previous.nodeId():run.getInputStorageNodeIdSnapshot();
        var options=replace?Map.<String,Object>of(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,"ASK"):Map.<String,Object>of();
        var job=product.createJob("novel-organizer",new ProductJobRequest(name,
            new ProductJobRequest.StoragePath(inputNode,input),
            options,Map.of(),selectedPaths,identity,null,null,output,replace?"COPY":"NONE",java.util.List.of(),null,reused,expectedHash));
        var fresh=jobs.findById(job.id()).orElseThrow();
        var config=new LinkedHashMap<>(fresh.getJobConfigs());config.put("product.fullReprocess",true);
        if(previous!=null) config.put(BookArchiveCorrection.KEY,previous);
        // With reuse, ProductService just froze a fresh single-file selection; replaying the old run's
        // snapshot would widen the scope back to the original selection. Without reuse, keep the frozen scope.
        if ("run".equals(kind) && grant==null && run.getJobConfigsSnapshot().containsKey(SelectedOrganizerInputs.KEY))
            config.put(SelectedOrganizerInputs.KEY, run.getJobConfigsSnapshot().get(SelectedOrganizerInputs.KEY));
        fresh.setJobConfigs(config);jobs.saveAndFlush(fresh);
        var created=execution.startRun(job.id());
        Object warnings=config.get("productWarnings");
        return new ProductService.Submission(job.id(),created.getId(),created.getStatus().name(),warnings instanceof List<?> list?list.stream().map(Object::toString).toList():List.of());
    }

    @Transactional(readOnly=true)
    public ReprocessMetadataReuseService.Availability describeReuse(String kind,UUID id) {
        if(!Set.of("task","run").contains(kind))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"记录类型无效");
        return reuseService.describe(kind,id);
    }

    @Transactional(readOnly=true)
    public Options options(String kind,UUID id) {
        var reuse=describeReuse(kind,id);
        String reason="";
        if(!"task".equals(kind)) reason="请打开单个文件的处理记录进行纠正";
        else {
            var task=tasks.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"任务不存在"));
            var run=runs.findById(task.getRunId()).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"运行不存在"));
            try {
                if(PipelineRunStatus.isActive(run.getStatus().name())) throw new IllegalStateException("当前运行尚未结束");
                correction.identify(run,task);
            } catch(IllegalStateException unavailable) { reason=unavailable.getMessage(); }
        }
        return new Options(reuse.available(),Objects.toString(reuse.reason(),""),reason.isEmpty(),reason);
    }
}
