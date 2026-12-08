package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.product.BookArchivePreviewService;
import com.unifiedmedia.cms.product.ProductDefinition;
import com.unifiedmedia.cms.product.ProductJobRequest;
import com.unifiedmedia.cms.product.ProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor executor;
    private final com.unifiedmedia.cms.product.OrganizerCapabilityService capabilities;
    private final com.unifiedmedia.cms.content.cover.CoverStyleSettingsService covers;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BookArchivePreviewService archivePreview;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.product.OrganizerStagedUploadService stagedUpload;

    @PostMapping("/novel-organizer/staged-upload")
    public ResponseEntity<?> stagedUpload(
            @org.springframework.web.bind.annotation.RequestParam("files")
            org.springframework.web.multipart.MultipartFile[] files) {
        try {
            return ResponseEntity.ok(stagedUpload.stage(files));
        } catch (org.springframework.web.server.ResponseStatusException statusEx) {
            String msg = statusEx.getReason() != null ? statusEx.getReason() : statusEx.getMessage();
            return ResponseEntity.status(statusEx.getStatusCode())
                    .body(java.util.Map.of("error", statusEx.getStatusCode().toString(), "message", msg));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(java.util.Map.of("error", "Bad Request", "message", invalid.getMessage()));
        } catch (IllegalStateException unavailable) {
            return ResponseEntity.status(409).body(java.util.Map.of("error", "Conflict", "message", unavailable.getMessage()));
        }
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/novel-organizer/staged-upload")
    public ResponseEntity<?> abandonStagedUpload(
            @org.springframework.web.bind.annotation.RequestParam("directoryPath") String directoryPath) {
        boolean deleted = stagedUpload.abandon(directoryPath);
        return ResponseEntity.ok(java.util.Map.of("deleted", deleted));
    }

    @PostMapping("/novel-organizer/archive-preview")
    public ResponseEntity<BookArchivePreviewService.PreviewResponse> archivePreview(
            @RequestBody BookArchivePreviewService.PreviewRequest request) {
        return ResponseEntity.ok(archivePreview.preview(request));
    }

    @PostMapping("/novel-organizer/archive-preview/batch")
    public BookArchivePreviewService.BatchPreviewResponse archivePreviewBatch(
            @RequestBody BookArchivePreviewService.BatchPreviewRequest request) {
        return archivePreview.previewBatch(request);
    }

    @GetMapping("/novel-organizer/cover-configuration")
    public java.util.Map<String,Object> coverConfiguration() {
        var value=covers.current();
        return java.util.Map.of("fields",List.of(
                java.util.Map.of("key","layout","label","封面排版","type","select","options",java.util.Arrays.stream(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.values()).map(Enum::name).toList()),
                java.util.Map.of("key","palette","label","封面配色","type","select","options",java.util.Arrays.stream(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.values()).map(Enum::name).toList()),
                java.util.Map.of("key","backgroundId","label","背景","type","background","options",List.of())),
                "values",java.util.Map.of("layout",value.layout().name(),"palette",value.palette().name(),"backgroundId",value.backgroundId()==null?"":value.backgroundId().toString()));
    }

    @GetMapping("/novel-organizer/capabilities")
    public ResponseEntity<List<com.unifiedmedia.cms.product.OrganizerCapabilityService.Capability>> capabilities() {
        return ResponseEntity.ok(capabilities.current());
    }

    @GetMapping("/novel-organizer/default-policy")
    public ResponseEntity<java.util.Map<String,Object>> defaultPolicy() {
        return ResponseEntity.ok(productService.organizerSettings());
    }

    @org.springframework.web.bind.annotation.PutMapping("/novel-organizer/settings")
    public ResponseEntity<java.util.Map<String,Object>> saveSettings(@RequestBody java.util.Map<String,Object> request) {
        return ResponseEntity.ok(productService.saveOrganizerSettings(request));
    }

    @PostMapping("/{productId}/start")
    public ResponseEntity<?> submit(@PathVariable String productId,@RequestBody ProductJobRequest request) {
        var result=productService.submit(productId,request);
        boolean accepted=executor.dispatch("start",result.runId(),null,()->executor.executeRun(result.runId()));
        if (!accepted) return ResponseEntity.status(503).body(java.util.Map.of("message","整理未能派发，请到处理记录查看或重试",
                "jobId",result.jobId(),"runId",result.runId()));
        return ResponseEntity.ok(result);
    }

    @GetMapping
    public ResponseEntity<List<ProductDefinition>> listProducts() {
        return ResponseEntity.ok(productService.listProducts());
    }

    @GetMapping("/{productId}")
    public ResponseEntity<ProductDefinition> getProduct(@PathVariable String productId) {
        return ResponseEntity.ok(productService.getProduct(productId));
    }

    @PostMapping("/{productId}/jobs")
    public ResponseEntity<PipelineJobResponse> createJob(
            @PathVariable String productId,
            @RequestBody ProductJobRequest request) {
        return ResponseEntity.ok(productService.createJob(productId, request));
    }
}
