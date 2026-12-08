package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/assets/{asset}")
public class GeneratedCoverController {
    private final BookCoverRefreshService refresh;
    private final PipelineRunExecutor executor;
    public record Request(UUID expectedCoverId,Long expectedRowVersion,CoverStyleSettings options){}
    @PostMapping("/content-versions/{version}/generated-cover/style")
    public org.springframework.http.ResponseEntity<?> style(@PathVariable UUID asset,@PathVariable UUID version,@RequestBody Request request) {
        if(request.expectedCoverId()==null||request.expectedRowVersion()==null||request.options()==null)
            throw new IllegalArgumentException("缺少封面记录、版本修订或样式配置，请刷新后重新选择");
        var submitted=refresh.prepareManual(asset,version,request.expectedCoverId(),request.expectedRowVersion(),request.options());
        return dispatch(submitted);
    }
    @GetMapping("/generated-cover")
    public BookCoverRefreshService.View view(@PathVariable UUID asset) {return refresh.viewWork(asset);}
    @PostMapping("/generated-cover/style")
    public org.springframework.http.ResponseEntity<?> workStyle(@PathVariable UUID asset,@RequestBody Request request) {
        if(request.expectedCoverId()==null||request.expectedRowVersion()==null||request.expectedRowVersion()<0||request.options()==null)
            throw new IllegalArgumentException("缺少封面记录、图书修订或样式配置，请刷新后重新选择");
        return dispatch(refresh.prepareManualWork(asset,request.expectedCoverId(),request.expectedRowVersion(),request.options()));
    }
    private org.springframework.http.ResponseEntity<?> dispatch(BookCoverRefreshService.Submission submitted) {
        if(submitted==null) throw new IllegalArgumentException("当前没有可重新排版的生成封面，请保留来源或人工图片");
        boolean accepted=executor.dispatch("start",submitted.runId(),submitted.taskId(),()->executor.executeRun(submitted.runId()));
        return org.springframework.http.ResponseEntity.status(accepted?200:503).body(Map.of("jobId",submitted.jobId(),"runId",submitted.runId(),"taskId",submitted.taskId(),"dispatchAccepted",accepted));
    }
}
