package com.unifiedmedia.cms.plugin;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/internet-metadata")
public class InternetMetadataController {
    private final InternetMetadataSettingsService settings;
    private final InternetSearchService search;
    private final InternetExecutionGuard execution;
    public InternetMetadataController(InternetMetadataSettingsService settings,InternetSearchService search,InternetExecutionGuard execution){this.settings=settings;this.search=search;this.execution=execution;}
    public record TestSearch(String query,boolean confirmUsage,InternetMetadataSettingsService.Mode mode,
            java.util.List<InternetMetadataSettingsService.Choice> providers) {
        @Override public String toString(){return "InternetSearchTest{query=***}";}
    }
    @GetMapping("/settings") public InternetMetadataSettingsService.View view(){return settings.view();}
    @GetMapping("/execution-policy") public InternetExecutionGuard.Policy policy(){return execution.policy();}
    @PutMapping("/settings") public InternetMetadataSettingsService.View save(@RequestBody InternetMetadataSettingsService.Configuration request){return settings.save(request);}
    @PostMapping("/search") public InternetSearchService.Outcome search(@RequestBody TestSearch request){
        if(request==null||!request.confirmUsage())throw new ResponseStatusException(HttpStatus.CONFLICT,"本次测试会使用所选搜索服务的额度，请先确认");
        return execution.execute(false,null,com.unifiedmedia.cms.pipeline.spi.AiCapability.Cancellation.none(),
                control->search.search(request.query(),request.mode(),request.providers(),null,control::cancelled));
    }
    @ExceptionHandler(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> failure(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException error){
        return org.springframework.http.ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(java.util.Map.of("code","AI_CAPABILITY_"+error.code().name(),"message",error.code()==com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code.TIMEOUT?"搜索等待已超时，本次已停止，不会自动重试":"搜索未完成，本次已停止"));
    }
}
