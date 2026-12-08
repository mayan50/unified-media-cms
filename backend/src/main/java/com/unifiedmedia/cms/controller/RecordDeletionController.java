package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.RecordDeletionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController @RequestMapping("/api/record-deletion") @RequiredArgsConstructor
public class RecordDeletionController {
    private final RecordDeletionService service;
    @GetMapping("/{kind}/{id}")
    public RecordDeletionService.Preview preview(@PathVariable String kind,@PathVariable UUID id){return service.preview(kind,id);}
    @PostMapping("/{kind}/{id}")
    public RecordDeletionService.Result delete(@PathVariable String kind,@PathVariable UUID id,@RequestBody RecordDeletionService.Selection selection){return service.delete(kind,id,selection);}
}
