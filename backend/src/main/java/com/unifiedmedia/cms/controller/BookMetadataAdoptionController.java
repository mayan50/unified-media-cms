package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.BookMetadataAdoptionService;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController @RequiredArgsConstructor @lombok.extern.slf4j.Slf4j
@RequestMapping("/api/assets/{assetId}/content-versions/{versionId}")
public class BookMetadataAdoptionController {
    private final BookMetadataAdoptionService adoption;
    // selectedFields：按字段采用（仅 UPDATE 模式）。null/缺省 = 整体采用，保持既有契约。
    public record Request(Long expectedRowVersion,BookMetadataAdoptionService.Mode mode,
            java.util.List<String> selectedFields,ScraperSearchResult result) {
        @Override public String toString() { return "MetadataAdoptionRequest[content=***]"; }
    }
    @PostMapping("/metadata-adoption")
    public ResponseEntity<?> adopt(@PathVariable UUID assetId,@PathVariable UUID versionId,@RequestBody Request request) {
        if(request==null || request.expectedRowVersion()==null) return error(400,"缺少版本修订，请刷新后重新选择");
        try { return ResponseEntity.ok(adoption.adopt(assetId,versionId,request.expectedRowVersion(),request.mode(),request.selectedFields(),request.result())); }
        catch(IllegalArgumentException invalid) {
            // Record the failing code location without logging source payloads, URLs or credentials.
            log.warn("Metadata adoption rejected ({}) at {}",invalid.getClass().getSimpleName(),java.util.Arrays.stream(invalid.getStackTrace()).limit(6).toList());
            return error(400,"所选资料或封面不合法，本次未修改，请检查后重试");
        }
        catch(BookMetadataAdoptionService.Conflict conflict) { return error(409,conflict.getMessage()); }
        catch(Exception failure) { return error(502,"资料或封面接收失败，本次未修改，请稍后重试"); }
    }
    private ResponseEntity<?> error(int status,String message) {
        return ResponseEntity.status(status).body(Map.of("code","METADATA_ADOPTION_FAILED","message",message));
    }
}
