package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.library.text.TextAssemblyService;
import com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequestMapping("/api/collections/{groupId}/text-assembly") @RequiredArgsConstructor
public class TextAssemblyController {
    private final TextAssemblyService service;
    private final LibraryMaintenanceExecution maintenance;
    @PostMapping("/preview")
    public TextAssemblyService.Preview preview(@PathVariable UUID groupId,@RequestBody TextAssemblyService.Request request) {
        return service.preview(groupId,request);
    }
    @PostMapping
    public Map<String,Object> create(@PathVariable UUID groupId,@RequestBody TextAssemblyService.Request request) {
        if(request.fileIds()==null||request.fileIds().isEmpty()||request.fileIds().size()>128||request.fileIds().stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("请选择1至128份TXT文件");
        if(request.previewHash()==null||!request.previewHash().matches("[a-f0-9]{64}"))throw new IllegalArgumentException("请先预览");
        var payload=new LinkedHashMap<String,Object>();payload.put("fileIds",request.fileIds().stream().map(UUID::toString).toList());
        payload.put("removeAds",request.removeAds());payload.put("removeOverlap",request.removeOverlap());
        payload.put("exactLines",request.exactLines()==null?List.of():request.exactLines());payload.put("previewHash",request.previewHash());
        return maintenance.submitText(groupId,"TXT_ASSEMBLE",payload);
    }
    @PostMapping("/{fileId}/undo")
    public Map<String,Object> undo(@PathVariable UUID groupId,@PathVariable UUID fileId) {
        return maintenance.submitText(groupId,"TXT_UNDO",Map.of("fileId",fileId.toString()));
    }
}
