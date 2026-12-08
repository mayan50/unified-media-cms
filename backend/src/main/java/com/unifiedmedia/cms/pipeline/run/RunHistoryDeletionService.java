package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.content.TaskImageStagingService;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.UUID;

/** Deletes one execution's history, never its job, published work or input files. */
@Service
@RequiredArgsConstructor
public class RunHistoryDeletionService {
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final PipelineTaskNodeLogRepository logs;
    private final TaskImageStagingService stagedImages;
    private final PipelineRunService runService;

    @Transactional
    public void delete(UUID runId) {
        // Same parent -> run -> task order as start, retry and arbitration.
        var jobId=runs.findJobIdById(runId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"运行记录不存在"));
        runs.lockJobForUpdate(jobId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"处理配置不存在"));
        var run=runs.lockById(runId).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"运行记录不存在"));
        if(!jobId.equals(run.getJobId())) throw new ResponseStatusException(HttpStatus.CONFLICT,"运行归属已变化，请刷新");
        if(run.getStatus()==null || PipelineRunStatus.isActive(run.getStatus().name()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"本次处理尚未结束，不能删除运行历史");
        var children=tasks.lockByRunIdOrderById(runId);
        if(children.stream().anyMatch(t->"RUNNING".equals(t.getStatus())||"QUEUED".equals(t.getStatus())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"本次处理仍有活动任务，不能删除运行历史");
        var ids=children.stream().map(t->t.getId()).toList();
        ids.forEach(stagedImages::release); // Published/shared images are not staging-owned.
        if(!ids.isEmpty()) logs.deleteByTaskIdIn(ids);
        tasks.deleteByRunId(runId);
        runs.delete(run);
        runs.flush();
        runService.refreshJobProjectionAfterHistoryDeletion(jobId);
    }
}
