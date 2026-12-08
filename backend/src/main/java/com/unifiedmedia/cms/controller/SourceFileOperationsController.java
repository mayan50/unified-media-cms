package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.SourceFileOperations;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/files/operations") @RequiredArgsConstructor
public class SourceFileOperationsController {
    private final SourceFileOperations service;
    public record Confirmation(String token) {}
    @PostMapping("/preview") public SourceFileOperations.Preview preview(@RequestBody SourceFileOperations.Request request){return service.preview(request);}
    @PostMapping("/execute") public SourceFileOperations.Result execute(@RequestBody Confirmation request){return service.execute(request==null?null:request.token());}
    @PostMapping("/submit") public SourceFileOperations.Result submit(@RequestBody SourceFileOperations.Request request){return service.submit(request);}
}
