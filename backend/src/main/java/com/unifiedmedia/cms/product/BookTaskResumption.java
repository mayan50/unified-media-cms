package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Async;
import java.util.*;

/** Decision commands commit first; the dispatcher then invokes the same fixed file lifecycle. */
@Service
public class BookTaskResumption {
    private final PipelineJobService jobs;
    private final PipelineTaskRepository tasks;
    public BookTaskResumption(PipelineJobService jobs,PipelineTaskRepository tasks) {
        this.jobs=jobs;this.tasks=tasks;
    }
    public record Outcome(boolean success,String taskStatus,String message) {}
    // Decision controllers invoke this through the Spring proxy after committing the choice.
    @Async("pipelineTaskExecutor")
    public void resumeTask(UUID taskId,UUID runId) { jobs.executeBookTask(taskId,runId); }
    public Outcome resumeTaskSync(UUID taskId,UUID runId) {
        // Explicit synchronous API, independent of @Async self-invocation semantics.
        jobs.executeBookTask(taskId,runId);
        var task=tasks.findById(taskId).orElse(null);
        if(task==null)return new Outcome(false,"GONE","任务已不存在");
        return new Outcome(Set.of("SUCCESS","WARN").contains(task.getStatus()),task.getStatus(),task.getErrorMessage());
    }
}
