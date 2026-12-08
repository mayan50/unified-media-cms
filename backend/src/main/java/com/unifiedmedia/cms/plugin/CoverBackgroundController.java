package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.content.cover.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.UUID;

/** Shared cover resources, independent of input/output book format. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/cover-backgrounds")
public class CoverBackgroundController {
    private final CoverBackgroundService backgrounds;
    private final CoverBackgroundReferences references;
    @GetMapping public java.util.List<CoverBackgroundService.Entry> list() {return backgrounds.list();}
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CoverBackgroundService.Entry> upload(@RequestPart("file") MultipartFile file) {
        if(file.isEmpty() || file.getSize()>CoverBackgroundCodec.MAX_UPLOAD_BYTES)
            throw new IllegalArgumentException("请选择不超过12MB的PNG或JPEG背景图片");
        try(var input=file.getInputStream()) {
            var resource=backgrounds.upload(input,file.getOriginalFilename());
            return ResponseEntity.status(HttpStatus.CREATED).body(new CoverBackgroundService.Entry(resource.id(),resource.displayName(),
                resource.bytes(),resource.sourceWidth(),resource.sourceHeight()));
        } catch(java.io.IOException failure) {throw new IllegalStateException("背景图片无法读取，请重新选择文件");}
    }
    @GetMapping(value="/{id}/image",produces=MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> image(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .contentType(MediaType.IMAGE_PNG).body(backgrounds.read(id).png());
    }
    @GetMapping("/{id}/usage") public CoverBackgroundReferences.Usage usage(@PathVariable UUID id) {
        backgrounds.require(id);return references.usage(id);
    }
    @DeleteMapping("/{id}") public ResponseEntity<Void> remove(@PathVariable UUID id) {
        backgrounds.remove(id);return ResponseEntity.noContent().build();
    }
}
