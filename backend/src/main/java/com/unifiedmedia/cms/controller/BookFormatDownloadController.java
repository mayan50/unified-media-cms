package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.BookFormatDownloadService;
import com.unifiedmedia.cms.content.ContentResourceException;
import com.unifiedmedia.cms.resources.RequestTemporaryFileCleanup;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/assets/{assetId}/content-versions/{versionId}/formats/{format}")
public class BookFormatDownloadController {
    private final BookFormatDownloadService downloads;
    private final RequestTemporaryFileCleanup cleanup;
    public record PreparationRequest(com.unifiedmedia.cms.content.cover.CoverStyleSettings coverOptions) { }

    @PostMapping("/prepare")
    public ResponseEntity<?> prepare(@PathVariable UUID assetId,@PathVariable UUID versionId,@PathVariable String format,
            @RequestBody(required=false) PreparationRequest request) {
        try {
            var result=downloads.prepare(assetId,versionId,format,request == null ? null : request.coverOptions());
            if (!downloads.dispatchIfRequired(result))
                return ResponseEntity.status(503).body(Map.of("message","转换未能派发，请到处理记录重试",
                        "jobId",result.jobId(),"runId",result.runId()));
            return ResponseEntity.ok(result);
        } catch (RuntimeException failure) { return error(failure); }
    }
    @GetMapping("/status")
    public ResponseEntity<?> status(@PathVariable UUID assetId,@PathVariable UUID versionId,@PathVariable String format,@RequestParam UUID runId,
            @RequestParam(required=false) String coverLayout,@RequestParam(required=false) String coverPalette,@RequestParam(required=false) String coverBackgroundId,@RequestParam(required=false) String coverComposition,@RequestParam(required=false) String coverDecoration,@RequestParam(required=false) String coverTitleFont,@RequestParam(required=false) String coverAuthorFont) {
        try { return ResponseEntity.ok(downloads.status(assetId,versionId,format,runId,override(coverLayout,coverPalette,coverBackgroundId,coverComposition,coverDecoration,coverTitleFont,coverAuthorFont))); }
        catch (RuntimeException failure) { return error(failure); }
    }
    @GetMapping("/download")
    public ResponseEntity<?> download(@PathVariable UUID assetId,@PathVariable UUID versionId,@PathVariable String format,HttpServletRequest request,
            @RequestParam(required=false) String coverLayout,@RequestParam(required=false) String coverPalette,@RequestParam(required=false) String coverBackgroundId,@RequestParam(required=false) String coverComposition,@RequestParam(required=false) String coverDecoration,@RequestParam(required=false) String coverTitleFont,@RequestParam(required=false) String coverAuthorFont) {
        try {
            var download=downloads.download(assetId,versionId,format,override(coverLayout,coverPalette,coverBackgroundId,coverComposition,coverDecoration,coverTitleFont,coverAuthorFont));
            cleanup.releaseAfterResponse(request,download.copy());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(com.unifiedmedia.cms.pipeline.core.MediaFormat.valueOf(format).getMimeType()))
                    .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(download.fileName(),StandardCharsets.UTF_8).build().toString())
                    .contentLength(Files.size(download.copy())).body(new FileSystemResource(download.copy()));
        } catch (Exception failure) { return error(failure); }
    }
    private static com.unifiedmedia.cms.content.cover.CoverStyleSettings override(String layout,String palette,String background,String composition,String decoration,String titleFont,String authorFont) {
        if(layout==null && palette==null && background==null && composition==null && decoration==null && titleFont==null && authorFont==null) return null;
        try { return new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.valueOf(layout),
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.valueOf(palette),com.unifiedmedia.cms.content.cover.CoverStyleSettings.background(background),null,
                composition==null?null:com.unifiedmedia.cms.content.cover.CoverStyleSettings.Composition.valueOf(composition),
                decoration==null?null:com.unifiedmedia.cms.content.cover.CoverStyleSettings.Decoration.valueOf(decoration),
                titleFont==null?null:com.unifiedmedia.cms.content.cover.CoverStyleSettings.Typeface.valueOf(titleFont),
                authorFont==null?null:com.unifiedmedia.cms.content.cover.CoverStyleSettings.Typeface.valueOf(authorFont)); }
        catch(RuntimeException invalid) { throw new IllegalArgumentException("转换封面配置不合法"); }
    }
    private static ResponseEntity<?> error(Exception failure) {
        if(failure instanceof com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException background)
            return ResponseEntity.status(background.state()==com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State.UNAVAILABLE?503:409)
                .body(Map.of("code","COVER_BACKGROUND_"+background.state().name(),"message",background.getMessage()));
        if (failure instanceof org.springframework.dao.DataAccessException)
            return ResponseEntity.status(503).body(Map.of("message","下载服务暂不可用，请稍后重试"));
        if (failure instanceof IllegalArgumentException) return ResponseEntity.badRequest().body(Map.of("message","转换格式、正文版本或处理记录不合法"));
        if (failure instanceof ContentResourceException resource) return ResponseEntity.status(409).body(Map.of("message",resource.getMessage()));
        return ResponseEntity.status(409).body(Map.of("message","下载准备未完成，请检查正文、存储或处理记录后重试"));
    }
}
