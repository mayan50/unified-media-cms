package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.text.TextVariantService;
import com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequestMapping("/api/collections/{groupId}/text-variants") @RequiredArgsConstructor
public class TextVariantController {
    private final TextVariantService service;
    private final LibraryMaintenanceExecution maintenance;
    @GetMapping public List<TextVariantService.Candidate> candidates(@PathVariable UUID groupId){return service.candidates(groupId);}
    @PostMapping("/compare") public TextVariantService.Comparison compare(@PathVariable UUID groupId,@RequestBody TextVariantService.Request request){return service.compare(groupId,request);}
    @PostMapping("/select") public Map<String,Object> select(@PathVariable UUID groupId,@RequestBody TextVariantService.Selection request){
        if(request.leftId()==null||request.rightId()==null||request.selectedId()==null||request.token()==null||!request.token().matches("[a-f0-9]{64}"))throw new IllegalArgumentException("请先完成正文比较");
        return maintenance.submitText(groupId,"TXT_SELECT",Map.of("leftId",request.leftId().toString(),"rightId",request.rightId().toString(),"selectedId",request.selectedId().toString(),"token",request.token()));
    }
}
