package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.PipelineTaskWarningService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController @RequestMapping("/api/pipeline") @RequiredArgsConstructor
public class PipelineTaskWarningController {
    private final PipelineTaskWarningService warnings;
    public record Items(List<PipelineTaskWarningService.Item> items) {}
    public record Confirmation(String token) {}
    @GetMapping("/runs/{runId}/warnings")
    public PipelineTaskWarningService.Snapshot snapshot(@PathVariable UUID runId){return warnings.snapshot(runId);}
    @PostMapping("/runs/{runId}/warnings/acknowledge")
    public PipelineTaskWarningService.Result acknowledgeRun(@PathVariable UUID runId,@RequestBody Confirmation request){return warnings.acknowledgeRun(runId,request.token());}
    @PostMapping("/warnings/acknowledge")
    public PipelineTaskWarningService.Result acknowledge(@RequestBody Items request){return warnings.acknowledgeTasks(request.items());}
}
