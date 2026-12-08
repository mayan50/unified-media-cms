package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

/** Explicit read-only extraction preview; never persists or adopts work metadata. */
@RestController
@RequestMapping("/api/internet-metadata")
public class InternetExtractionController {
    private final InternetMetadataExtractionService service;
    public InternetExtractionController(InternetMetadataExtractionService service){this.service=service;}
    public record Preview(String title,String author,InternetMetadataExtractionService.Plan plan,boolean confirmUsage){
        @Override public String toString(){return "InternetExtractionPreview{content=***}";}
    }
    @PostMapping("/extract")
    public InternetMetadataExtractionService.Result preview(@RequestBody Preview request){
        if(request==null||!request.confirmUsage())throw new ResponseStatusException(HttpStatus.CONFLICT,"资料抽取会使用搜索及AI模型额度，请先确认");
        if(request.plan()==null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择搜索服务及AI模型");
        return service.extract(new InternetEvidenceExtractor.Identity(request.title(),request.author()),request.plan(),new AiCapability.Context(null,null,"metadata.preview"),AiCapability.Cancellation.none());
    }
    @ExceptionHandler(AiCapabilityException.class)
    public ResponseEntity<Map<String,Object>> aiFailure(AiCapabilityException error){
        var status=switch(error.code()){
            case CONFIGURATION,INPUT_LIMIT->HttpStatus.BAD_REQUEST;
            case CANCELLED,CLOSED->HttpStatus.CONFLICT;
            default->HttpStatus.BAD_GATEWAY;
        };
        var body=new LinkedHashMap<String,Object>();body.put("code","AI_CAPABILITY_"+error.code().name());body.put("message","AI资料抽取未完成");
        if(error.responseInfo()!=null)body.put("diagnostics",error.responseInfo());
        return ResponseEntity.status(status).body(body);
    }
    @ExceptionHandler(InternetMetadataExtractionService.ExtractionSearchFailure.class)
    public ResponseEntity<Map<String,Object>> searchFailure(InternetMetadataExtractionService.ExtractionSearchFailure error){
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("code","INTERNET_EXTRACTION_SEARCH_FAILED","message",error.getMessage(),"attempts",error.attempts()));
    }
}
