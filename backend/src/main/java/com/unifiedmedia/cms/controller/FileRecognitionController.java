package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.FileRecognitionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/files/recognition") @RequiredArgsConstructor
public class FileRecognitionController {
    private final FileRecognitionService service;
    private final com.unifiedmedia.cms.product.FileMetadataLookup lookup;
    public record Recognition(FileRecognitionService.Result file,com.unifiedmedia.cms.product.FileMetadataLookup.Outcome metadata) {}
    @PostMapping public Recognition recognize(@RequestBody FileRecognitionService.Request request){
        var file=service.preview(request);
        var result=(file.title()==null||file.title().isBlank())&&(file.author()==null||file.author().isBlank())
                ?new com.unifiedmedia.cms.product.FileMetadataLookup.Outcome(java.util.List.of(),java.util.List.of())
                :lookup.lookup(new com.unifiedmedia.cms.product.FileMetadataLookup.Query(file.mediaType(),file.title(),file.author(),null,null));
        return new Recognition(file,result);
    }
    @PostMapping("/search") public com.unifiedmedia.cms.product.FileMetadataLookup.Outcome search(@RequestBody com.unifiedmedia.cms.product.FileMetadataLookup.Query request){return lookup.lookup(request);}
}
