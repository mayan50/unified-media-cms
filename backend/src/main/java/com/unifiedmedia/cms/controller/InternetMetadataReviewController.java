package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.InternetMetadataReviewService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.pipeline.core.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/scrape/tasks/{taskId}/internet-review")
public class InternetMetadataReviewController {
    private final InternetMetadataReviewService reviews;
    private final PipelineRunService runs;
    private final PipelineRunExecutor executor;
    private final BookTaskResumption lifecycle;
    public InternetMetadataReviewController(InternetMetadataReviewService reviews,PipelineRunService runs,PipelineRunExecutor executor,BookTaskResumption lifecycle){this.reviews=reviews;this.runs=runs;this.executor=executor;this.lifecycle=lifecycle;}
    @GetMapping public ResponseEntity<?> get(@PathVariable UUID taskId){return reviews.pending(taskId).<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(()->ResponseEntity.notFound().build());}
    @PostMapping public ResponseEntity<?> decide(@PathVariable UUID taskId,@RequestBody InternetMetadataReviewService.Decision decision){
        UUID runId=reviews.decide(taskId,decision); // transaction commits before dispatch
        boolean accepted=false;boolean queued=false;
        try{
            var activated=runs.activateRunForResume(taskId,t->{
                t.setStatus(PipelineTaskStatus.PENDING.name());t.setScrapeStatus(ScrapeStatus.ARBITRATION_RESOLVED.name());
                // 接管即消费：本次确认的续跑凭据只兑现一次。
                com.unifiedmedia.cms.service.ResumeCredential.consume(t);
            });
            if(!Objects.equals(activated.getId(),runId))throw new IllegalStateException();
            accepted=executor.dispatch("resume",runId,taskId,()->lifecycle.resumeTask(taskId,runId));
        }catch(com.unifiedmedia.cms.pipeline.run.PipelineRunService.ActiveRunExistsException busy){
            // 同作业其他任务正在执行：确认已保存且持有续跑凭据，执行结束即接手。
            queued=true;
        }catch(Exception unavailable){/* Decision remains durable; do not replay a paid operation. */}
        if(queued)return ResponseEntity.status(202).body(Map.of("dispatchAccepted",true,"queued",true,
                "message","选择已保存，已排入本次运行的续跑队列，当前执行结束后自动继续"));
        return accepted?ResponseEntity.ok(Map.of("dispatchAccepted",true))
                :ResponseEntity.status(503).body(Map.of("dispatchAccepted",false,"message","选择已保存，但任务未能恢复，请刷新任务后重试；已保存的抽取结果会复用"));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("message","请选择有效的候选资料，或刷新后重试"));}
    @ExceptionHandler(IllegalStateException.class) public ResponseEntity<?> conflict(IllegalStateException error){return ResponseEntity.status(409).body(Map.of("message",com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(error.getMessage())));}
}
