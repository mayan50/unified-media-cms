package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.OrganizerMetadataChoices;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/organizer/metadata") @RequiredArgsConstructor
public class OrganizerMetadataController {
    private final OrganizerMetadataChoices choices;
    @PostMapping("/search") public OrganizerMetadataChoices.Results search(@RequestBody OrganizerMetadataChoices.Query query){return choices.search(query);}
    @ExceptionHandler(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> aiFailure(com.unifiedmedia.cms.pipeline.spi.AiCapabilityException error){
        return org.springframework.http.ResponseEntity.status(502).body(java.util.Map.of("code","AI_CAPABILITY_"+error.code().name(),"message","互联网资料查询未完成；未采用资料，也不会自动重试"));
    }
}
