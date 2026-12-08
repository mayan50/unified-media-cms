package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.ResourceHealthService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequestMapping("/api/resources/health") @RequiredArgsConstructor
public class ResourceHealthController {
    private final ResourceHealthService health;
    private final com.unifiedmedia.cms.content.BookFormatDownloadService formats;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor executor;
    private final com.unifiedmedia.cms.content.cover.BookCoverRefreshService covers;
    @GetMapping public ResponseEntity<?> list(@RequestParam(defaultValue="") String search,
            @RequestParam(defaultValue="ALL") String state,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="name") String sort,
            @RequestParam(defaultValue="ALL") String kind) {
        try {return ResponseEntity.ok(health.list(search,state,page,size,sort,kind));}
        catch(IllegalArgumentException invalid) {return ResponseEntity.badRequest().body(Map.of("message","资源筛选条件不合法"));}
    }
    public record CheckRequest(List<ResourceHealthService.Ref> resources,boolean repair) {}
    @GetMapping("/works") public ResponseEntity<?> works(@RequestParam(defaultValue="") String search,
            @RequestParam(defaultValue="ALL") String state,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="state") String sort,
            @RequestParam(defaultValue="ALL") String kind) {
        try {return ResponseEntity.ok(health.listWorks(search,state,page,size,sort,kind));}
        catch(IllegalArgumentException invalid) {return ResponseEntity.badRequest().body(Map.of("message","资源筛选条件不合法"));}
    }
    @PostMapping("/check") public ResponseEntity<?> check(@RequestBody CheckRequest request) {
        if(request==null || request.resources()==null || request.resources().isEmpty() || request.resources().size()>100
                || request.resources().stream().anyMatch(Objects::isNull))
            return ResponseEntity.badRequest().body(Map.of("message","请选择1至100项资源"));
        var results=new ArrayList<ResourceHealthService.Result>();
        // Each resource owns its transaction. One unavailable/deleted record never rolls back the batch.
        for(var ref:request.resources().stream().distinct().toList()) {
            try {
                var result=health.check(ref,request.repair());
                try {
                if(request.repair() && "GENERATED".equals(ref.kind()) && "MISSING".equals(result.state()) && health.canRegenerate(ref)) {
                    var preparation=formats.prepareFile(ref.assetId(),ref.versionId(),ref.resourceId());
                    if("READY".equals(preparation.status())) {
                        result=health.check(ref,false);
                    } else {
                    boolean accepted=!preparation.dispatchRequired() || executor.dispatch("start",preparation.runId(),formats.dispatchTask(preparation.runId()),()->executor.executeRun(preparation.runId()));
                    result=new ResourceHealthService.Result(ref,result.state(),false,
                        accepted?"已提交或复用重新生成任务；完成后再检查资源状态":"重新生成未能派发，请到处理记录重试",preparation.jobId(),preparation.runId());
                    }
                }
                if(request.repair() && "IMAGE".equals(ref.kind()) && "MISSING".equals(result.state())) {
                    var submitted=covers.prepareRepair(ref.assetId(),ref.versionId(),ref.resourceId());
                    if(submitted!=null) {
                        boolean accepted=executor.dispatch("start",submitted.runId(),submitted.taskId(),()->executor.executeRun(submitted.runId()));
                        result=new ResourceHealthService.Result(ref,result.state(),false,
                            accepted?"已提交原样式封面补救任务；完成后再检查":"封面补救未能派发，请到处理记录重试",submitted.jobId(),submitted.runId());
                    }
                }
                } catch(RuntimeException unavailable) {
                    result=new ResourceHealthService.Result(ref,result.state(),false,"已确认资源状态，但补救暂不能启动；请检查作品资料、锁定设置与处理记录");
                }
                results.add(result);
            }
            catch(Exception failure) {results.add(new ResourceHealthService.Result(ref,"UNAVAILABLE",false,"本项检查未完成，资料未删除；请刷新后重试"));}
        }
        return ResponseEntity.ok(Map.of("results",results));
    }
}
