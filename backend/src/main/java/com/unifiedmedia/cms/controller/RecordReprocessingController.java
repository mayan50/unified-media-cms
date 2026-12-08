package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.RecordReprocessingService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.*;

@RestController @RequestMapping("/api/reprocessing") @RequiredArgsConstructor
public class RecordReprocessingController {
    private final RecordReprocessingService service;
    private final PipelineRunExecutor executor;

    /** Reuse availability for the existing reprocess dialog; target libraries use the library API. */
    @GetMapping("/{kind}/{id}/options")
    public RecordReprocessingService.Options options(@PathVariable String kind,@PathVariable UUID id) {
        return service.options(kind,id);
    }

    @PostMapping("/{kind}/{id}")
    public ResponseEntity<?> start(@PathVariable String kind,@PathVariable UUID id,
                                   @RequestBody(required=false) RecordReprocessingService.Request body) {
        var result=service.start(kind,id,body);
        boolean submitted=executor.dispatch("start",result.runId(),null,()->executor.executeRun(result.runId()));
        if(!submitted)return ResponseEntity.status(503).body(Map.of("message","重新处理未能派发，请到处理记录查看","jobId",result.jobId(),"runId",result.runId()));
        return ResponseEntity.ok(result);
    }
}
