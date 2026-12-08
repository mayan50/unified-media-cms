package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.BookFormatDownloadService;
import com.unifiedmedia.cms.pipeline.reprocess.ReprocessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * 手动重新生成API：提交真实异步运行；成功响应只表示已派发，不表示产物已生成。
 */
@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
public class ReprocessController {

    private final ReprocessService reprocessService;
    private final BookFormatDownloadService formats;
    private final com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor executor;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.unifiedmedia.cms.service.AssetBatchOperationsService batchOperations;

    public record ConversionRequest(String format) { }
    public record ConversionResponse(boolean success, String message, UUID jobId, UUID runId, String status, UUID fileId) { }

    @PostMapping("/batch-convert")
    public ResponseEntity<?> batchConvert(@RequestBody com.unifiedmedia.cms.service.AssetBatchOperationsService.BatchConvertRequest request) {
        try {
            return ResponseEntity.ok(batchOperations.batchConvert(request));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", invalid.getMessage()));
        }
    }

    @PostMapping("/{assetId}/content-versions/{versionId}/convert")
    public ResponseEntity<?> convert(@PathVariable UUID assetId,@PathVariable UUID versionId,
            @RequestBody ConversionRequest request) {
        try {
            if (!"EPUB".equals(request.format())) return dispatch(reprocessService.convert(assetId,versionId,request.format()));
            var result = formats.prepare(assetId, versionId, "EPUB");
            if (!formats.dispatchIfRequired(result)) {
                return ResponseEntity.status(503).body(Map.of("success",false,"message","转换未能派发，请到处理记录重试",
                        "jobId",result.jobId(),"runId",result.runId()));
            }
            String message = result.fileId() == null ? "转换已排队" : "已复用现有 EPUB";
            String status = result.dispatchRequired() ? "QUEUED" : result.status();
            return ResponseEntity.ok(new ConversionResponse(true, message, result.jobId(), result.runId(), status, result.fileId()));
        }
        catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("success",false,"message","转换格式或正文版本不合法"));
        } catch (com.unifiedmedia.cms.content.ContentResourceException unavailable) {
            return ResponseEntity.status(409).body(Map.of("success",false,"message",unavailable.getMessage()));
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(409).body(Map.of("success",false,"message","当前无法开始转换，请检查正文或已有处理记录"));
        }
    }

    @PostMapping("/{assetId}/files/{fileId}/reprocess")
    public ResponseEntity<Map<String, Object>> reprocess(
            @PathVariable UUID assetId,
            @PathVariable UUID fileId) {

        ReprocessService.ReprocessResult result = reprocessService.reprocess(assetId, fileId);

        return dispatch(result);
    }

    private ResponseEntity<Map<String,Object>> dispatch(ReprocessService.ReprocessResult result) {
        if (result.success()) {
            boolean accepted=executor.dispatch("start",result.runId(),result.taskId(),()->executor.executeRun(result.runId()));
            if (!accepted) return ResponseEntity.status(503).body(Map.of("success",false,"message","转换未能派发，请到处理记录重试",
                    "jobId",result.jobId(),"runId",result.runId()));
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", result.message(),
                    "producerNode", result.producerNode() != null ? result.producerNode() : "",
                    "jobId",result.jobId(),"runId",result.runId(),"status","QUEUED"
            ));
        } else {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", result.message()
            ));
        }
    }
}
